# 12. Circuit Breaker

A circuit breaker stops a service from hammering a dependency that is already failing. After a threshold of consecutive failures it opens and rejects calls instantly (optionally returning a fallback), then after a cool-down it lets a probe call through: success closes the circuit, failure re-opens it. This fails fast, frees threads and gives the dependency room to recover.

```mermaid
flowchart LR
    C["Closed (calls pass)"] -- "failures >= threshold" --> O["Open (calls rejected, fallback)"]
    O -- "cool-down elapsed" --> H["Half-open (probe call)"]
    H -- "probe succeeds" --> C
    H -- "probe fails" --> O
```

## Tradeoffs

- Failing fast protects resources but turns a partial outage into visible errors unless a good fallback exists.
- A low threshold reacts quickly but can trip on noise; a high one lets more damage through before opening.
- Short cool-downs recover faster but risk hammering a still-sick dependency; long ones prolong the outage.
- A probe that is cancelled gives no verdict, but it must give its slot back: with one probe slot, a lost one would keep the breaker half-open and rejecting for ever.
- Consecutive-failure counting is simple; error-rate over a rolling window is more robust under mixed traffic.

## Interview angle

- Draw the three states and say exactly what triggers each transition.
- Contrast with retries: retries help transient blips, breakers stop retry storms against a dead dependency.
- Discuss fallbacks (cache, default, degrade a feature) and per-dependency breakers so one bad service does not trip everything.
- Mention limiting half-open probes so recovery is not a stampede.

## In the wild

The pattern was popularised by Michael Nygard's "Release It!" and implemented in libraries such as Netflix Hystrix and Resilience4j.

## Code

- [Python implementation](../../python/circuit_breaker.py)
- [Python tests](../../python/tests/test_circuit_breaker.py)
- [Java implementation](../../java/src/main/java/CircuitBreaker.java)
- [Java tests](../../java/src/test/java/CircuitBreakerTest.java)

## Run

```bash
# Python tests (from the repo root)
cd python && python3 -m pytest -q tests/test_circuit_breaker.py && python3 circuit_breaker.py && cd ..

# Java tests (needs Java 17+ and Maven)
cd java && mvn -q test -Dtest=CircuitBreakerTest && cd ..

# Java demo without Maven
mkdir -p out && javac -d out java/src/main/java/CircuitBreaker.java && java -cp out CircuitBreaker
```
