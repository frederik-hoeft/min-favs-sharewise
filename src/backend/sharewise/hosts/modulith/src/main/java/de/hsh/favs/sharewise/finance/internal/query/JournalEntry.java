package de.hsh.favs.sharewise.finance.internal.query;

/**
 * One entry of a group's financial journal: the common provenance of the revision it records and a
 * subject variant with the compact payload of exactly the version or transition it records. The type
 * is sealed by subject, so a new subject is added as a variant of this type and
 * of its one adapter mapping, and the compiler finds every consumer that must handle it.
 */
public sealed interface JournalEntry permits ExpenseJournalEntry, SettlementJournalEntry, GroupJournalEntry {

    /** The actor, revision and recording time of the entry. */
    ChangeMetadata change();
}
