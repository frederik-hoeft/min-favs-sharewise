package de.hsh.favs.sharewise.finance.internal.query;

import de.hsh.favs.sharewise.shared.infra.identifiers.UuidComparators;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The actor set of an entity response (QRY-E05): every actor the listed versions refer to, plus the
 * caller if Finance retains an actor for them, and no one else. Each actor occurs once, in canonical
 * lowercase UUID order, with its current state. A caller without an actor is omitted, never reported
 * as active.
 */
public final class ActorSets {

    private static final Comparator<ActorReference> BY_USER =
            Comparator.comparing(ActorReference::userId, UuidComparators.CANONICAL);

    private ActorSets() {
    }

    /**
     * Selects the response's actors from the group's retained actors as read by the same statement.
     * A referenced ID without a retained actor contradicts the schema's actor references and is a
     * data-contract error ({@code IllegalStateException}).
     */
    public static List<ActorReference> select(Collection<ActorReference> retained, Collection<UUID> referenced,
            UUID caller) {
        Objects.requireNonNull(retained, "retained");
        Objects.requireNonNull(referenced, "referenced");
        Objects.requireNonNull(caller, "caller");
        Set<UUID> wanted = new HashSet<>(referenced);
        List<ActorReference> selected = new ArrayList<>(wanted.size() + 1);
        for (ActorReference actor : retained) {
            if (wanted.remove(actor.userId()) || actor.userId().equals(caller)) {
                selected.add(actor);
            }
        }
        if (!wanted.isEmpty()) {
            throw new IllegalStateException("Referenced users without a retained Finance actor: " + wanted);
        }
        selected.sort(BY_USER);
        for (int index = 1; index < selected.size(); index++) {
            if (selected.get(index - 1).userId().equals(selected.get(index).userId())) {
                throw new IllegalStateException("Duplicate Finance actor: " + selected.get(index).userId());
            }
        }
        return List.copyOf(selected);
    }
}
