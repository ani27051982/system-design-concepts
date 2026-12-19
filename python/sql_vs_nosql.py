"""SQL vs NoSQL: normalized tables with a join versus embedded documents.

What it is: the same data (users and their orders) modelled two ways, with an
operation counter where one row/document read or write costs 1 op.
  * NormalizedStore - `users` and `orders` tables; reading an order with its
    user's name is a join (2 ops); renaming a user updates one row (1 op);
    inserting an order checks the foreign key.
  * EmbeddedStore   - each order document carries a copy of the user's name;
    the same read is 1 op, but renaming a user must rewrite every order that
    embeds it (1 op per copy), and a missed copy leaves stale data.
It shows the real tradeoff: embed what you read together and rarely change,
normalize what changes often or is shared widely.

Production note: real engines add indexes, query planners, transactions and
schema enforcement; document stores need update fan-out to be batched or
done asynchronously and must tolerate (or repair) temporarily stale copies.
"""
from typing import Dict, List, Optional


class Ops:
    """Operation counter shared by both models."""

    def __init__(self) -> None:
        self.count = 0

    def reset(self) -> None:
        self.count = 0


class NormalizedStore:
    def __init__(self) -> None:
        self.ops = Ops()
        self.users: Dict[int, Dict[str, str]] = {}
        self.orders: Dict[int, Dict[str, object]] = {}

    def add_user(self, user_id: int, name: str) -> None:
        self.users[user_id] = {"name": name}
        self.ops.count += 1

    def add_order(self, order_id: int, user_id: int, item: str) -> None:
        self.ops.count += 1  # foreign-key check reads the users row
        if user_id not in self.users:
            raise KeyError("foreign key violation: no user %d" % user_id)
        self.orders[order_id] = {"user_id": user_id, "item": item}
        self.ops.count += 1

    def get_order_with_user(self, order_id: int) -> Dict[str, object]:
        order = self.orders[order_id]
        self.ops.count += 1
        user = self.users[order["user_id"]]  # type: ignore[index]
        self.ops.count += 1  # the join
        return {"order_id": order_id, "item": order["item"], "user_name": user["name"]}

    def rename_user(self, user_id: int, new_name: str) -> int:
        """Rename; returns number of rows touched."""
        if user_id not in self.users:
            raise KeyError("no user %d" % user_id)
        self.users[user_id]["name"] = new_name
        self.ops.count += 1
        return 1


class EmbeddedStore:
    def __init__(self) -> None:
        self.ops = Ops()
        self.orders: Dict[int, Dict[str, object]] = {}

    def add_order(self, order_id: int, user_id: int, user_name: str, item: str) -> None:
        self.orders[order_id] = {"item": item, "user": {"id": user_id, "name": user_name}}
        self.ops.count += 1

    def get_order_with_user(self, order_id: int) -> Dict[str, object]:
        doc = self.orders[order_id]
        self.ops.count += 1
        return {"order_id": order_id, "item": doc["item"], "user_name": doc["user"]["name"]}  # type: ignore[index]

    def rename_user(self, user_id: int, new_name: str) -> int:
        """Rename in every embedded copy; returns number of documents rewritten."""
        touched = 0
        for doc in self.orders.values():
            if doc["user"]["id"] == user_id:  # type: ignore[index]
                doc["user"]["name"] = new_name  # type: ignore[index]
                self.ops.count += 1
                touched += 1
        return touched

    def names_for_user(self, user_id: int) -> List[str]:
        return [d["user"]["name"] for d in self.orders.values() if d["user"]["id"] == user_id]  # type: ignore[index]


if __name__ == "__main__":
    n, e = NormalizedStore(), EmbeddedStore()
    n.add_user(1, "Ann")
    for i in range(3):
        n.add_order(i, 1, "book")
        e.add_order(i, 1, "Ann", "book")
    n.ops.reset()
    e.ops.reset()
    n.get_order_with_user(0)
    e.get_order_with_user(0)
    assert (n.ops.count, e.ops.count) == (2, 1)
    print("sql_vs_nosql ok")
