# 19. API Gateway and Service Discovery

An API gateway is the single entry point for clients: it authenticates requests, matches them against a routing table (whole path segments, so `/users` does not catch `/users-admin`), and forwards them to a healthy instance of the target service. Instances are not hard-coded; they register with a service registry and send heartbeats, and the registry drops any instance whose lease expires. Round robin spreads load across live instances.

```mermaid
flowchart TD
    C["Client"] --> G{"Gateway"}
    G -->|"bad token"| E1["401"]
    G -->|"no route"| E2["404"]
    G --> R["Registry lookup"]
    R -->|"no live instance"| E3["503"]
    R -->|"round robin"| I["Service instance"]
    I -.->|"heartbeat"| R
```

## Tradeoffs
- The gateway centralizes cross-cutting concerns but is a critical path and potential bottleneck; run several.
- Short heartbeat TTLs detect failures quickly but cause flapping under load or GC pauses.
- Client-side discovery avoids a hop but pushes logic into every client; server-side keeps clients simple.
- Failing at the edge (401/404/503) protects downstream services.

## Interview angle
- Which status codes does the gateway return and why?
- How does the system notice a crashed instance?
- Client-side versus server-side discovery?
- What should a gateway not do (business logic)?

## In the wild
Kong, Envoy, AWS API Gateway and Spring Cloud Gateway are common gateways; Consul, Eureka and Kubernetes services provide service discovery.

## Code
- [Python implementation](../../python/api_gateway_discovery.py)
- [Python tests](../../python/tests/test_api_gateway_discovery.py)
- [Java implementation](../../java/src/main/java/ApiGatewayDiscovery.java)
- [Java tests](../../java/src/test/java/ApiGatewayDiscoveryTest.java)

## Run

```bash
# Python tests (from the repo root)
cd python && python3 -m pytest -q tests/test_api_gateway_discovery.py && python3 api_gateway_discovery.py && cd ..

# Java tests (needs Java 17+ and Maven)
cd java && mvn -q test -Dtest=ApiGatewayDiscoveryTest && cd ..

# Java demo without Maven
mkdir -p out && javac -d out java/src/main/java/ApiGatewayDiscovery.java && java -cp out ApiGatewayDiscovery
```
