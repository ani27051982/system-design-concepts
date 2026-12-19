import pytest

import message_queues as mq


class Clock:
    def __init__(self) -> None:
        self.t = 0.0

    def __call__(self) -> float:
        return self.t


def make(vt=30.0, max_rc=3):
    c = Clock()
    dlq = mq.MessageQueue(c)
    q = mq.MessageQueue(c, visibility_timeout=vt, max_receive_count=max_rc, dead_letter=dlq)
    return c, q, dlq


def test_fifo_delivery_order():
    c, q, _ = make()
    for b in ["a", "b", "c"]:
        q.send(b)
    assert [m.body for m in q.receive(3)] == ["a", "b", "c"]


def test_visibility_timeout_hides_in_flight_message():
    c, q, _ = make(vt=30)
    q.send("job")
    assert len(q.receive()) == 1
    c.t = 29.9
    assert q.receive() == []
    assert q.visible() == 0
    assert q.depth() == 1


def test_redelivery_after_timeout():
    c, q, _ = make(vt=30)
    q.send("job")
    first = q.receive()[0]
    c.t = 30.0
    again = q.receive()
    assert len(again) == 1
    assert again[0].id == first.id
    assert again[0].receive_count == 2


def test_ack_deletes_message():
    c, q, _ = make()
    q.send("job")
    m = q.receive()[0]
    assert q.ack(m.receipt) is True
    assert q.depth() == 0
    c.t = 1000
    assert q.receive() == []


def test_ack_with_stale_receipt_rejected_after_redelivery():
    c, q, _ = make(vt=10)
    q.send("job")
    old = q.receive()[0].receipt
    c.t = 10
    new = q.receive()[0].receipt
    assert old != new
    assert q.ack(old) is False
    assert q.depth() == 1
    assert q.ack(new) is True


def test_ack_unknown_and_double_ack():
    c, q, _ = make()
    q.send("job")
    m = q.receive()[0]
    assert q.ack("nope") is False
    assert q.ack(m.receipt) is True
    assert q.ack(m.receipt) is False


def test_poison_message_goes_to_dlq_after_max_receives():
    c, q, dlq = make(vt=10, max_rc=3)
    q.send("poison")
    for i in range(3):
        assert len(q.receive()) == 1
        c.t += 10
    assert q.receive() == []
    assert q.depth() == 0
    assert dlq.depth() == 1
    assert dlq.receive()[0].body == "poison"


def test_healthy_messages_unaffected_by_poison():
    c, q, dlq = make(vt=10, max_rc=1)
    q.send("poison")
    q.send("good")
    first = q.receive(2)
    assert [m.body for m in first] == ["poison", "good"]
    q.ack(first[1].receipt)
    c.t = 10
    assert q.receive() == []
    assert dlq.depth() == 1
    assert q.depth() == 0


def test_sweep_moves_exhausted_messages():
    c, q, dlq = make(vt=10, max_rc=1)
    q.send("poison")
    q.receive()
    assert q.sweep() == 0  # still in flight
    c.t = 10
    assert q.sweep() == 1
    assert dlq.depth() == 1


def test_receive_respects_max_messages():
    c, q, _ = make()
    for i in range(5):
        q.send(str(i))
    assert len(q.receive(2)) == 2
    assert len(q.receive(10)) == 3


def test_invalid_config():
    with pytest.raises(ValueError):
        mq.MessageQueue(Clock(), visibility_timeout=0)
    with pytest.raises(ValueError):
        mq.MessageQueue(Clock(), max_receive_count=0)


def test_message_repr_shows_id_body_and_receives():
    c, q, _ = make()
    q.send("hello")
    m = q.receive()[0]
    assert repr(m) == "Message(1, 'hello', receives=1)"


def test_poison_dropped_when_no_dead_letter_queue():
    c = Clock()
    q = mq.MessageQueue(c, visibility_timeout=10, max_receive_count=1)
    q.send("poison")
    receipt = q.receive()[0].receipt
    c.t = 10
    assert q.receive() == []
    assert q.depth() == 0
    assert not q.ack(receipt)


def test_visible_counts_only_visible_messages():
    c, q, _ = make(vt=10)
    assert q.visible() == 0
    q.send("a")
    q.send("b")
    assert q.visible() == 2
    q.receive()
    assert q.visible() == 1
    c.t = 10
    assert q.visible() == 2


def test_sweep_ignores_in_flight_and_unexhausted():
    c, q, dlq = make(vt=10, max_rc=2)
    q.send("a")
    q.send("b")
    q.receive(2)
    c.t = 10
    assert q.sweep() == 0
    q.receive()
    assert q.sweep() == 0
    c.t = 20
    assert q.sweep() == 1
    assert q.depth() == 1
    assert dlq.depth() == 1


def test_ack_of_dead_lettered_message_is_false():
    c, q, _ = make(vt=10, max_rc=1)
    q.send("p")
    receipt = q.receive()[0].receipt
    c.t = 10
    assert q.sweep() == 1
    assert not q.ack(receipt)
