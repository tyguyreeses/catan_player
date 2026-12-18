"""First-settlement policies consume only the observation and current legal setup descriptors."""
from typing import Protocol


class FirstPlacementPolicy(Protocol):
    def choose(self, observation: dict, choices: list[dict]) -> int: ...
