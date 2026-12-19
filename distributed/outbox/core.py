"""Transactional outbox relay + deduping consumer (counterpart of python/outbox_cdc.py).

Same ideas: ``place_order`` writes the order row and the outbox row in ONE
transaction; ``Relay.run_once`` publishes unsent rows in order, stopping at the
first broker failure, then marks them sent; delivery is at-least-once so
``DedupingConsumer`` dedupes by event id.

Multiple relays may run at once: the store's ``fetch_unsent`` is
``SELECT ... FOR UPDATE SKIP LOCKED`` in Postgres, so each relay locks a
disjoint batch. The batch's row locks are held until the transaction commits;
if the relay dies after publishing but before commit, the rows stay unsent and
are published again (duplicates) -- which is exactly why the consumer dedupes.
Ordering is only guaranteed per relay batch; with several concurrent relays,
cross-batch order is NOT guaranteed (partition by key if you need it).
"""
from typing import Any, Callable, ContextManager, Dict, List, Optional, Set

try:
    from typing import Protocol
except ImportError:  # pragma: no cover
    from typing_extensions import Protocol  # type: ignore


class BrokerError(Exception):
    """The broker could not accept the message."""


class Publisher(Protocol):
    """The tiny broker interface. Kafka and the test fake both implement it."""

    def publish(self, key: str, message: Dict[str, Any]) -> None: ...


class OutboxTx(Protocol):
    def fetch_unsent(self, limit: int) -> List[Dict[str, Any]]:
        """Lock and return up to ``limit`` unsent rows (dicts: id, type, payload), id order."""

    def mark_sent(self, ids: List[int]) -> None: ...


class OutboxStore(Protocol):
    def place_order(self, order_id: str, total: int, fail_after_insert: bool = False) -> int: ...

    def transaction(self) -> ContextManager[OutboxTx]:
        """Commit on clean exit, roll back (releasing row locks) on exception."""


class Relay:
    def __init__(self, store: OutboxStore, publisher: Publisher, batch_size: int = 100) -> None:
        if batch_size <= 0:
            raise ValueError("batch_size must be positive")
        self.store = store
        self.publisher = publisher
        self.batch_size = batch_size

    def run_once(self) -> int:
        """Publish one locked batch; return how many rows were marked sent."""
        with self.store.transaction() as tx:
            rows = tx.fetch_unsent(self.batch_size)
            published: List[int] = []
            try:
                for row in rows:
                    self.publisher.publish(str(row["id"]), {
                        "event_id": row["id"], "type": row["type"],
                        "payload": row["payload"]})
                    published.append(row["id"])
            except BrokerError:
                pass  # keep what already went out; the rest stays unsent
            if published:
                tx.mark_sent(published)
            return len(published)


class DedupingConsumer:
    """Idempotent consumer keyed by event id. (``seen`` is in-memory; use a durable store in prod.)"""

    def __init__(self, handler: Optional[Callable[[Dict[str, Any]], None]] = None) -> None:
        self.seen: Set[int] = set()
        self.processed: List[Dict[str, Any]] = []
        self._handler = handler

    def consume(self, message: Dict[str, Any]) -> bool:
        eid = message["event_id"]
        if eid in self.seen:
            return False
        if self._handler is not None:
            self._handler(message)  # if this raises, the id is NOT marked seen -> retry works
        self.seen.add(eid)
        self.processed.append(message)
        return True

    def consume_all(self, messages: List[Dict[str, Any]]) -> int:
        return sum(1 for m in messages if self.consume(m))


def unsent(store: OutboxStore) -> List[int]:
    """Ids still unsent (read-only peek; test/ops helper for in-memory store)."""
    return store.unsent_ids()  # type: ignore[attr-defined]
