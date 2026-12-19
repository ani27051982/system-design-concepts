import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Real-time delivery: gateway nodes with rooms, a pub/sub backplane that delivers to connections
 * on other nodes, and a polling vs SSE vs WebSocket comparison by request counting.
 *
 * Production note: add heartbeats, resume-from-sequence on reconnect (not done here), auth,
 * backpressure for slow consumers, and a backplane with delivery guarantees.
 */
public class RealtimeWebsockets {

    public static final class Message {
        public final String room;
        public final long seq;
        public final String sender;
        public final String text;
        Message(String room, long seq, String sender, String text) {
            this.room = room; this.seq = seq; this.sender = sender; this.text = text;
        }
    }

    public static class Backplane {
        private final Map<String, Map<String, GatewayNode>> subs = new HashMap<>();
        private final Map<String, Long> seq = new HashMap<>();
        public int deliveries = 0;

        void subscribe(String room, GatewayNode node) {
            subs.computeIfAbsent(room, k -> new LinkedHashMap<>()).put(node.name, node);
        }

        void unsubscribe(String room, GatewayNode node) {
            Map<String, GatewayNode> m = subs.get(room);
            if (m != null) m.remove(node.name);
        }

        public long publish(String room, String sender, String text) {
            long s = seq.getOrDefault(room, 0L) + 1;
            seq.put(room, s);
            Message msg = new Message(room, s, sender, text);
            Map<String, GatewayNode> m = subs.get(room);
            if (m != null) {
                for (GatewayNode n : new ArrayList<>(m.values())) {
                    deliveries++;
                    n.onBackplaneMessage(msg);
                }
            }
            return s;
        }
    }

    public static class GatewayNode {
        public final String name;
        private final Backplane backplane;
        private final Map<String, List<Message>> inboxes = new HashMap<>();
        private final Map<String, Set<String>> rooms = new HashMap<>();

        public GatewayNode(String name, Backplane backplane) {
            this.name = name;
            this.backplane = backplane;
        }

        public void connect(String user) {
            if (inboxes.containsKey(user)) {
                throw new IllegalArgumentException(user + " already connected to " + name);
            }
            inboxes.put(user, new ArrayList<>());
        }

        public void join(String user, String room) {
            require(user);
            Set<String> members = rooms.computeIfAbsent(room, k -> new HashSet<>());
            if (members.isEmpty()) backplane.subscribe(room, this);
            members.add(user);
        }

        public void leave(String user, String room) {
            Set<String> members = rooms.get(room);
            if (members == null) return;
            members.remove(user);
            if (members.isEmpty()) {
                rooms.remove(room);
                backplane.unsubscribe(room, this);
            }
        }

        public void disconnect(String user) {
            require(user);
            for (String room : new ArrayList<>(rooms.keySet())) {
                if (rooms.get(room).contains(user)) leave(user, room);
            }
            inboxes.remove(user);
        }

        public long send(String user, String room, String text) {
            require(user);
            Set<String> members = rooms.get(room);
            if (members == null || !members.contains(user)) {
                throw new IllegalStateException(user + " has not joined " + room);
            }
            return backplane.publish(room, user, text);
        }

        void onBackplaneMessage(Message msg) {
            Set<String> members = rooms.get(msg.room);
            if (members == null) return;
            for (String u : members) inboxes.get(u).add(msg);
        }

        public List<Message> inbox(String user) {
            require(user);
            return new ArrayList<>(inboxes.get(user));
        }

        private void require(String user) {
            if (!inboxes.containsKey(user)) {
                throw new IllegalArgumentException(user + " is not connected to " + name);
            }
        }
    }

    public static final class TransportStats {
        public final long requests;
        public final double avgLatencyMs;
        public final boolean bidirectional;
        TransportStats(long requests, double avgLatencyMs, boolean bidirectional) {
            this.requests = requests; this.avgLatencyMs = avgLatencyMs; this.bidirectional = bidirectional;
        }
    }

    /** Request counts and latency for one client under each delivery strategy. */
    public static Map<String, TransportStats> compareTransports(long[] eventTimesMs, long durationMs, long pollIntervalMs) {
        if (pollIntervalMs <= 0 || durationMs <= 0) {
            throw new IllegalArgumentException("duration and interval must be positive");
        }
        double total = 0;
        for (long t : eventTimesMs) total += ((t + pollIntervalMs - 1) / pollIntervalMs) * pollIntervalMs - t;
        double avg = eventTimesMs.length == 0 ? 0.0 : total / eventTimesMs.length;
        Map<String, TransportStats> out = new LinkedHashMap<>();
        out.put("polling", new TransportStats((durationMs + pollIntervalMs - 1) / pollIntervalMs, avg, false));
        out.put("sse", new TransportStats(1, 0.0, false));
        out.put("websocket", new TransportStats(1, 0.0, true));
        return out;
    }

    static void expectEquals(Object expected, Object actual) {
        if (!expected.equals(actual)) throw new AssertionError("expected " + expected + " but was " + actual);
    }

    public static void main(String[] a) {
        Backplane bp = new Backplane();
        GatewayNode n1 = new GatewayNode("n1", bp);
        GatewayNode n2 = new GatewayNode("n2", bp);
        n1.connect("alice");
        n2.connect("bob");
        n1.join("alice", "r");
        n2.join("bob", "r");
        n1.send("alice", "r", "hi");
        expectEquals("hi", n2.inbox("bob").get(0).text);
        System.out.println("RealtimeWebsockets ok");
    }
}
