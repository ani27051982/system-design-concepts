"""CQRS + event sourcing: append-only event store, account aggregate, snapshots,
and a read-model projection.

What it is: state is never stored directly; it is the fold of an append-only
list of events. Commands (writes) validate against the aggregate and append
events using optimistic concurrency (expected version). Queries are served from
a separate read model built by projecting the event log. Snapshots shortcut
replay.

Production note: use a durable store with a unique (stream, version)
constraint, persist snapshots and the projection checkpoint, make projections
idempotent and rebuildable, and version event schemas (upcasters).
"""
from typing import Any, Dict, List, NamedTuple, Optional, Tuple


class ConcurrencyError(Exception):
    pass


class InsufficientFunds(Exception):
    pass


class Event(NamedTuple):
    type: str      # "Deposited" | "Withdrawn"
    amount: int


class EventStore:
    def __init__(self) -> None:
        self._streams: Dict[str, List[Event]] = {}
        self.log: List[Tuple[str, Event]] = []  # global order for projections

    def version(self, stream: str) -> int:
        return len(self._streams.get(stream, []))

    def append(self, stream: str, events: List[Event], expected_version: int) -> int:
        if self.version(stream) != expected_version:
            raise ConcurrencyError("expected v%d but stream is at v%d"
                                   % (expected_version, self.version(stream)))
        self._streams.setdefault(stream, []).extend(events)
        for e in events:
            self.log.append((stream, e))
        return self.version(stream)

    def read(self, stream: str, from_version: int = 0,
             to_version: Optional[int] = None) -> List[Event]:
        events = self._streams.get(stream, [])
        return list(events[from_version:to_version])


class Account:
    def __init__(self, balance: int = 0, version: int = 0) -> None:
        self.balance = balance
        self.version = version

    def apply(self, e: Event) -> None:
        if e.type == "Deposited":
            self.balance += e.amount
        elif e.type == "Withdrawn":
            self.balance -= e.amount
        else:
            raise ValueError("unknown event " + e.type)
        self.version += 1

    # command side: decide, never mutate
    def deposit(self, amount: int) -> List[Event]:
        if amount <= 0:
            raise ValueError("amount must be positive")
        return [Event("Deposited", amount)]

    def withdraw(self, amount: int) -> List[Event]:
        if amount <= 0:
            raise ValueError("amount must be positive")
        if amount > self.balance:
            raise InsufficientFunds("balance %d < %d" % (self.balance, amount))
        return [Event("Withdrawn", amount)]


class AccountService:
    """Command handler with optional snapshots every `snapshot_every` events."""

    def __init__(self, store: EventStore, snapshot_every: int = 0) -> None:
        self.store = store
        self.snapshot_every = snapshot_every
        self.snapshots: Dict[str, Tuple[int, int]] = {}  # stream -> (version, balance)
        self.events_replayed = 0  # observability for tests

    def load(self, stream: str, at_version: Optional[int] = None,
             use_snapshot: bool = True) -> Account:
        acct = Account()
        snap = self.snapshots.get(stream)
        if use_snapshot and snap and (at_version is None or snap[0] <= at_version):
            acct = Account(balance=snap[1], version=snap[0])
        for e in self.store.read(stream, acct.version, at_version):
            acct.apply(e)
            self.events_replayed += 1
        return acct

    def _save(self, stream: str, acct: Account, events: List[Event],
              expected_version: Optional[int]) -> int:
        expected = acct.version if expected_version is None else expected_version
        new_version = self.store.append(stream, events, expected)
        if self.snapshot_every and new_version // self.snapshot_every > acct.version // self.snapshot_every:
            full = self.load(stream, use_snapshot=False)
            self.snapshots[stream] = (full.version, full.balance)
        return new_version

    def deposit(self, stream: str, amount: int, expected_version: Optional[int] = None) -> int:
        acct = self.load(stream)
        return self._save(stream, acct, acct.deposit(amount), expected_version)

    def withdraw(self, stream: str, amount: int, expected_version: Optional[int] = None) -> int:
        acct = self.load(stream)
        return self._save(stream, acct, acct.withdraw(amount), expected_version)


class BalanceReadModel:
    """Query side: eventually consistent projection, catches up from the log."""

    def __init__(self) -> None:
        self.position = 0
        self.balances: Dict[str, int] = {}
        self.tx_count: Dict[str, int] = {}

    def catch_up(self, store: EventStore) -> int:
        n = 0
        for stream, e in store.log[self.position:]:
            sign = 1 if e.type == "Deposited" else -1
            self.balances[stream] = self.balances.get(stream, 0) + sign * e.amount
            self.tx_count[stream] = self.tx_count.get(stream, 0) + 1
            self.position += 1
            n += 1
        return n


if __name__ == "__main__":
    store = EventStore()
    svc = AccountService(store, snapshot_every=2)
    svc.deposit("a", 100)
    svc.withdraw("a", 30)
    svc.deposit("a", 5)
    assert svc.load("a").balance == 75
    assert svc.load("a", at_version=1).balance == 100
    rm = BalanceReadModel()
    rm.catch_up(store)
    assert rm.balances["a"] == 75
    print("cqrs_event_sourcing ok")
