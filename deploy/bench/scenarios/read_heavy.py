"""Hot-spread assignment with a read-dominated iteration mix."""

from . import hot_spread
from .ops import BALANCES, EXPENSE, HISTORY, SETTLEMENT

NAME = "read-heavy"
SEED_GROUPS = hot_spread.SEED_GROUPS
SEED_USERS = hot_spread.SEED_USERS
MIN_GROUPS = hot_spread.MIN_GROUPS
MIN_USERS = hot_spread.MIN_USERS
SERIES = hot_spread.SERIES
OPERATIONS = (EXPENSE, SETTLEMENT) + (BALANCES,) * 4 + (HISTORY,) * 4
assign = hot_spread.assign
history = hot_spread.history
representatives = hot_spread.representatives
