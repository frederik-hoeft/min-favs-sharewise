package de.hsh.favs.sharewise.finance.internal.history;

/**
 * A business change recorded at one financial revision, typed by its journal subject. Each
 * subject carries exactly the payload its journal entry references. P5 adds Settlement and group
 * lifecycle subjects as further permitted types of this one hierarchy, so the shared store stays
 * the only journal writer and every adapter must handle every subject.
 */
public sealed interface FinancialChange permits MonetaryChange {
}
