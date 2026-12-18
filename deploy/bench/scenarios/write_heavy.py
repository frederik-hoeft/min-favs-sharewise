"""Hot-spread assignment with a write-dominated iteration mix."""

from . import hot_spread
from .ops import BALANCES, EXPENSE, SETTLEMENT

NAME = "write-heavy"
SEED_GROUPS = hot_spread.SEED_GROUPS
SEED_USERS = hot_spread.SEED_USERS
MIN_GROUPS = hot_spread.MIN_GROUPS
MIN_USERS = hot_spread.MIN_USERS
SERIES = hot_spread.SERIES
OPERATIONS = (EXPENSE,) * 4 + (SETTLEMENT,) * 2 + (BALANCES,)
assign = hot_spread.assign
history = hot_spread.history
representatives = hot_spread.representatives
