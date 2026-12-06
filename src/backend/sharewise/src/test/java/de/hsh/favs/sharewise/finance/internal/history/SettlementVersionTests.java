package de.hsh.favs.sharewise.finance.internal.history;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SettlementVersionTests {
    private final UUID group = UUID.randomUUID();
    private final UUID key = UUID.randomUUID();
    private final UUID sender = UUID.randomUUID();
    private final UUID recipient = UUID.randomUUID();
    private final FinancialRevision first = new FinancialRevision(1);
    private final ExpenseAmount amount = new ExpenseAmount(ExpenseAmount.MAX_VALUE);

    @Test
    void versionsRetainIdentityAndPartiesAndTombstoneRetainsAmount() {
        SettlementVersion created = new SettlementVersion(group, key, first, sender, recipient, amount, false);
        SettlementVersion corrected = created.correctedAt(first.next(), new ExpenseAmount(1));
        SettlementVersion removed = corrected.tombstoneAt(first.next().next());
        assertEquals(new SettlementVersion(group, key, first.next(), sender, recipient, new ExpenseAmount(1), false), corrected);
        assertEquals(new SettlementVersion(group, key, first.next().next(), sender, recipient, new ExpenseAmount(1), true), removed);
        assertFalse(created.deleted());
        assertEquals(amount, created.amount());
        assertThrows(IllegalStateException.class, () -> removed.correctedAt(removed.revision().next(), amount));
        assertThrows(IllegalStateException.class, () -> removed.tombstoneAt(removed.revision().next()));
        assertThrows(IllegalArgumentException.class, () -> created.correctedAt(first, amount));
        assertThrows(IllegalArgumentException.class, () -> created.tombstoneAt(first));
    }

    @Test
    void validatesStoredVersionInvariants() {
        assertThrows(IllegalArgumentException.class, () -> new SettlementVersion(group, key, first, sender, sender, amount, false));
        assertThrows(IllegalArgumentException.class, () -> new SettlementVersion(group, key, first, sender, recipient, new ExpenseAmount(0), false));
        assertThrows(IllegalArgumentException.class, () -> new SettlementVersion(group, key, new FinancialRevision(0), sender, recipient, amount, false));
        assertThrows(NullPointerException.class, () -> new SettlementVersion(group, key, first, null, recipient, amount, false));
    }

    @Test
    void typedChangeRequiresMatchingKindAndEitherAuthor() {
        SettlementVersion live = new SettlementVersion(group, key, first, sender, recipient, amount, false);
        SettlementChange change = new SettlementChange(live, ChangeKind.CREATE);
        change.requireAuthor(sender);
        change.requireAuthor(recipient);
        assertTrue(live.isParty(recipient));
        assertFalse(live.isParty(group));
        assertThrows(IllegalStateException.class, () -> change.requireAuthor(group));
        assertThrows(IllegalArgumentException.class, () -> new SettlementChange(live, ChangeKind.DELETE));
        assertThrows(IllegalArgumentException.class, () -> new SettlementChange(live.tombstoneAt(first.next()), ChangeKind.UPDATE));
    }
}
