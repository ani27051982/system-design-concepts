"""Orchestrated saga with compensations.

What it is: a distributed transaction split into local steps, each with a
compensating action. If step N fails, the orchestrator runs the compensations
of the steps that completed (N-1 .. 1) in reverse order. The failed step is
never compensated, since it did not complete. Steps are keyed by saga id +
step name, so re-running a step or compensation is a no-op (idempotent). A saga
that failed stays failed: calling run() again only retries the compensations
that did not succeed, and a new attempt needs a new saga with a new id.

"Failed" here means the action surely had no effect. A real call that timed out
may have worked, so look up its outcome, or compensate that step too.

Production note: persist the saga log (state per step) durably so a crashed
orchestrator can resume, retry compensations with backoff, add timeouts, and
run steps over real service calls or messages.
"""
from typing import Callable, Dict, List, NamedTuple, Optional, Set, Tuple


class Step(NamedTuple):
    name: str
    action: Callable[[], None]
    compensation: Callable[[], None]


class SagaResult(NamedTuple):
    success: bool
    completed: List[str]
    failed_step: Optional[str]
    compensated: List[str]
    compensation_errors: Dict[str, str]


class Saga:
    def __init__(self, saga_id: str, steps: List[Step]) -> None:
        if not steps:
            raise ValueError("a saga needs at least one step")
        if len({s.name for s in steps}) != len(steps):
            raise ValueError("step names must be unique")  # they are the idempotency keys
        self.saga_id = saga_id
        self.steps = steps
        self._done_actions = set()  # type: Set[Tuple[str, str]]
        self._done_comps = set()  # type: Set[Tuple[str, str]]
        self._failed = None  # type: Optional[Tuple[List[str], str]]  # (completed, failed step)

    def _run_once(self, step: Step, fn: Callable[[], None], done: Set[Tuple[str, str]]) -> None:
        key = (self.saga_id, step.name)
        if key in done:  # idempotent: already applied
            return
        fn()
        done.add(key)

    def run(self) -> SagaResult:
        if self._failed is not None:
            # never go forward again: the completed steps have been undone
            return self._undo(*self._failed)
        completed = []  # type: List[str]
        for step in self.steps:
            try:
                self._run_once(step, step.action, self._done_actions)
            except Exception:
                self._failed = (completed, step.name)
                return self._undo(completed, step.name)
            completed.append(step.name)
        return SagaResult(True, completed, None, [], {})

    def _undo(self, completed: List[str], failed_step: str) -> SagaResult:
        compensated, errors = self._compensate(completed)
        return SagaResult(False, list(completed), failed_step, compensated, errors)

    def _compensate(self, completed: List[str]) -> Tuple[List[str], Dict[str, str]]:
        by_name = {s.name: s for s in self.steps}
        compensated = []  # type: List[str]
        errors = {}  # type: Dict[str, str]
        for name in reversed(completed):
            step = by_name[name]
            try:
                self._run_once(step, step.compensation, self._done_comps)
                compensated.append(name)
            except Exception as exc:  # keep going; report what is stuck
                errors[name] = str(exc)
        return compensated, errors


if __name__ == "__main__":
    log = []  # type: List[str]

    def boom() -> None:
        raise RuntimeError("card declined")

    saga = Saga("o1", [
        Step("reserve", lambda: log.append("reserve"), lambda: log.append("unreserve")),
        Step("charge", boom, lambda: log.append("refund")),
    ])
    res = saga.run()
    assert not res.success and res.compensated == ["reserve"]
    assert log == ["reserve", "unreserve"]
    print("saga ok")
