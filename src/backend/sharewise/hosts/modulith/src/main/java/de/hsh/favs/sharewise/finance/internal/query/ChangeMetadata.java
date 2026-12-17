package de.hsh.favs.sharewise.finance.internal.query;

import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * The provenance of one immutable entity version: the actor, revision and recording time of the
 * journal entry at exactly that version's revision. It describes the selected version, never the
 * creation or the latest entry of the entity unless that is the selected version. The time is the
 * start of the recording transaction, not the commit time or a payment date; the revision orders
 * changes.
 */
public record ChangeMetadata(UUID actorId, FinancialRevision revision, Instant createdAt) {

    public ChangeMetadata {
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(revision, "revision").requirePositive();
        Objects.requireNonNull(createdAt, "createdAt");
    }
}
