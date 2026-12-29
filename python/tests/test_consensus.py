import pytest

from consensus import CANDIDATE, FOLLOWER, LEADER, Cluster, Node


def cluster(n=3, logs=None):
    logs = logs or {}
    return Cluster([Node(c, logs.get(c)) for c in "abcde"[:n]])


def test_elects_leader_with_majority():
    c = cluster(3)
    assert c.elect("a")
    assert c.nodes["a"].state == LEADER
    assert c.nodes["a"].current_term == 1
    assert c.nodes["b"].voted_for == "a"


def test_majority_required_isolated_candidate_cannot_win():
    c = cluster(5)
    c.isolated = {"a"}
    assert not c.elect("a")
    assert c.nodes["a"].state == CANDIDATE
    assert c.nodes["a"].votes == {"a"}


def test_minority_partition_cannot_win_but_majority_can():
    c = cluster(5)
    c.isolated = {"d", "e"}
    assert c.elect("a")  # a, b, c = 3 of 5
    c.isolated = {"a", "b", "c"}
    assert not c.elect("d")  # d, e = 2 of 5


def test_each_node_votes_once_per_term():
    n = Node("x")
    assert n.on_request_vote(1, "a", 0, 0) == (1, True)
    assert n.on_request_vote(1, "b", 0, 0) == (1, False)
    assert n.on_request_vote(1, "a", 0, 0) == (1, True)  # same candidate retry ok
    assert n.on_request_vote(2, "b", 0, 0) == (2, True)  # new term, new vote


def test_two_candidates_same_term_only_one_wins():
    c = cluster(3)
    c.nodes["a"].current_term = c.nodes["b"].current_term = 0
    assert c.elect("a")
    c.nodes["b"].current_term = 0  # b also campaigns for term 1
    c.nodes["b"].voted_for = None
    assert not c.elect("b")
    assert c.leaders() == ["a"]
    # a's term-1 votes were already spent: c cannot also vote for b in term 1
    assert c.nodes["c"].voted_for == "a"


def test_stale_log_loses_election():
    c = cluster(3, logs={"a": [1], "b": [1, 2], "c": [1, 2]})
    assert not c.elect("a")  # a's log is behind b and c
    assert c.nodes["a"].state != LEADER


def test_longer_log_same_last_term_wins_and_shorter_loses():
    n = Node("x", [1, 1, 1])
    assert not n.on_request_vote(2, "a", 1, 2)[1]
    assert n.on_request_vote(2, "b", 1, 3)[1]


def test_higher_last_term_beats_longer_log():
    n = Node("x", [1, 1, 1, 1])
    assert n.on_request_vote(2, "a", 2, 1)[1]


def test_stale_leader_steps_down_on_higher_term():
    c = cluster(3)
    assert c.elect("a")
    c.isolated = {"a"}
    assert c.elect("b")  # b, c form a majority at term 2
    assert c.nodes["a"].state == LEADER  # a doesn't know yet
    c.isolated = set()
    c.heartbeat("a")
    assert c.nodes["a"].state == FOLLOWER
    assert c.nodes["a"].current_term == 2
    assert c.leaders() == ["b"]


def test_old_term_vote_request_rejected():
    n = Node("x")
    n.observe_term(5)
    assert n.on_request_vote(3, "a", 0, 0) == (5, False)


def test_heartbeat_from_stale_term_rejected():
    n = Node("x")
    n.observe_term(4)
    assert not n.on_heartbeat(2, "old")
    assert n.on_heartbeat(4, "new")


def test_candidate_seeing_higher_term_reply_steps_down():
    c = cluster(3)
    c.nodes["b"].observe_term(5)
    assert not c.elect("a")
    assert c.nodes["a"].state == FOLLOWER
    assert c.nodes["a"].current_term == 5
    assert c.nodes["a"].voted_for is None
    assert c.leaders() == []


def test_heartbeat_counts_accepted_and_skips_isolated():
    c = cluster(3)
    assert c.elect("a")
    assert c.heartbeat("a") == 2
    c.isolated = {"c"}
    assert c.heartbeat("a") == 1
    c.isolated = {"a"}
    assert c.heartbeat("a") == 0


def test_old_leader_does_not_depose_the_new_one():
    c = cluster(5)
    assert c.elect("a")
    c.isolated = {"a"}
    assert c.elect("e")
    c.isolated = set()
    assert c.heartbeat("a") == 0  # b answers with term 2, and a stops there
    assert c.nodes["a"].state == FOLLOWER
    assert c.leaders() == ["e"]


def test_only_a_leader_sends_heartbeats():
    with pytest.raises(ValueError):
        cluster(3).heartbeat("a")
