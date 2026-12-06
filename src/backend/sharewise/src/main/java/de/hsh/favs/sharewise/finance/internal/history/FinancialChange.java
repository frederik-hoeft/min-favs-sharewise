package de.hsh.favs.sharewise.finance.internal.history;

/**
 * A business change recorded at one financial revision, typed by its journal subject. Each
 * subject carries exactly the payload its journal entry references. Monetary changes carry an Expense or Settlement version;
 * a {@link LifecycleChange} carries the group's new state. The shared store stays
 * the only journal writer and every adapter must handle every subject.
 */
public sealed interface FinancialChange permits MonetaryChange, LifecycleChange {
}
