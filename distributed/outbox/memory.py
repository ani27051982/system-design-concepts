"""In-memory fakes for the outbox interfaces (used by unit tests; no services needed)."""
from contextlib import contextmanager
from typing import Any, Dict, Iterator, List, Set

from .core import BrokerError


class CrashAfterPublish(Exception):
    """Simulates the relay process dying after publish, before commit."""


class FakePublisher:
    def __init__(self) -> None:
        self.available = True
        self.messages: List[Dict[str, Any]] = []
        self.fail_after = None  # type: Any  # publish N messages then raise BrokerError
        self.crash_after_publishes = None  # type: Any  # raise CrashAfterPublish after N publishes

    def publish(self, key: str, message: Dict[str, Any]) -> None:
        if not self.available:
            raise BrokerError("broker unavailable")
        if self.fail_after is not None and len(self.messages) >= self.fail_after:
            raise BrokerError("broker went away")
        self.messages.append(dict(message))
        if self.crash_after_publishes is not None and len(self.messages) >= self.crash_after_publishes:
            self.crash_after_publishes = None
            raise CrashAfterPublish("died before commit")


class _Tx:
    def __init__(self, store: "InMemoryOutboxStore") -> None:
        self._s = store
        self.mine: Set[int] = set()
        self.marked: Set[int] = set()

    def fetch_unsent(self, limit: int) -> List[Dict[str, Any]]:
        out = []
        for row in self._s.outbox:
            if len(out) >= limit:
                break
            if row["sent"] or row["id"] in self._s.locked:  # SKIP LOCKED
                continue
            self._s.locked.add(row["id"])
            self.mine.add(row["id"])
            out.append({"id": row["id"], "type": row["type"], "payload": dict(row["payload"])})
        return out

    def mark_sent(self, ids: List[int]) -> None:
        for i in ids:
            if i not in self.mine:
                raise ValueError("row %d not locked by this transaction" % i)
        self.marked.update(ids)


class InMemoryOutboxStore:
    """Two tables with all-or-nothing writes and row locks that mimic SKIP LOCKED."""

    def __init__(self) -> None:
        self.orders: Dict[str, Dict[str, Any]] = {}
        self.outbox: List[Dict[str, Any]] = []
        self.locked: Set[int] = set()
        self._next_id = 1

    def place_order(self, order_id: str, total: int, fail_after_insert: bool = False) -> int:
        if order_id in self.orders:
            raise ValueError("duplicate order " + order_id)
        # stage, then commit atomically
        eid = self._next_id
        if fail_after_insert:
            raise RuntimeError("simulated failure before commit")
        self.orders[order_id] = {"id": order_id, "total": total}
        self.outbox.append({"id": eid, "type": "OrderPlaced",
                            "payload": {"order_id": order_id, "total": total}, "sent": False})
        self._next_id += 1
        return eid

    @contextmanager
    def transaction(self) -> Iterator[_Tx]:
        tx = _Tx(self)
        try:
            yield tx
        except BaseException:
            self.locked -= tx.mine  # rollback: nothing marked, locks released
            raise
        for row in self.outbox:
            if row["id"] in tx.marked:
                row["sent"] = True
        self.locked -= tx.mine

    def unsent_ids(self) -> List[int]:
        return [r["id"] for r in self.outbox if not r["sent"]]
