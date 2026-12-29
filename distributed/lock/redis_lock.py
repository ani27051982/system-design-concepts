"""Redis lease lock with fencing tokens (distributed counterpart of python/distributed_locks.py).

Same ideas: ``acquire`` returns a ``Lease`` with a strictly increasing fencing
token or None; ``renew``; ``release``; ``holder``; and a ``FencedResource`` that
rejects tokens lower than the highest it has seen.

Redis layout per lock name:
  lock:<name>        value "<owner>:<token>", set with SET NX PX <ttl>  (the lease)
  lock:<name>:token  INCR counter (the fencing token; never expires)

Acquire runs as one Lua script (if the lease key is free: INCR the counter, then
SET the lease with the new token) so a loser cannot burn a token and two racing
acquirers cannot receive tokens out of order. In Redis Cluster both keys would
have to live in one hash slot, for example with the prefix "lock:{<name>}". Release and renew are compare-and-delete / compare-and-PEXPIRE scripts,
so a client whose lease expired can never delete or extend someone else's lease.

Caveat (same as the in-memory version): this is a single Redis node. A failover
can lose the lease or token counter; it is NOT a consensus-grade lock. The
fencing token checked by the resource is what protects correctness.
"""
from typing import List, NamedTuple, Optional, Tuple

import redis

ACQUIRE_LUA = """
if redis.call('EXISTS', KEYS[1]) == 1 then
  return 0
end
local token = redis.call('INCR', KEYS[2])
redis.call('SET', KEYS[1], ARGV[1] .. ':' .. token, 'NX', 'PX', ARGV[2])
return token
"""

RELEASE_LUA = """
if redis.call('GET', KEYS[1]) == ARGV[1] then
  return redis.call('DEL', KEYS[1])
end
return 0
"""

RENEW_LUA = """
if redis.call('GET', KEYS[1]) == ARGV[1] then
  return redis.call('PEXPIRE', KEYS[1], ARGV[2])
end
return 0
"""


class Lease(NamedTuple):
    name: str
    owner: str
    token: int


class StaleTokenError(Exception):
    """The resource saw a newer fencing token and refuses this write."""


class RedisLockService:
    def __init__(self, client: "redis.Redis", default_ttl_ms: int = 10_000,
                 prefix: str = "lock:") -> None:
        self._r = client
        self._ttl = default_ttl_ms
        self._prefix = prefix
        self._acquire = client.register_script(ACQUIRE_LUA)
        self._release = client.register_script(RELEASE_LUA)
        self._renew = client.register_script(RENEW_LUA)

    def _key(self, name: str) -> str:
        return self._prefix + name

    @staticmethod
    def _value(lease: Lease) -> str:
        return "%s:%d" % (lease.owner, lease.token)

    def acquire(self, name: str, owner: str, ttl_ms: Optional[int] = None) -> Optional[Lease]:
        ttl_ms = self._ttl if ttl_ms is None else ttl_ms
        if ttl_ms <= 0:
            raise ValueError("ttl must be positive")
        token = int(self._acquire(keys=[self._key(name), self._key(name) + ":token"],
                                  args=[owner, ttl_ms]))
        return Lease(name, owner, token) if token > 0 else None

    def renew(self, lease: Lease, ttl_ms: Optional[int] = None) -> bool:
        ttl_ms = self._ttl if ttl_ms is None else ttl_ms
        if ttl_ms <= 0:
            raise ValueError("ttl must be positive")  # PEXPIRE with 0 would delete the lease
        return bool(self._renew(keys=[self._key(lease.name)],
                                args=[self._value(lease), ttl_ms]))

    def release(self, lease: Lease) -> bool:
        return bool(self._release(keys=[self._key(lease.name)], args=[self._value(lease)]))

    def holder(self, name: str) -> Optional[str]:
        v = self._r.get(self._key(name))
        if v is None:
            return None
        if isinstance(v, bytes):
            v = v.decode()
        return v.rsplit(":", 1)[0]


class FencedResource:
    """A storage that accepts writes only with a token >= the highest seen."""

    def __init__(self) -> None:
        self.max_token = 0
        self.value: Optional[str] = None
        self.log: List[Tuple[int, str]] = []

    def write(self, token: int, value: str) -> None:
        if token < self.max_token:
            raise StaleTokenError("token %d < highest seen %d" % (token, self.max_token))
        self.max_token = token
        self.value = value
        self.log.append((token, value))
