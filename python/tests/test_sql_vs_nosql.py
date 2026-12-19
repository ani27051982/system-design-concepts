import pytest

from sql_vs_nosql import EmbeddedStore, NormalizedStore


def build(orders: int = 5):
    n, e = NormalizedStore(), EmbeddedStore()
    n.add_user(1, "Ann")
    n.add_user(2, "Bob")
    for i in range(orders):
        n.add_order(i, 1, "item%d" % i)
        e.add_order(i, 1, "Ann", "item%d" % i)
    e.add_order(100, 2, "Bob", "other")
    n.add_order(100, 2, "other")
    n.ops.reset()
    e.ops.reset()
    return n, e


def test_embedded_read_costs_one_op_normalized_costs_two():
    n, e = build()
    n.get_order_with_user(0)
    e.get_order_with_user(0)
    assert n.ops.count == 2
    assert e.ops.count == 1


def test_both_models_return_the_same_answer():
    n, e = build()
    assert n.get_order_with_user(3) == e.get_order_with_user(3)
    assert n.get_order_with_user(3) == {"order_id": 3, "item": "item3", "user_name": "Ann"}


def test_rename_touches_one_row_normalized_but_every_copy_embedded():
    n, e = build(orders=5)
    assert n.rename_user(1, "Anna") == 1
    assert n.ops.count == 1
    assert e.rename_user(1, "Anna") == 5
    assert e.ops.count == 5
    assert n.get_order_with_user(0)["user_name"] == "Anna"
    assert e.get_order_with_user(0)["user_name"] == "Anna"


def test_rename_cost_scales_with_copies_not_for_normalized():
    n, e = build(orders=50)
    n.rename_user(1, "A")
    e.rename_user(1, "A")
    assert n.ops.count == 1
    assert e.ops.count == 50


def test_rename_does_not_touch_other_users_documents():
    n, e = build()
    e.rename_user(1, "Anna")
    assert e.get_order_with_user(100)["user_name"] == "Bob"


def test_embedded_copy_goes_stale_if_not_updated():
    n, e = build()
    n.rename_user(1, "Anna")
    assert n.get_order_with_user(0)["user_name"] == "Anna"
    assert e.get_order_with_user(0)["user_name"] == "Ann"  # nobody rewrote the copies
    assert set(e.names_for_user(1)) == {"Ann"}


def test_normalized_enforces_foreign_key():
    n, _ = build()
    with pytest.raises(KeyError):
        n.add_order(999, 42, "ghost")
    assert 999 not in n.orders


def test_normalized_insert_counts_fk_check_plus_write():
    n, _ = build()
    n.add_order(500, 1, "x")
    assert n.ops.count == 2


def test_embedded_insert_is_one_op_and_missing_order_raises():
    n, e = build()
    e.add_order(501, 1, "Ann", "x")
    assert e.ops.count == 1
    with pytest.raises(KeyError):
        e.get_order_with_user(12345)
    with pytest.raises(KeyError):
        n.rename_user(77, "Nobody")


def test_ops_reset():
    n, e = build()
    n.get_order_with_user(0)
    n.ops.reset()
    assert n.ops.count == 0
