package de.hsh.favs.sharewise.finance.internal.accounting;

/** Stable semantic failures; REST status and textual decoding belong to adapters. */
public enum SplitIssue {
    INVALID_TOTAL,
    INVALID_PARTICIPANTS,
    INVALID_ALLOCATIONS,
    INVALID_SHARE,
    NONCONSERVATION
}
