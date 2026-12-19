"""Named benchmark scenarios: catalog, load, and shared operation labels.

Each scenario module exports NAME, seed and minimum sizes, SERIES, OPERATIONS,
assign(), history() and representatives(). Shared driver, transport and Compose
stay outside this package.
"""

from __future__ import annotations

from . import (
    hot_spread,
    independent,
    large_group,
    many_small,
    multi_hot,
    read_heavy,
    write_heavy,
)
from .assign import ALL, HOT, SPREAD
from .ops import BALANCES, EXPENSE, HISTORY, MIXED, SETTLEMENT

DEFAULT = hot_spread.NAME
CATALOG = {
    hot_spread.NAME: hot_spread,
    independent.NAME: independent,
    multi_hot.NAME: multi_hot,
    read_heavy.NAME: read_heavy,
    write_heavy.NAME: write_heavy,
    large_group.NAME: large_group,
    many_small.NAME: many_small,
}


class UnknownScenario(ValueError):
    """The requested scenario name is not in the catalog."""


def load(name: str):
    """Return the scenario module for a catalog name."""
    module = CATALOG.get(name)
    if module is None:
        known = ", ".join(sorted(CATALOG))
        raise UnknownScenario(f"Unknown benchmark scenario {name!r}; known: {known}")
    return module


__all__ = (
    "ALL",
    "BALANCES",
    "CATALOG",
    "DEFAULT",
    "EXPENSE",
    "HISTORY",
    "HOT",
    "MIXED",
    "SETTLEMENT",
    "SPREAD",
    "UnknownScenario",
    "load",
)
