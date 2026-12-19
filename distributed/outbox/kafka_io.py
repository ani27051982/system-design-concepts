"""Kafka adapters (kafka-python) behind the tiny Publisher interface."""
import json
from typing import Any, Dict, List

from kafka import KafkaConsumer, KafkaProducer
from kafka.errors import KafkaError

from .core import BrokerError


class KafkaPublisher:
    def __init__(self, bootstrap: str, topic: str, timeout: float = 10.0) -> None:
        self._topic = topic
        self._timeout = timeout
        self._producer = KafkaProducer(
            bootstrap_servers=bootstrap, acks="all",
            key_serializer=lambda k: k.encode(),
            value_serializer=lambda v: json.dumps(v).encode())

    def publish(self, key: str, message: Dict[str, Any]) -> None:
        try:  # synchronous: wait for the broker ack before the relay marks the row sent
            self._producer.send(self._topic, key=key, value=message).get(timeout=self._timeout)
        except KafkaError as e:
            raise BrokerError(str(e))

    def close(self) -> None:
        self._producer.close()


def read_messages(bootstrap: str, topic: str, group_id: str,
                  timeout_ms: int = 5000) -> List[Dict[str, Any]]:
    """Read everything currently available for a consumer group (earliest offset)."""
    c = KafkaConsumer(topic, bootstrap_servers=bootstrap, group_id=group_id,
                      auto_offset_reset="earliest", enable_auto_commit=False,
                      consumer_timeout_ms=timeout_ms,
                      value_deserializer=lambda v: json.loads(v.decode()))
    try:
        return [m.value for m in c]
    finally:
        c.close()
