"""Postgres outbox store (psycopg2). Schema: outbox/schema.sql."""
from contextlib import contextmanager
from typing import Any, Dict, Iterator, List

import psycopg2
from psycopg2.extras import Json


class _PgTx:
    def __init__(self, cur: Any) -> None:
        self._cur = cur

    def fetch_unsent(self, limit: int) -> List[Dict[str, Any]]:
        self._cur.execute(
            "SELECT id, type, payload FROM outbox WHERE sent_at IS NULL "
            "ORDER BY id LIMIT %s FOR UPDATE SKIP LOCKED", (limit,))
        return [{"id": r[0], "type": r[1], "payload": r[2]} for r in self._cur.fetchall()]

    def mark_sent(self, ids: List[int]) -> None:
        self._cur.execute("UPDATE outbox SET sent_at = now() WHERE id = ANY(%s)", (ids,))


class PostgresOutboxStore:
    def __init__(self, dsn: str) -> None:
        self._dsn = dsn

    def _connect(self) -> Any:
        return psycopg2.connect(self._dsn)

    def place_order(self, order_id: str, total: int, fail_after_insert: bool = False) -> int:
        """Order row + outbox row in one transaction; returns the event id."""
        conn = self._connect()
        try:
            with conn:  # commit on success, rollback on exception
                with conn.cursor() as cur:
                    cur.execute("INSERT INTO orders (id, total) VALUES (%s, %s)", (order_id, total))
                    cur.execute("INSERT INTO outbox (type, payload) VALUES (%s, %s) RETURNING id",
                                ("OrderPlaced", Json({"order_id": order_id, "total": total})))
                    eid = cur.fetchone()[0]
                    if fail_after_insert:
                        raise RuntimeError("simulated failure before commit")
            return eid
        finally:
            conn.close()

    @contextmanager
    def transaction(self) -> Iterator[_PgTx]:
        conn = self._connect()
        try:
            with conn:
                with conn.cursor() as cur:
                    yield _PgTx(cur)
        finally:
            conn.close()
