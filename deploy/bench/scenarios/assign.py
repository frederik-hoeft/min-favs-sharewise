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
    """Pin one leading worker to each hot group; remaining workers spread."""
    if hot_count < 1:
        raise ValueError("hot_count must be at least 1")
    if hot_count >= len(groups):
        raise ValueError("hot_count must be less than the group count")
    if concurrency >= 2 and concurrency <= hot_count:
        raise ValueError("concurrency must exceed hot_count so the spread series has a worker")
    hot = list(groups[:hot_count])
    spread = list(groups[hot_count:])
    if concurrency >= 2:
        if worker_index < hot_count:
            return hot[worker_index], HOT
        return spread[(iteration + worker_index) % len(spread)], SPREAD
    if iteration % 2 == 0:
        return hot[(iteration // 2) % len(hot)], HOT
    return spread[(iteration // 2) % len(spread)], SPREAD


def pin_shared_hot(
    worker_index: int,
    iteration: int,
    groups: Sequence[str],
    concurrency: int,
    hot_workers: int,
) -> tuple[str, str]:
    """Pin several workers onto the first group; remaining workers spread."""
    if hot_workers < 1:
        raise ValueError("hot_workers must be at least 1")
    if len(groups) < 2:
        raise ValueError("shared-hot assignment needs a spread group")
    if concurrency >= 2 and concurrency <= hot_workers:
        raise ValueError("concurrency must exceed hot_workers so the spread series has a worker")
    hot = groups[0]
    spread = list(groups[1:])
    if concurrency >= 2:
        if worker_index < hot_workers:
            return hot, HOT
        return spread[(iteration + worker_index) % len(spread)], SPREAD
    if iteration % 2 == 0:
        return hot, HOT
    return spread[(iteration // 2) % len(spread)], SPREAD


def round_robin_all(
    worker_index: int,
    iteration: int,
    groups: Sequence[str],
    series: str = ALL,
) -> tuple[str, str]:
    """Every worker round-robins every group into a single series."""
    return groups[(iteration + worker_index) % len(groups)], series
