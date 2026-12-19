"""Real-time delivery: gateway nodes, rooms, a pub/sub backplane, and transport comparison.

What it is: WebSocket connections are pinned to one gateway node, but the people
in a chat room are spread across many nodes. When a user sends a message, the
node publishes it to a backplane (Redis pub/sub, Kafka, NATS in real systems);
every node that has at least one local member of that room receives it and
pushes it to those connections. The backplane stamps a per-room sequence number
so all nodes deliver in the same order. `compare_transports` counts requests for
short polling vs SSE vs WebSocket push for the same stream of events.

Production note: add heartbeats and reconnect with resume-from-sequence (this
version does not replay missed messages), authentication, backpressure for slow
consumers, and a backplane with delivery guarantees. Redis pub/sub is fire and forget.
"""
import math
from typing import Dict, List, Set, Tuple

Message = Tuple[str, int, str, str]  # (room, seq, sender, text)


class Backplane:
    """In-process pub/sub: nodes subscribe per room, publish fans out in order."""

    def __init__(self) -> None:
        self._subs: Dict[str, Dict[str, "GatewayNode"]] = {}
        self._seq: Dict[str, int] = {}
        self.deliveries = 0  # node-level deliveries, to show fan-out only reaches interested nodes

    def subscribe(self, room: str, node: "GatewayNode") -> None:
        self._subs.setdefault(room, {})[node.name] = node

    def unsubscribe(self, room: str, node: "GatewayNode") -> None:
        self._subs.get(room, {}).pop(node.name, None)

    def publish(self, room: str, sender: str, text: str) -> int:
        seq = self._seq.get(room, 0) + 1
        self._seq[room] = seq
        for node in list(self._subs.get(room, {}).values()):
            self.deliveries += 1
            node.on_backplane_message((room, seq, sender, text))
        return seq


class GatewayNode:
    def __init__(self, name: str, backplane: Backplane) -> None:
        self.name = name
        self._backplane = backplane
        self._inboxes: Dict[str, List[Message]] = {}   # connected user -> received messages
        self._rooms: Dict[str, Set[str]] = {}          # room -> local users

    def connect(self, user: str) -> None:
        if user in self._inboxes:
            raise ValueError("%s already connected to %s" % (user, self.name))
        self._inboxes[user] = []

    def join(self, user: str, room: str) -> None:
        self._require(user)
        members = self._rooms.setdefault(room, set())
        if not members:
            self._backplane.subscribe(room, self)
        members.add(user)

    def leave(self, user: str, room: str) -> None:
        members = self._rooms.get(room, set())
        members.discard(user)
        if not members:
            self._rooms.pop(room, None)
            self._backplane.unsubscribe(room, self)

    def disconnect(self, user: str) -> None:
        self._require(user)
        for room in [r for r, m in self._rooms.items() if user in m]:
            self.leave(user, room)
        del self._inboxes[user]

    def send(self, user: str, room: str, text: str) -> int:
        self._require(user)
        if user not in self._rooms.get(room, set()):
            raise PermissionError("%s has not joined %s" % (user, room))
        return self._backplane.publish(room, user, text)

    def on_backplane_message(self, msg: Message) -> None:
        for user in self._rooms.get(msg[0], set()):
            self._inboxes[user].append(msg)

    def inbox(self, user: str) -> List[Message]:
        self._require(user)
        return list(self._inboxes[user])

    def _require(self, user: str) -> None:
        if user not in self._inboxes:
            raise KeyError("%s is not connected to %s" % (user, self.name))


def compare_transports(event_times_ms: List[int], duration_ms: int,
                       poll_interval_ms: int) -> Dict[str, Dict[str, float]]:
    """Count HTTP requests / messages and delivery latency for one client.

    Polling asks every interval whether anything is new, so request count is fixed by
    time, not by traffic. SSE and WebSocket keep one connection and push each event.
    """
    if poll_interval_ms <= 0 or duration_ms <= 0:
        raise ValueError("duration and interval must be positive")
    n = len(event_times_ms)
    latencies = [math.ceil(t / poll_interval_ms) * poll_interval_ms - t for t in event_times_ms]
    return {
        "polling": {"requests": math.ceil(duration_ms / poll_interval_ms),
                    "avg_latency_ms": sum(latencies) / n if n else 0.0,
                    "bidirectional": 0},
        "sse": {"requests": 1, "avg_latency_ms": 0.0, "bidirectional": 0},
        "websocket": {"requests": 1, "avg_latency_ms": 0.0, "bidirectional": 1},
    }


if __name__ == "__main__":
    bp = Backplane()
    n1, n2 = GatewayNode("n1", bp), GatewayNode("n2", bp)
    n1.connect("alice")
    n2.connect("bob")
    n1.join("alice", "r")
    n2.join("bob", "r")
    n1.send("alice", "r", "hi")
    assert n2.inbox("bob")[0][3] == "hi"
    print("realtime_websockets ok")
