import pytest

import unique_ids
from unique_ids import (ClockMovedBackwardsError, SnowflakeGenerator, decode,
                        DEFAULT_EPOCH_MS, MAX_SEQUENCE)


class FakeClock:
    def __init__(self, ms):
        self.ms = ms

    def __call__(self):
        return self.ms / 1000.0

    def advance(self, d=1):
        self.ms += d


START = DEFAULT_EPOCH_MS + 1000


def make(machine, clock):
    return SnowflakeGenerator(machine, clock=clock, sleeper=lambda: clock.advance(1))


def test_unique_across_machines_in_same_millisecond():
    c = FakeClock(START)
    gens = [make(m, c) for m in range(5)]
    ids = [g.next_id() for g in gens for _ in range(100)]
    assert len(set(ids)) == len(ids)


def test_strictly_increasing_per_machine_even_when_time_advances():
    c = FakeClock(START)
    g = make(3, c)
    ids = []
    for i in range(50):
        ids.append(g.next_id())
        if i % 7 == 0:
            c.advance(2)
    assert ids == sorted(ids)
    assert len(set(ids)) == 50


def test_machine_id_and_timestamp_decodable():
    c = FakeClock(START + 123)
    g = make(513, c)
    d = decode(g.next_id())
    assert d.machine_id == 513
    assert d.timestamp_ms == START + 123
    assert d.sequence == 0
    assert decode(g.next_id()).sequence == 1


def test_bit_layout():
    c = FakeClock(DEFAULT_EPOCH_MS + 1)
    g = make(1, c)
    assert g.next_id() == (1 << 22) | (1 << 12)


def test_sequence_rollover_waits_one_millisecond():
    c = FakeClock(START)
    waits = []
    g = SnowflakeGenerator(2, clock=c, sleeper=lambda: (waits.append(1), c.advance(1)))
    ids = [g.next_id() for _ in range(MAX_SEQUENCE + 1)]
    assert not waits  # 4096 ids fit in one ms
    assert {decode(i).timestamp_ms for i in ids} == {START}
    nxt = g.next_id()  # 4097th forces a wait
    assert waits
    d = decode(nxt)
    assert d.timestamp_ms == START + 1
    assert d.sequence == 0
    assert nxt > ids[-1]


def test_backwards_clock_refused():
    c = FakeClock(START)
    g = make(1, c)
    g.next_id()
    c.advance(-5)
    with pytest.raises(ClockMovedBackwardsError):
        g.next_id()


def test_clock_recovers_after_catching_up():
    c = FakeClock(START)
    g = make(1, c)
    first = g.next_id()
    c.advance(-1)
    with pytest.raises(ClockMovedBackwardsError):
        g.next_id()
    c.advance(1)
    assert g.next_id() > first


@pytest.mark.parametrize("bad", [-1, 1024])
def test_machine_id_range_validated(bad):
    with pytest.raises(ValueError):
        SnowflakeGenerator(bad)


def test_time_before_epoch_rejected():
    c = FakeClock(DEFAULT_EPOCH_MS - 10)
    with pytest.raises(ValueError):
        make(1, c).next_id()


def test_ids_fit_in_63_bits_and_custom_epoch():
    c = FakeClock(5000)
    g = SnowflakeGenerator(0, clock=c, epoch_ms=1000)
    i = g.next_id()
    assert 0 < i < (1 << 63)
    assert decode(i, epoch_ms=1000).timestamp_ms == 5000


def test_interrupted_wait_does_not_lead_to_an_id_twice():
    now = [DEFAULT_EPOCH_MS / 1000.0 + 1]

    def interrupted():
        raise KeyboardInterrupt

    gen = SnowflakeGenerator(1, clock=lambda: now[0], sleeper=interrupted)
    ids = {gen.next_id() for _ in range(4096)}
    for _ in range(2):
        with pytest.raises(KeyboardInterrupt):
            gen.next_id()
    now[0] += 0.001
    assert gen.next_id() not in ids
