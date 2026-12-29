import random

import pytest

import retries_backoff as rb


def flaky(fail_times, exc=rb.RetryableError):
    state = {"calls": 0}

    def fn():
        state["calls"] += 1
        if state["calls"] <= fail_times:
            raise exc("boom")
        return "ok"

    fn.state = state
    return fn


def test_exact_exponential_delays():
    assert [rb.backoff_delay(i, 0.5, 1000) for i in range(5)] == [0.5, 1.0, 2.0, 4.0, 8.0]


def test_delay_is_capped():
    assert [rb.backoff_delay(i, 1, 10) for i in range(6)] == [1, 2, 4, 8, 10, 10]
    assert rb.backoff_delay(10_000, 1, 10) == 10  # no overflow


def test_full_jitter_bounds():
    rng = random.Random(42)
    for attempt in range(8):
        ceiling = min(30, 1 * 2 ** attempt)
        for _ in range(200):
            d = rb.backoff_delay(attempt, 1, 30, jitter=True, rand=rng.random)
            assert 0 <= d <= ceiling


def test_jitter_scales_with_random_source():
    assert rb.backoff_delay(3, 1, 100, True, lambda: 0.0) == 0.0
    assert rb.backoff_delay(3, 1, 100, True, lambda: 0.5) == 4.0
    with pytest.raises(ValueError):
        rb.backoff_delay(3, 1, 100, jitter=True)


def test_invalid_arguments():
    with pytest.raises(ValueError):
        rb.backoff_delay(-1, 1, 10)
    with pytest.raises(ValueError):
        rb.Retrier(0, 1, 10, random.random, lambda d: None)


def test_retries_until_success_with_exact_sleeps():
    slept = []
    fn = flaky(3)
    r = rb.Retrier(5, 1, 100, lambda: 1.0, slept.append)
    assert r.run(fn) == "ok"
    assert fn.state["calls"] == 4
    assert slept == [1, 2, 4]


def test_gives_up_after_max_attempts():
    slept = []
    fn = flaky(100)
    r = rb.Retrier(3, 1, 100, lambda: 1.0, slept.append)
    with pytest.raises(rb.RetriesExhausted) as e:
        r.run(fn)
    assert e.value.attempts == 3
    assert fn.state["calls"] == 3
    assert len(slept) == 2


def test_non_retryable_not_retried():
    slept = []
    fn = flaky(5, exc=rb.NonRetryableError)
    r = rb.Retrier(5, 1, 100, lambda: 1.0, slept.append)
    with pytest.raises(rb.NonRetryableError):
        r.run(fn)
    assert fn.state["calls"] == 1
    assert slept == []


def test_success_first_try_sleeps_never():
    slept = []
    r = rb.Retrier(5, 1, 100, lambda: 1.0, slept.append)
    assert r.run(flaky(0)) == "ok"
    assert slept == []


def test_retry_budget_stops_retry_storm():
    budget = rb.RetryBudget(ratio=0.1, initial=2, maximum=2)
    r = rb.Retrier(10, 1, 10, lambda: 1.0, lambda d: None, budget=budget)
    fn = flaky(100)
    with pytest.raises(rb.RetriesExhausted):
        r.run(fn)
    assert fn.state["calls"] == 3  # first try + 2 budgeted retries
    fn2 = flaky(100)
    with pytest.raises(rb.RetriesExhausted):
        r.run(fn2)
    assert fn2.state["calls"] == 1  # budget empty: no retries at all


def test_budget_refills_on_success():
    budget = rb.RetryBudget(ratio=0.5, initial=0, maximum=5)
    assert not budget.try_spend()
    budget.record_success()
    budget.record_success()
    assert budget.try_spend()
    assert not budget.try_spend()
    for _ in range(100):
        budget.record_success()
    assert budget.tokens == 5


def test_budget_credited_on_successful_run():
    budget = rb.RetryBudget(ratio=0.25, initial=1, maximum=2)
    assert budget.try_spend()
    assert budget.tokens == 0
    r = rb.Retrier(3, 1, 10, lambda: 1.0, lambda d: None, budget=budget)
    assert r.run(flaky(0)) == "ok"
    assert budget.tokens == 0.25


def test_ten_successes_at_ten_percent_pay_for_exactly_one_retry():
    budget = rb.RetryBudget(ratio=0.1, initial=0.0)
    for _ in range(9):
        budget.record_success()
    assert not budget.try_spend()
    budget.record_success()
    assert budget.try_spend()
    assert not budget.try_spend()
