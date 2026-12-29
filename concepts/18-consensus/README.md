# 18. Consensus: Raft-Style Leader Election

Consensus lets a cluster agree on a single leader even when nodes fail or messages are delayed. In Raft, time is divided into terms; a node votes at most once per term, only for a candidate whose log is at least as up-to-date as its own, and a candidate needs votes from a majority of the whole cluster. Any node that sees a higher term adopts it and steps down, so a stale leader cannot linger. It must also stop its round of heartbeats at that moment: sent with the new term, they would make followers, and even the real leader, believe it.

```mermaid
sequenceDiagram
    participant C as Candidate (term 2)
    participant A as Node A
    participant B as Node B
    C->>C: term++, vote for self
    C->>A: RequestVote(term 2, last log)
    A-->>C: granted (first vote this term)
    C->>B: RequestVote(term 2, last log)
    B-->>C: denied (candidate log is stale)
    Note over C: 2 of 3 votes is a majority, becomes leader
    C->>A: Heartbeat(term 2)
```

## Tradeoffs
- Majority quorums tolerate (N-1)/2 failures; a 5-node cluster survives 2.
- Randomized election timeouts avoid split votes but add failover delay.
- The log up-to-dateness rule protects committed entries, at the cost of rejecting some candidates.
- Leader-based designs simplify reasoning but make the leader a throughput bottleneck.

## Interview angle
- Why must a majority of the whole cluster, not of responders, be required?
- What stops two leaders existing in the same term?
- How does a stale leader find out it is stale?
- Why an odd number of nodes?

## In the wild
Raft is used by etcd, Consul and CockroachDB; ZooKeeper uses the related Zab protocol, and Paxos underpins systems such as Google's Chubby.

## Code
- [Python implementation](../../python/consensus.py)
- [Python tests](../../python/tests/test_consensus.py)
- [Java implementation](../../java/src/main/java/Consensus.java)
- [Java tests](../../java/src/test/java/ConsensusTest.java)

## Run

```bash
# Python tests (from the repo root)
cd python && python3 -m pytest -q tests/test_consensus.py && python3 consensus.py && cd ..

# Java tests (needs Java 17+ and Maven)
cd java && mvn -q test -Dtest=ConsensusTest && cd ..

# Java demo without Maven
mkdir -p out && javac -d out java/src/main/java/Consensus.java && java -cp out Consensus
```
