"""Transactional outbox + relay + deduping consumer.

What it is: a business row and an outbox row are written in ONE database
transaction, so "state changed" and "event to publish" can never disagree. A
relay later reads unsent outbox rows and publishes them to a broker, marking
them sent. Delivery is at-least-once, so the consumer dedupes by event id.

Production note: use a real database transaction (and CDC such as Debezium
tailing the WAL instead of polling), a durable broker (Kafka/SQS), a
persistent consumer dedupe store with TTL, and batching in the relay.
"""
from typing import Any, Dict, List, Optional, Set


class BrokerDown(Exception):
    pass


class CrashAfterPublish(Exception):
    """Simulates the relay process dying after publish, before marking sent."""


class Broker:
    def __init__(self) -> None:
        self.available = True
        self.messages: List[Dict[str, Any]] = []

    def publish(self, message: Dict[str, Any]) -> None:
        if not self.available:
            raise BrokerDown("broker unavailable")
        self.messages.append(dict(message))


class Database:
    """Two tables (orders, outbox) with all-or-nothing transactions."""

    def __init__(self) -> None:
        self.orders: Dict[str, Dict[str, Any]] = {}
        self.outbox: List[Dict[str, Any]] = []
        self._next_event_id = 1

    def transaction(self) -> "Transaction":
        return Transaction(self)

    def next_event_id(self) -> int:
        eid = self._next_event_id
        self._next_event_id += 1
        return eid


class Transaction:
    """Stages only its own new rows, so transactions that overlap (or a relay
    that marks a row sent meanwhile) cannot overwrite each other's work."""

    def __init__(self, db: Database) -> None:
        self.db = db
        self._orders: Dict[str, Dict[str, Any]] = {}
        self._outbox: List[Dict[str, Any]] = []

    def __enter__(self) -> "Transaction":
        return self

    def _check_new(self, order_id: str) -> None:
        if order_id in self.db.orders:
            raise ValueError("duplicate order " + order_id)

    def insert_order(self, order_id: str, total: int) -> None:
        self._check_new(order_id)
        if order_id in self._orders:
            raise ValueError("duplicate order " + order_id)
        self._orders[order_id] = {"id": order_id, "total": total}

    def add_outbox(self, event_type: str, payload: Dict[str, Any]) -> None:
        self._outbox.append({"type": event_type, "payload": dict(payload), "sent": False})

    def __exit__(self, exc_type: Any, exc: Any, tb: Any) -> bool:
        if exc_type is None:  # commit: check the unique key again, then add everything
            for order_id in self._orders:
                self._check_new(order_id)
            self.db.orders.update(self._orders)
            for row in self._outbox:
                self.db.outbox.append({"id": self.db.next_event_id(), **row})
        return False  # rollback = discard the staged rows; re-raise errors


def place_order(db: Database, order_id: str, total: int,
                fail_after_insert: bool = False) -> None:
    with db.transaction() as tx:
        tx.insert_order(order_id, total)
        tx.add_outbox("OrderPlaced", {"order_id": order_id, "total": total})
        if fail_after_insert:
            raise RuntimeError("simulated failure before commit")


class Relay:
    def __init__(self, db: Database, broker: Broker) -> None:
        self.db = db
        self.broker = broker
        self.crash_before_mark = False

    def run_once(self) -> int:
        """Publish unsent rows in order; stop at the first failure."""
        sent = 0
        for row in self.db.outbox:
            if row["sent"]:
                continue
            try:
                self.broker.publish({"event_id": row["id"], "type": row["type"],
                                     "payload": row["payload"]})
            except BrokerDown:
                break
            if self.crash_before_mark:
                self.crash_before_mark = False
                raise CrashAfterPublish("died before marking sent")
            row["sent"] = True
            sent += 1
        return sent


class DedupingConsumer:
    def __init__(self) -> None:
        self.seen: Set[int] = set()
        self.processed: List[Dict[str, Any]] = []

    def consume(self, message: Dict[str, Any]) -> bool:
        eid = message["event_id"]
        if eid in self.seen:
            return False
        self.seen.add(eid)
        self.processed.append(message)
        return True

    def drain(self, broker: Broker, start: int = 0) -> int:
        return sum(1 for m in broker.messages[start:] if self.consume(m))


def unsent(db: Database) -> List[int]:
    return [r["id"] for r in db.outbox if not r["sent"]]


if __name__ == "__main__":
    db, broker, relay, c = Database(), Broker(), None, DedupingConsumer()
    relay = Relay(db, broker)
    place_order(db, "o1", 100)
    relay.run_once()
    c.drain(broker)
    assert len(c.processed) == 1
    print("outbox_cdc ok")
