"""Equal load across every group, for a sharding-aggregation contrast."""

from collections.abc import Mapping, Sequence

from .assign import ALL, round_robin_all
from .ops import MIXED

NAME = "independent"
SEED_GROUPS = 4
SEED_USERS = 4
MIN_GROUPS = 1
MIN_USERS = 2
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
    return int(parameters["setup_expenses"]), int(parameters["setup_settlements"])


def representatives(groups: Sequence[str], parameters: Mapping) -> dict[str, str]:
    return {ALL: groups[0]}
