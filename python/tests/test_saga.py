import pytest

from saga import Saga, Step


def make(log, fail_at=None, comp_fail=()):
    def action(name):
        def f():
            if name == fail_at:
                raise RuntimeError("boom " + name)
            log.append("do:" + name)
        return f

    def comp(name):
        def f():
            if name in comp_fail:
                raise RuntimeError("cannot undo " + name)
            log.append("undo:" + name)
        return f

    return [Step(n, action(n), comp(n)) for n in ("a", "b", "c")]


def test_success_path_runs_all_no_compensation():
    log = []
    res = Saga("s1", make(log)).run()
    assert res.success
    assert res.completed == ["a", "b", "c"]
    assert log == ["do:a", "do:b", "do:c"]
    assert res.compensated == [] and res.failed_step is None


def test_failure_compensates_completed_in_reverse():
    log = []
    res = Saga("s1", make(log, fail_at="c")).run()
    assert not res.success
    assert res.failed_step == "c"
    assert res.compensated == ["b", "a"]
    assert log == ["do:a", "do:b", "undo:b", "undo:a"]


def test_failed_step_is_never_compensated():
    log = []
    Saga("s1", make(log, fail_at="b")).run()
    assert "undo:b" not in log
    assert "undo:c" not in log
    assert log == ["do:a", "undo:a"]


def test_first_step_failure_compensates_nothing():
    log = []
    res = Saga("s1", make(log, fail_at="a")).run()
    assert res.compensated == [] and log == []
    assert res.completed == []


def test_later_steps_not_executed_after_failure():
    log = []
    Saga("s1", make(log, fail_at="a")).run()
    assert "do:b" not in log and "do:c" not in log


def test_compensation_failure_is_reported_and_others_continue():
    log = []
    res = Saga("s1", make(log, fail_at="c", comp_fail=("b",))).run()
    assert not res.success
    assert "b" in res.compensation_errors
    assert "cannot undo b" in res.compensation_errors["b"]
    assert res.compensated == ["a"]
    assert "undo:a" in log


def test_rerun_is_idempotent():
    log = []
    saga = Saga("s1", make(log))
    saga.run()
    saga.run()
    assert log == ["do:a", "do:b", "do:c"]


def test_retry_after_compensation_failure_does_not_redo_compensated():
    log = []
    saga = Saga("s1", make(log, fail_at="c", comp_fail=("b",)))
    saga.run()
    first = list(log)
    # actions a, b already applied; compensation of a already done
    saga.run()
    assert log.count("undo:a") == 1
    assert log.count("do:a") == 1
    assert first.count("do:b") == 1


def test_empty_saga_rejected():
    with pytest.raises(ValueError):
        Saga("s", [])


def test_failed_saga_never_goes_forward_again():
    log, broken = [], [True]

    def charge():
        if broken[0]:
            raise RuntimeError("card declined")
        log.append("charge")

    saga = Saga("s1", [Step("reserve", lambda: log.append("reserve"), lambda: log.append("unreserve")),
                       Step("charge", charge, lambda: log.append("refund"))])
    assert not saga.run().success
    broken[0] = False
    res = saga.run()  # charging now would sell stock that was given back
    assert not res.success and res.failed_step == "charge"
    assert log == ["reserve", "unreserve"]


def test_rerun_retries_only_the_stuck_compensation():
    log, stuck = [], ["b"]
    saga = Saga("s1", make(log, fail_at="c", comp_fail=stuck))
    assert saga.run().compensated == ["a"]
    stuck.clear()
    res = saga.run()
    assert res.compensated == ["b", "a"] and res.compensation_errors == {}
    assert log.count("undo:a") == 1 and log.count("undo:b") == 1


def test_step_names_must_be_unique():
    step = Step("pay", lambda: None, lambda: None)
    with pytest.raises(ValueError):
        Saga("s", [step, step])
