# 02. Load Balancing

A load balancer spreads requests over a pool of backends so no single node is overloaded and failures are hidden from clients. Round robin is simple and fair when requests cost about the same; least connections adapts when request durations vary. Health checks remove failed nodes from rotation and put them back once they recover, and if the whole pool is down the balancer fails loudly.

```mermaid
flowchart LR
    C["Clients"] --> LB["Load balancer"]
    HC["Health check"] -.->|"probe"| B1
    HC -.->|"probe"| B2
    HC -.->|"probe"| B3
    LB --> B1["Backend A (healthy)"]
    LB --> B2["Backend B (healthy)"]
    LB -.->|"skipped"| B3["Backend C (down)"]
```

## Tradeoffs

- Round robin is stateless and cheap but ignores how busy each backend actually is.
- Least connections balances uneven request durations but needs per-node connection tracking.
- Aggressive health checks detect failures fast but can flap; thresholds trade detection speed for stability.
- Layer 4 balancing is fast and protocol agnostic; layer 7 can route on paths and headers but costs more CPU.
- The balancer is itself a single point of failure unless it is made redundant.

## Interview angle

- Compare round robin, least connections, weighted and hash-based strategies, and say when each wins.
- Explain active vs passive health checks and what happens to in-flight requests when a node is marked down.
- Expect 'what if the load balancer dies?': redundant pairs, DNS, anycast or cloud-managed balancers.
- Be clear on L4 vs L7 and where TLS terminates.

## In the wild

Cloud providers offer managed load balancers (for example AWS Elastic Load Balancing) with health checks, and software such as NGINX and HAProxy implements round robin and least-connections strategies.

## Code

- [python/load_balancing.py](../../python/load_balancing.py)
- [python/tests/test_load_balancing.py](../../python/tests/test_load_balancing.py)
- [java/src/main/java/LoadBalancing.java](../../java/src/main/java/LoadBalancing.java)
- [java/src/test/java/LoadBalancingTest.java](../../java/src/test/java/LoadBalancingTest.java)

## Run

```bash
# Python tests (from the repo root)
cd python && python3 -m pytest -q tests/test_load_balancing.py && python3 load_balancing.py && cd ..

# Java tests (needs Java 17+ and Maven)
cd java && mvn -q test -Dtest=LoadBalancingTest && cd ..

# Java demo without Maven
mkdir -p out && javac -d out java/src/main/java/LoadBalancing.java && java -cp out LoadBalancing
```
