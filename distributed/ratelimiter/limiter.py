"""Redis token-bucket rate limiter (distributed counterpart of python/rate_limiting.py).

Same algorithm as ``TokenBucket`` there: capacity, refill_rate tokens/second,
``cost`` per request, injectable ``clock``. State lives in Redis, one hash per
client id (``tokens``, ``ts``), and check-and-update runs as ONE Lua script so
concurrent app servers cannot race. The script is loaded once and invoked with
EVALSHA. The current time is passed in as an ARGV (never read inside the
script), so tests are deterministic. Each key gets a TTL of the time needed to
refill a full bucket: after that the state is indistinguishable from a fresh
bucket, so idle clients are evicted for free.

App servers' clocks differ a little. The script therefore keeps the latest time it
has seen: a server whose clock is behind gets no refill, and the next one that is
ahead cannot be paid for the same second again.

Note: the TTL is real Redis time, while ``now`` comes from the injected clock.
With a production clock (time.time) the two agree; with a fake clock in tests
keep test durations short relative to the TTL.
"""
import math
from typing import Callable, Tuple

import redis

TOKEN_BUCKET_LUA = """
local capacity = tonumber(ARGV[1])
local rate     = tonumber(ARGV[2])
local now      = tonumber(ARGV[3])
local cost     = tonumber(ARGV[4])
local ttl_ms    = tonumber(ARGV[5])
local data   = redis.call('HMGET', KEYS[1], 'tokens', 'ts')
local tokens = tonumber(data[1])
local ts     = tonumber(data[2])
if tokens == nil then
  tokens = capacity
  ts = now
end
now = math.max(now, ts)  -- never go back, or servers with different clocks refill the same second twice
tokens = math.min(capacity, tokens + (now - ts) * rate)
local allowed = 0
if tokens >= cost then
  tokens = tokens - cost
  allowed = 1
end
redis.call('HSET', KEYS[1], 'tokens', string.format('%.17g', tokens), 'ts', string.format('%.17g', now))
redis.call('PEXPIRE', KEYS[1], ttl_ms)
return {allowed, string.format('%.17g', tokens)}
"""


class RedisTokenBucket:
    def __init__(self, client: "redis.Redis", capacity: float, refill_rate: float,
                 clock: Callable[[], float], prefix: str = "rl:") -> None:
        if capacity <= 0 or refill_rate <= 0:
            raise ValueError("capacity and refill_rate must be positive")
        self._r = client
        self.capacity = float(capacity)
        self.refill_rate = float(refill_rate)
        self._clock = clock
        self._prefix = prefix
        self._ttl_ms = int(math.ceil(capacity / refill_rate * 1000.0))
        self._sha = client.script_load(TOKEN_BUCKET_LUA)

    def key(self, client_id: str) -> str:
        return self._prefix + client_id

    def check(self, client_id: str, cost: float = 1.0) -> Tuple[bool, float]:
        """Return (allowed, tokens_left_after_decision)."""
        if cost <= 0:
            raise ValueError("cost must be positive")
        args = (1, self.key(client_id), self.capacity, self.refill_rate,
                repr(float(self._clock())), cost, self._ttl_ms)
        try:
            res = self._r.evalsha(self._sha, *args)
        except redis.exceptions.NoScriptError:  # script cache flushed / failover
            self._sha = self._r.script_load(TOKEN_BUCKET_LUA)
            res = self._r.evalsha(self._sha, *args)
        left = res[1]
        if isinstance(left, bytes):
            left = left.decode()
        return bool(int(res[0])), float(left)

    def allow(self, client_id: str, cost: float = 1.0) -> bool:
        return self.check(client_id, cost)[0]
