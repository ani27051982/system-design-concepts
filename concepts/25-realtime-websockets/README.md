# 25. Real-Time Delivery: WebSockets, Rooms and a Backplane

A WebSocket connection lives on one gateway node, but the members of a chat room are spread across many nodes. Each node subscribes to the backplane (a pub/sub system) for the rooms it has local members in; when someone sends a message, it is published once and every interested node pushes it to its own connections. The backplane stamps a per-room sequence number so all nodes deliver in the same order. The module also counts requests for short polling versus SSE versus WebSocket push for the same stream of events.

```mermaid
sequenceDiagram
    participant A as Alice on Node 1
    participant N1 as Gateway Node 1
    participant BP as Backplane
    participant N2 as Gateway Node 2
    participant B as Bob on Node 2
    A->>N1: send hi to room
    N1->>BP: publish (room, seq 1)
    BP->>N1: deliver
    BP->>N2: deliver
    N1-->>A: push
    N2-->>B: push
```

## Tradeoffs

- Polling is simplest and works through any proxy but costs requests proportional to time, not traffic, and adds up to one interval of latency.
- SSE is one-way server push over plain HTTP with automatic reconnect; WebSocket is bidirectional but needs sticky upgrade handling and its own heartbeat logic.
- A fire-and-forget backplane can drop messages during reconnects; a durable log supports resume-from-offset at higher cost.
- Persistent connections make gateways stateful: deploys need connection draining and a reconnect storm plan.

## Interview angle

- How does a message reach a user connected to a different server?
- When do you choose polling, SSE, or WebSockets?
- How do you handle reconnects without losing or duplicating messages?
- How many connections can one node hold, and how do you scale and deploy gateways?

## In the wild

Slack and many chat and collaboration products push events over WebSockets, and Redis pub/sub is a commonly used backplane between gateway nodes, as in SignalR and Socket.IO adapters.

## Code

- [Python implementation](../../python/realtime_websockets.py)
- [Python tests](../../python/tests/test_realtime_websockets.py)
- [Java implementation](../../java/src/main/java/RealtimeWebsockets.java)
- [Java tests](../../java/src/test/java/RealtimeWebsocketsTest.java)

## Run

```bash
# Python tests (from the repo root)
cd python && python3 -m pytest -q tests/test_realtime_websockets.py && python3 realtime_websockets.py && cd ..

# Java tests (needs Java 17+ and Maven)
cd java && mvn -q test -Dtest=RealtimeWebsocketsTest && cd ..

# Java demo without Maven
mkdir -p out && javac -d out java/src/main/java/RealtimeWebsockets.java && java -cp out RealtimeWebsockets
```
