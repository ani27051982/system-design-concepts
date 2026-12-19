# 15. Message Queues

A message queue decouples producers from consumers and smooths bursts. This module models an SQS-style queue: receiving a message hides it for a visibility timeout, an ack deletes it, a missing ack leads to redelivery (at-least-once), and a message that has been received too many times without success moves to a dead-letter queue so one poison message cannot block or loop forever.

```mermaid
sequenceDiagram
    participant P as Producer
    participant Q as Queue
    participant C as Consumer
    participant D as Dead-letter queue
    P->>Q: send(message)
    C->>Q: receive()
    Q-->>C: message + receipt (hidden for visibility timeout)
    alt consumer succeeds
        C->>Q: ack(receipt)
        Q-->>Q: delete message
    else consumer crashes or is slow
        Note over Q: timeout expires, message visible again
        Q-->>C: redelivery (new receipt)
    end
    Note over Q,D: receive count reaches max
    Q->>D: move poison message
```

## Tradeoffs

- At-least-once delivery is simple and durable but means duplicates, so consumers must be idempotent.
- A short visibility timeout recovers from crashes quickly but redelivers slow-but-healthy work; a long one delays recovery.
- A DLQ isolates poison messages but needs alarms and a replay process or failures go unnoticed.
- Standard queues trade strict ordering for throughput; ordered queues limit parallelism.

## Interview angle

- Walk through the lifecycle: send, receive, process, ack, and what happens on crash.
- Explain why exactly-once delivery is not realistic and how idempotent consumers get the same effect.
- Choose max receive count and visibility timeout from the typical processing time.
- Compare with log-based brokers (Kafka): queues delete on ack, logs retain and let consumers re-read.

## In the wild

Amazon SQS exposes exactly these concepts (visibility timeout, receive count, redrive policy to a dead-letter queue), and RabbitMQ offers similar acknowledgements and dead-lettering.

## Code

- [Python implementation](../../python/message_queues.py)
- [Python tests](../../python/tests/test_message_queues.py)
- [Java implementation](../../java/src/main/java/MessageQueues.java)
- [Java tests](../../java/src/test/java/MessageQueuesTest.java)

## Run

```bash
# Python tests (from the repo root)
cd python && python3 -m pytest -q tests/test_message_queues.py && python3 message_queues.py && cd ..

# Java tests (needs Java 17+ and Maven)
cd java && mvn -q test -Dtest=MessageQueuesTest && cd ..

# Java demo without Maven
mkdir -p out && javac -d out java/src/main/java/MessageQueues.java && java -cp out MessageQueues
```
