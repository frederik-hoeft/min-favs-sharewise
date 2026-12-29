package de.hsh.favs.sharewise.finance.internal.projection;

/**
 * Successful result of applying a membership fact, after which the fact may be acknowledged. Only
 * {@link #INSERTED} and {@link #SUPERSEDED} wrote to Finance state.
 */
public enum MembershipOutcome {
    /** The actor was previously unknown and is now retained, possibly as a removed tombstone. */
    INSERTED,
    /** The fact's revision was newer than the retained actor's, whose state and revision it replaced. */
    SUPERSEDED,
    /** The fact's revision was not newer than the retained actor's, which was left untouched. */
    UNCHANGED
}
