"""Two wide groups with deep journals."""

from collections.abc import Mapping, Sequence

from .assign import ALL, round_robin_all
from .ops import MIXED

NAME = "large-group"
SEED_GROUPS = 2
SEED_USERS = 16
MIN_GROUPS = 2
MIN_USERS = 16
SERIES = (ALL,)
OPERATIONS = MIXED


def assign(
    worker_index: int,
    iteration: int,
    groups: Sequence[str],
    concurrency: int,
    hot_groups: int,
    hot_workers: int = 2,
) -> tuple[str, str]:
    return round_robin_all(worker_index, iteration, groups)


def history(group_index: int, parameters: Mapping) -> tuple[int, int]:
    return int(parameters["hot_expenses"]), int(parameters["hot_settlements"])


def representatives(groups: Sequence[str], parameters: Mapping) -> dict[str, str]:
    return {ALL: groups[0]}
