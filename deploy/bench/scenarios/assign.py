"""Worker-to-group assignment helpers shared by named scenarios."""

from collections.abc import Sequence

HOT = "hot"
SPREAD = "spread"
ALL = "all"


def pin_leading_hot(
    worker_index: int,
    iteration: int,
    groups: Sequence[str],
    concurrency: int,
    hot_count: int,
) -> tuple[str, str]:
    """Pin leading workers to the first hot groups; remaining workers spread."""
    if hot_count < 1:
        raise ValueError("hot_count must be at least 1")
    if hot_count >= len(groups):
        raise ValueError("hot_count must be less than the group count")
    hot = list(groups[:hot_count])
    spread = list(groups[hot_count:])
    if concurrency >= 2:
        pinned = min(hot_count, concurrency - 1)
        if worker_index < pinned:
            return hot[worker_index % len(hot)], HOT
        return spread[(iteration + worker_index) % len(spread)], SPREAD
    if iteration % 2 == 0:
        return hot[(iteration // 2) % len(hot)], HOT
    return spread[(iteration // 2) % len(spread)], SPREAD


def round_robin_all(
    worker_index: int,
    iteration: int,
    groups: Sequence[str],
    series: str = ALL,
) -> tuple[str, str]:
    """Every worker round-robins every group into a single series."""
    return groups[(iteration + worker_index) % len(groups)], series
