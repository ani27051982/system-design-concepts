# 01. Scalability

Scaling out only works if any server can handle any request. When app servers keep the session or cart in local memory, the load balancer must pin each user to one instance (sticky sessions), and killing that instance loses the cart. Moving that state into a shared store makes the servers stateless, so you can add or remove instances freely. This demo runs both variants side by side.

```mermaid
flowchart LR
    U["Client"] --> R["Router"]
    R -->|"round robin"| A1["App 1"]
    R -->|"round robin"| A2["App 2"]
    R -->|"round robin"| A3["App 3 (new)"]
    A1 --> S[("Shared session store")]
    A2 --> S
    A3 --> S
```

## Tradeoffs

- Stateless servers scale and recover easily, but every request pays a network hop to the shared store.
- The shared store becomes a critical dependency: it needs replication, capacity planning and its own scaling story.
- Sticky sessions are simple and fast (local memory) but cause uneven load and lose state when an instance dies or is scaled in.
- Storing state in signed client tokens (e.g. JWT) removes the store but limits size and makes revocation harder.

## Interview angle

- Be ready to explain why 'horizontal scaling' requires statelessness, and where the state goes instead.
- Expect the follow-up: what happens to in-flight sessions during a deploy or scale-in? (draining, shared store, or sticky with loss.)
- Know the vertical vs horizontal tradeoff: vertical is simpler but capped and a single point of failure.
- Mention that the shared store itself must then be scaled, usually by partitioning (see consistent hashing).

## In the wild

Large web applications commonly keep session state in an external store such as Redis or Memcached so that any app server can handle any request behind a load balancer.

## Code

- [python/scalability.py](../../python/scalability.py)
- [python/tests/test_scalability.py](../../python/tests/test_scalability.py)
- [java/src/main/java/Scalability.java](../../java/src/main/java/Scalability.java)
- [java/src/test/java/ScalabilityTest.java](../../java/src/test/java/ScalabilityTest.java)

## Run

```bash
# Python tests (from the repo root)
cd python && python3 -m pytest -q tests/test_scalability.py && python3 scalability.py && cd ..

# Java tests (needs Java 17+ and Maven)
cd java && mvn -q test -Dtest=ScalabilityTest && cd ..

# Java demo without Maven
mkdir -p out && javac -d out java/src/main/java/Scalability.java && java -cp out Scalability
```
