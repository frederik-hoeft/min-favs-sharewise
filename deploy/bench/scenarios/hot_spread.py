"""Default scenario: one busy group beside a spread set."""

from collections.abc import Mapping, Sequence

from .assign import HOT, SPREAD, pin_shared_hot
from .ops import MIXED

NAME = "hot-spread"
SEED_GROUPS = 4
SEED_USERS = 4
MIN_GROUPS = 2
MIN_USERS = 2
SERIES = (HOT, SPREAD)
OPERATIONS = MIXED


def assign(
    worker_index: int,
    iteration: int,
    groups: Sequence[str],
    concurrency: int,
    hot_groups: int,
    hot_workers: int = 2,
) -> tuple[str, str]:
    return pin_shared_hot(worker_index, iteration, groups, concurrency, hot_workers)


def history(group_index: int, parameters: Mapping) -> tuple[int, int]:
    if group_index == 0:
        return int(parameters["hot_expenses"]), int(parameters["hot_settlements"])
    return int(parameters["setup_expenses"]), int(parameters["setup_settlements"])


def representatives(groups: Sequence[str], parameters: Mapping) -> dict[str, str]:
    return {HOT: groups[0], SPREAD: groups[1]}
