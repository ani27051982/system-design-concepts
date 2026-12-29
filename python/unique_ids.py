"""Snowflake-style unique id generator.

What it is: a 64-bit id made of 41 bits of milliseconds since a custom epoch,
10 bits of machine id and 12 bits of per-millisecond sequence. Ids are
roughly time-ordered, unique across machines without coordination, and a
single machine can mint 4096 ids per millisecond.

Layout (most significant first): 1 unused sign bit | 41 timestamp | 10 machine | 12 sequence.

Production note: machine ids must be assigned centrally (ZooKeeper, etcd,
config) so two hosts never share one; real systems also persist or guard the
last timestamp across restarts, and alert on clock skew instead of only
raising. The default sleeper here is a short real sleep; inject your own.
"""
import time
from typing import Callable, NamedTuple

TIMESTAMP_BITS = 41
MACHINE_BITS = 10
SEQUENCE_BITS = 12
MAX_MACHINE = (1 << MACHINE_BITS) - 1
MAX_SEQUENCE = (1 << SEQUENCE_BITS) - 1
MAX_TIMESTAMP = (1 << TIMESTAMP_BITS) - 1

# 2020-01-01T00:00:00Z in milliseconds
DEFAULT_EPOCH_MS = 1577836800000


class ClockMovedBackwardsError(Exception):
    """Raised when the clock reads earlier than the last issued id's time."""


class DecodedId(NamedTuple):
    timestamp_ms: int  # absolute unix milliseconds
    machine_id: int
    sequence: int


class SnowflakeGenerator:
    def __init__(
        self,
        machine_id: int,
        clock: Callable[[], float] = time.time,
        epoch_ms: int = DEFAULT_EPOCH_MS,
        sleeper: Callable[[], None] = lambda: time.sleep(0.0005),
    ) -> None:
        if not 0 <= machine_id <= MAX_MACHINE:
            raise ValueError("machine_id must be in 0..%d" % MAX_MACHINE)
        self.machine_id = machine_id
        self._clock = clock
        self._epoch_ms = epoch_ms
        self._sleeper = sleeper
        self._last_ms = -1
        self._sequence = 0

    def _now_ms(self) -> int:
        return int(self._clock() * 1000 + 1e-6)

    def next_id(self) -> int:
        now = self._now_ms()
        if now < self._last_ms:
            raise ClockMovedBackwardsError(
                "clock moved back by %d ms" % (self._last_ms - now))
        sequence = 0
        if now == self._last_ms:
            sequence = (self._sequence + 1) & MAX_SEQUENCE
            if sequence == 0:
                # 4096 ids already used this millisecond: wait for the next one
                while now <= self._last_ms:
                    self._sleeper()
                    now = self._now_ms()
        # only now: if the wait is interrupted, the old state still blocks reused ids
        self._sequence = sequence
        self._last_ms = now
        offset = now - self._epoch_ms
        if offset < 0 or offset > MAX_TIMESTAMP:
            raise ValueError("timestamp outside the 41-bit range for this epoch")
        return (offset << (MACHINE_BITS + SEQUENCE_BITS)) | (
            self.machine_id << SEQUENCE_BITS) | self._sequence


def decode(snowflake: int, epoch_ms: int = DEFAULT_EPOCH_MS) -> DecodedId:
    sequence = snowflake & MAX_SEQUENCE
    machine = (snowflake >> SEQUENCE_BITS) & MAX_MACHINE
    offset = snowflake >> (SEQUENCE_BITS + MACHINE_BITS)
    return DecodedId(offset + epoch_ms, machine, sequence)


if __name__ == "__main__":
    t = [DEFAULT_EPOCH_MS / 1000.0 + 5]
    g = SnowflakeGenerator(7, clock=lambda: t[0])
    a, b = g.next_id(), g.next_id()
    assert a < b and decode(a).machine_id == 7
    print("unique_ids ok")
