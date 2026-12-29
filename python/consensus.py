"""Raft-style leader election core (no networking, deterministic delivery).

What it is: nodes hold a current term and vote at most once per term. A
candidate increments its term, votes for itself and asks peers for votes; a
peer grants a vote only if the candidate's term is current, it has not voted
for someone else this term, and the candidate's log is at least as up-to-date
(last log term, then last log index). A majority of the whole cluster wins.
Any node that sees a higher term adopts it and steps down to follower.

Production note: real Raft adds randomized election timeouts, log replication
(AppendEntries with consistency checks), persistence of term/vote/log before
replying, membership changes and snapshots. Here messages are delivered by
direct method calls through a Cluster that can isolate nodes.
"""
from typing import Dict, List, Optional, Set, Tuple

FOLLOWER, CANDIDATE, LEADER = "follower", "candidate", "leader"


class Node:
    def __init__(self, node_id: str, log_terms: Optional[List[int]] = None) -> None:
        self.id = node_id
        self.state = FOLLOWER
        self.current_term = 0
        self.voted_for = None  # type: Optional[str]
        self.log_terms = list(log_terms or [])  # term of each log entry
        self.votes = set()  # type: Set[str]

    def last_log(self) -> Tuple[int, int]:
        """(last log term, last log index); (0, 0) for an empty log."""
        return (self.log_terms[-1] if self.log_terms else 0, len(self.log_terms))

    def observe_term(self, term: int) -> None:
        if term > self.current_term:
            self.current_term = term
            self.voted_for = None
            self.state = FOLLOWER
            self.votes = set()

    def on_request_vote(self, term: int, candidate: str, last_term: int, last_index: int) -> Tuple[int, bool]:
        self.observe_term(term)
        if term < self.current_term:
            return self.current_term, False
        if self.voted_for not in (None, candidate):
            return self.current_term, False
        if (last_term, last_index) < self.last_log():
            return self.current_term, False  # candidate's log is stale
        self.voted_for = candidate
        return self.current_term, True

    def on_heartbeat(self, term: int, leader: str) -> bool:
        self.observe_term(term)
        if term < self.current_term:
            return False
        self.state = FOLLOWER
        return True


class Cluster:
    def __init__(self, nodes: List[Node]) -> None:
        self.nodes = {n.id: n for n in nodes}
        self.isolated = set()  # type: Set[str]

    def _reachable(self, a: str, b: str) -> bool:
        return a not in self.isolated and b not in self.isolated

    @property
    def majority(self) -> int:
        return len(self.nodes) // 2 + 1

    def elect(self, candidate_id: str) -> bool:
        """Run one election round for candidate_id; True if it became leader."""
        cand = self.nodes[candidate_id]
        cand.current_term += 1
        cand.state = CANDIDATE
        cand.voted_for = cand.id
        cand.votes = {cand.id}
        last_term, last_index = cand.last_log()
        for pid, peer in self.nodes.items():
            if pid == cand.id or not self._reachable(cand.id, pid):
                continue
            term, granted = peer.on_request_vote(cand.current_term, cand.id, last_term, last_index)
            if term > cand.current_term:
                cand.observe_term(term)
                return False
            if granted:
                cand.votes.add(pid)
        if len(cand.votes) >= self.majority:
            cand.state = LEADER
            return True
        return False

    def heartbeat(self, leader_id: str) -> int:
        """Leader contacts reachable peers; returns number that accepted.

        It stops as soon as a reply carries a higher term: from then on it is a
        follower, and a heartbeat in the new term could depose the real leader.
        """
        leader = self.nodes[leader_id]
        if leader.state != LEADER:
            raise ValueError("%s is not a leader" % leader_id)
        accepted = 0
        for pid, peer in self.nodes.items():
            if pid == leader_id or not self._reachable(leader_id, pid):
                continue
            if peer.on_heartbeat(leader.current_term, leader_id):
                accepted += 1
            else:
                leader.observe_term(peer.current_term)
                break
        return accepted

    def leaders(self) -> List[str]:
        return [n.id for n in self.nodes.values() if n.state == LEADER]


if __name__ == "__main__":
    c = Cluster([Node("a"), Node("b"), Node("c")])
    assert c.elect("a") and c.leaders() == ["a"]
    print("consensus ok")
