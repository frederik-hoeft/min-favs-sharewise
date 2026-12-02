package de.hsh.favs.sharewise.finance.internal.history;

/** Operation recorded by a journal entry, independent of its subject. */
public enum ChangeKind {
    /** Establishes a previously absent logical key. */
    CREATE,
    /** Replaces the latest live version of an existing key. */
    UPDATE,
    /** Adds the terminal deleted version of an existing live key. */
    DELETE
}
