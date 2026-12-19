import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Orchestrated saga: steps with compensations. On failure of step N the
 * completed steps are compensated in reverse; the failed step never is.
 * Steps and compensations are idempotent per (saga id, step name).
 *
 * Production note: persist the saga log durably so a crashed orchestrator can
 * resume, retry compensations with backoff, add timeouts and real service calls.
 */
public class Saga {
    public static final class Step {
        final String name;
        final Runnable action;
        final Runnable compensation;

        public Step(String name, Runnable action, Runnable compensation) {
            this.name = name;
            this.action = action;
            this.compensation = compensation;
        }
    }

    public static final class Result {
        public final boolean success;
        public final List<String> completed;
        public final String failedStep;
        public final List<String> compensated;
        public final Map<String, String> compensationErrors;

        Result(boolean success, List<String> completed, String failedStep,
               List<String> compensated, Map<String, String> compensationErrors) {
            this.success = success;
            this.completed = completed;
            this.failedStep = failedStep;
            this.compensated = compensated;
            this.compensationErrors = compensationErrors;
        }
    }

    private final String sagaId;
    private final List<Step> steps;
    private final Set<String> doneActions = new HashSet<>();
    private final Set<String> doneComps = new HashSet<>();

    public Saga(String sagaId, List<Step> steps) {
        if (steps.isEmpty()) throw new IllegalArgumentException("a saga needs at least one step");
        this.sagaId = sagaId;
        this.steps = new ArrayList<>(steps);
    }

    private void runOnce(Step s, Runnable fn, Set<String> done) {
        String key = sagaId + "/" + s.name;
        if (done.contains(key)) return;
        fn.run();
        done.add(key);
    }

    public Result run() {
        List<String> completed = new ArrayList<>();
        for (Step s : steps) {
            try {
                runOnce(s, s.action, doneActions);
            } catch (RuntimeException e) {
                List<String> compensated = new ArrayList<>();
                Map<String, String> errors = new LinkedHashMap<>();
                compensate(completed, compensated, errors);
                return new Result(false, completed, s.name, compensated, errors);
            }
            completed.add(s.name);
        }
        return new Result(true, completed, null, new ArrayList<>(), new LinkedHashMap<>());
    }

    private void compensate(List<String> completed, List<String> compensated, Map<String, String> errors) {
        for (int i = completed.size() - 1; i >= 0; i--) {
            Step s = steps.get(i);
            try {
                runOnce(s, s.compensation, doneComps);
                compensated.add(s.name);
            } catch (RuntimeException e) {
                errors.put(s.name, e.getMessage());
            }
        }
    }

    static void check(boolean ok) {
        if (!ok) {
            throw new IllegalStateException("self-check failed");
        }
    }

    static void checkAll(Object... pairs) {
        boolean ok = true;
        for (int i = 0; i < pairs.length; i += 2) {
            ok &= java.util.Objects.equals(pairs[i], pairs[i + 1]);
        }
        check(ok);
    }

    public static void main(String[] a) {
        List<String> log = new ArrayList<>();
        Runnable undo = () -> log.add("undo");
        Saga saga = new Saga("o1", List.of(
            new Step("reserve", () -> log.add("reserve"), undo),
            new Step("charge", () -> { throw new RuntimeException("card declined"); }, undo)));
        Result r = saga.run();
        checkAll(Boolean.FALSE, r.success, List.of("reserve"), r.compensated);
        System.out.println("Saga ok");
    }
}
