"""Several busy groups beside a remaining spread set."""

from collections.abc import Mapping, Sequence

from .assign import HOT, SPREAD, pin_leading_hot
from .ops import MIXED

NAME = "multi-hot"
SEED_GROUPS = 4
SEED_USERS = 4
MIN_GROUPS = 3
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
    return pin_leading_hot(worker_index, iteration, groups, concurrency, hot_groups)


def history(group_index: int, parameters: Mapping) -> tuple[int, int]:
    hot_count = int(parameters["hot_groups"])
    if group_index < hot_count:
        return int(parameters["hot_expenses"]), int(parameters["hot_settlements"])
    return int(parameters["setup_expenses"]), int(parameters["setup_settlements"])


def representatives(groups: Sequence[str], parameters: Mapping) -> dict[str, str]:
    hot_count = int(parameters["hot_groups"])
    return {HOT: groups[0], SPREAD: groups[hot_count]}
