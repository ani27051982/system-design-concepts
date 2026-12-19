"""SQS-style message queue: visibility timeout, ack, redelivery, max receives, DLQ.

What it is: ``receive`` hands a message to a consumer and hides it for
``visibility_timeout`` seconds. If the consumer ``ack``s with its receipt handle
the message is deleted; if not, the message becomes visible again and is
redelivered (at-least-once delivery). A message received ``max_receive_count``
times without an ack is moved to a dead-letter queue so a poison message cannot
loop forever. Each delivery gets a fresh receipt, so a slow consumer's late ack
of an old delivery is rejected.

Production note: persist messages, shard the queue, long-poll instead of polling,
make consumers idempotent (duplicates are normal), alarm on DLQ depth, and
support ``change_visibility`` for long-running work.
"""
import itertools
from typing import Callable, Dict, List, Optional


class Message:
    def __init__(self, message_id: int, body: str) -> None:
        self.id = message_id
        self.body = body
        self.receive_count = 0
        self.visible_at = 0.0
        self.receipt: Optional[str] = None

    def __repr__(self) -> str:
        return "Message(%d, %r, receives=%d)" % (self.id, self.body, self.receive_count)


class MessageQueue:
    def __init__(self, clock: Callable[[], float], visibility_timeout: float = 30.0,
                 max_receive_count: int = 3, dead_letter: Optional["MessageQueue"] = None) -> None:
        if visibility_timeout <= 0 or max_receive_count < 1:
            raise ValueError("visibility_timeout > 0 and max_receive_count >= 1 required")
        self._clock = clock
        self.visibility_timeout = visibility_timeout
        self.max_receive_count = max_receive_count
        self.dead_letter = dead_letter
        self._messages: List[Message] = []  # insertion order = delivery order
        self._ids = itertools.count(1)
        self._receipts = itertools.count(1)
        self._by_receipt: Dict[str, Message] = {}

    def send(self, body: str) -> int:
        msg = Message(next(self._ids), body)
        self._messages.append(msg)
        return msg.id

    def receive(self, max_messages: int = 1) -> List[Message]:
        now = self._clock()
        out: List[Message] = []
        for msg in list(self._messages):
            if len(out) >= max_messages:
                break
            if msg.visible_at > now:
                continue
            if msg.receive_count >= self.max_receive_count:
                self._move_to_dead_letter(msg)
                continue
            msg.receive_count += 1
            msg.visible_at = now + self.visibility_timeout
            if msg.receipt is not None:
                self._by_receipt.pop(msg.receipt, None)  # invalidate the previous delivery
            msg.receipt = "r%d" % next(self._receipts)
            self._by_receipt[msg.receipt] = msg
            out.append(msg)
        return out

    def _move_to_dead_letter(self, msg: Message) -> None:
        self._messages.remove(msg)
        self._by_receipt.pop(msg.receipt, None)
        if self.dead_letter is not None:
            self.dead_letter.send(msg.body)

    def ack(self, receipt: str) -> bool:
        """Delete the message. False if the receipt is unknown or superseded."""
        msg = self._by_receipt.pop(receipt, None)
        if msg is None:
            return False
        self._messages.remove(msg)
        return True

    def depth(self) -> int:
        """Messages still in the queue (visible or in flight)."""
        return len(self._messages)

    def visible(self) -> int:
        now = self._clock()
        return sum(1 for m in self._messages if m.visible_at <= now)

    def sweep(self) -> int:
        """Move exhausted, currently-visible messages to the DLQ. Returns how many."""
        now = self._clock()
        dead = [m for m in self._messages
                if m.visible_at <= now and m.receive_count >= self.max_receive_count]
        for m in dead:
            self._move_to_dead_letter(m)
        return len(dead)


if __name__ == "__main__":
    t = [0.0]
    dlq = MessageQueue(lambda: t[0])
    q = MessageQueue(lambda: t[0], visibility_timeout=10, max_receive_count=2, dead_letter=dlq)
    q.send("poison")
    for _ in range(2):
        assert len(q.receive()) == 1
        t[0] += 10
    assert q.receive() == [] and q.depth() == 0 and dlq.depth() == 1
    print("message_queues ok")
