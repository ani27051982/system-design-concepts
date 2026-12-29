import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SagaTest {
    List<String> log;

    @BeforeEach
    void setUp() {
        log = new ArrayList<>();
    }

    Saga make(String failAt, String compFail) {
        List<Saga.Step> steps = new ArrayList<>();
        for (String n : new String[] {"a", "b", "c"}) {
            steps.add(new Saga.Step(n,
                () -> {
                    if (n.equals(failAt)) throw new RuntimeException("boom " + n);
                    log.add("do:" + n);
                },
                () -> {
                    if (n.equals(compFail)) throw new RuntimeException("cannot undo " + n);
                    log.add("undo:" + n);
                }));
        }
        return new Saga("s1", steps);
    }

    @Test
    void successPathRunsAllWithoutCompensation() {
        Saga.Result r = make(null, null).run();
        assertTrue(r.success);
        assertEquals(List.of("a", "b", "c"), r.completed);
        assertEquals(List.of("do:a", "do:b", "do:c"), log);
        assertTrue(r.compensated.isEmpty());
        assertNull(r.failedStep);
    }

    @Test
    void failureCompensatesCompletedInReverse() {
        Saga.Result r = make("c", null).run();
        assertFalse(r.success);
        assertEquals("c", r.failedStep);
        assertEquals(List.of("b", "a"), r.compensated);
        assertEquals(List.of("do:a", "do:b", "undo:b", "undo:a"), log);
    }

    @Test
    void failedStepNeverCompensated() {
        make("b", null).run();
        assertFalse(log.contains("undo:b"));
        assertFalse(log.contains("undo:c"));
        assertEquals(List.of("do:a", "undo:a"), log);
    }

    @Test
    void firstStepFailureCompensatesNothing() {
        Saga.Result r = make("a", null).run();
        assertTrue(r.compensated.isEmpty());
        assertTrue(r.completed.isEmpty());
        assertTrue(log.isEmpty());
    }

    @Test
    void laterStepsNotExecutedAfterFailure() {
        make("a", null).run();
        assertFalse(log.contains("do:b"));
        assertFalse(log.contains("do:c"));
    }

    @Test
    void compensationFailureIsReportedAndOthersContinue() {
        Saga.Result r = make("c", "b").run();
        assertFalse(r.success);
        assertTrue(r.compensationErrors.containsKey("b"));
        assertEquals("cannot undo b", r.compensationErrors.get("b"));
        assertEquals(List.of("a"), r.compensated);
        assertTrue(log.contains("undo:a"));
    }

    @Test
    void rerunIsIdempotent() {
        Saga s = make(null, null);
        s.run();
        s.run();
        assertEquals(List.of("do:a", "do:b", "do:c"), log);
    }

    @Test
    void retryDoesNotRedoCompletedWork() {
        Saga s = make("c", "b");
        s.run();
        s.run();
        assertEquals(1, log.stream().filter("undo:a"::equals).count());
        assertEquals(1, log.stream().filter("do:a"::equals).count());
    }

    @Test
    void emptySagaRejected() {
        assertThrows(IllegalArgumentException.class, () -> new Saga("s", new ArrayList<>()));
    }

    @Test
    void classIsInstantiableWithSingleStep() {
        Saga s = new Saga("one", List.of(new Saga.Step("x", () -> log.add("x"), () -> log.add("ux"))));
        assertTrue(s.run().success);
        assertEquals(List.of("x"), log);
    }

    @Test
    void mainPrintsOk() {
        java.io.PrintStream old = System.out;
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        try {
            System.setOut(new java.io.PrintStream(buf));
            Saga.main(new String[0]);
        } finally {
            System.setOut(old);
        }
        assertTrue(buf.toString().contains("Saga ok"));
    }

    @Test
    void selfCheckPassesOnTrueAndThrowsOnFalse() {
        Saga.check(true);
        assertThrows(IllegalStateException.class, () -> Saga.check(false));
    }

    @Test
    void checkAllComparesPairs() {
        Saga.checkAll(1, 1, "a", "a");
        assertThrows(IllegalStateException.class, () -> Saga.checkAll(1, 1, "a", "b"));
    }

    @Test
    void failedSagaNeverGoesForwardAgain() {
        boolean[] broken = {true};
        Saga s = new Saga("s1", List.of(
            new Saga.Step("reserve", () -> log.add("reserve"), () -> log.add("unreserve")),
            new Saga.Step("charge", () -> {
                if (broken[0]) throw new RuntimeException("card declined");
                log.add("charge");
            }, () -> log.add("refund"))));
        assertFalse(s.run().success);
        broken[0] = false;
        Saga.Result r = s.run(); // charging now would sell stock that was given back
        assertFalse(r.success);
        assertEquals("charge", r.failedStep);
        assertEquals(List.of("reserve", "unreserve"), log);
    }

    @Test
    void stepNamesMustBeUnique() {
        Saga.Step step = new Saga.Step("pay", () -> { }, () -> { });
        assertThrows(IllegalArgumentException.class, () -> new Saga("s", List.of(step, step)));
    }
}
