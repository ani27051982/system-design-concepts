import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Raft-style leader election core, no networking. Nodes vote once per term,
 * grant votes only to candidates with an at-least-as-up-to-date log, a
 * majority of the whole cluster wins, and any node seeing a higher term
 * steps down to follower.
 *
 * Production note: real Raft adds randomized election timeouts, log
 * replication, persisting term/vote/log before replying, membership changes
 * and snapshots. Here messages are direct calls through a Cluster that can
 * isolate nodes.
 */
public class Consensus {
    public enum State { FOLLOWER, CANDIDATE, LEADER }

    public static final class VoteReply {
        public final int term;
        public final boolean granted;

        VoteReply(int term, boolean granted) {
            this.term = term;
            this.granted = granted;
        }
    }

    public static final class Node {
        public final String id;
        public State state = State.FOLLOWER;
        public int currentTerm = 0;
        public String votedFor = null;
        public final List<Integer> logTerms = new ArrayList<>();
        public Set<String> votes = new HashSet<>();

        public Node(String id, int... logTerms) {
            this.id = id;
            for (int t : logTerms) this.logTerms.add(t);
        }

        int lastTerm() { return logTerms.isEmpty() ? 0 : logTerms.get(logTerms.size() - 1); }

        int lastIndex() { return logTerms.size(); }

        public void observeTerm(int term) {
            if (term > currentTerm) {
                currentTerm = term;
                votedFor = null;
                state = State.FOLLOWER;
                votes = new HashSet<>();
            }
        }

        public VoteReply onRequestVote(int term, String candidate, int lastTerm, int lastIndex) {
            observeTerm(term);
            if (term < currentTerm) return new VoteReply(currentTerm, false);
            if (votedFor != null && !votedFor.equals(candidate)) return new VoteReply(currentTerm, false);
            if (lastTerm < lastTerm() || (lastTerm == lastTerm() && lastIndex < lastIndex())) {
                return new VoteReply(currentTerm, false); // candidate's log is stale
            }
            votedFor = candidate;
            return new VoteReply(currentTerm, true);
        }

        public boolean onHeartbeat(int term, String leader) {
            observeTerm(term);
            if (term < currentTerm) return false;
            state = State.FOLLOWER;
            return true;
        }
    }

    public static final class Cluster {
        public final Map<String, Node> nodes = new LinkedHashMap<>();
        public final Set<String> isolated = new HashSet<>();

        public Cluster(Node... ns) {
            for (Node n : ns) nodes.put(n.id, n);
        }

        private boolean reachable(String a, String b) {
            return !isolated.contains(a) && !isolated.contains(b);
        }

        public int majority() { return nodes.size() / 2 + 1; }

        public boolean elect(String candidateId) {
            Node cand = nodes.get(candidateId);
            cand.currentTerm++;
            cand.state = State.CANDIDATE;
            cand.votedFor = cand.id;
            cand.votes = new HashSet<>();
            cand.votes.add(cand.id);
            for (Node peer : nodes.values()) {
                if (peer == cand || !reachable(cand.id, peer.id)) continue;
                VoteReply r = peer.onRequestVote(cand.currentTerm, cand.id, cand.lastTerm(), cand.lastIndex());
                if (r.term > cand.currentTerm) {
                    cand.observeTerm(r.term);
                    return false;
                }
                if (r.granted) cand.votes.add(peer.id);
            }
            if (cand.votes.size() >= majority()) {
                cand.state = State.LEADER;
                return true;
            }
            return false;
        }

        /**
         * The leader contacts reachable peers; returns how many accepted. It stops as soon as a
         * reply carries a higher term: from then on it is a follower, and a heartbeat in the new
         * term could depose the real leader.
         */
        public int heartbeat(String leaderId) {
            Node leader = nodes.get(leaderId);
            if (leader.state != State.LEADER) throw new IllegalStateException(leaderId + " is not a leader");
            int accepted = 0;
            for (Node peer : nodes.values()) {
                if (peer == leader || !reachable(leaderId, peer.id)) continue;
                if (!peer.onHeartbeat(leader.currentTerm, leaderId)) {
                    leader.observeTerm(peer.currentTerm);
                    break;
                }
                accepted++;
            }
            return accepted;
        }

        public List<String> leaders() {
            List<String> out = new ArrayList<>();
            for (Node n : nodes.values()) if (n.state == State.LEADER) out.add(n.id);
            return out;
        }
    }

    static void check(boolean ok) {
        if (!ok) {
            throw new IllegalStateException("self-check failed");
        }
    }

    public static void main(String[] a) {
        Cluster c = new Cluster(new Node("a"), new Node("b"), new Node("c"));
        check(c.elect("a") & c.leaders().equals(List.of("a")));
        System.out.println("Consensus ok");
    }
}
