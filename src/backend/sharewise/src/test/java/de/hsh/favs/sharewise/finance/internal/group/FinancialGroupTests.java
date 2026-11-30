package de.hsh.favs.sharewise.finance.internal.group;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class FinancialGroupTests {

    @Test
    void snapshotRequiresIdentityLifecycleAndRevision() {
        UUID id = UUID.randomUUID();
        assertThrows(NullPointerException.class,
                () -> new FinancialGroup(null, FinancialGroupState.PROVISIONING, new FinancialRevision(0)));
        assertThrows(NullPointerException.class, () -> new FinancialGroup(id, null, new FinancialRevision(0)));
        assertThrows(NullPointerException.class,
                () -> new FinancialGroup(id, FinancialGroupState.OPEN, null));
        FinancialRevision zero = new FinancialRevision(0);
        FinancialRevision maximum = new FinancialRevision(Long.MAX_VALUE);
        assertEquals(zero, new FinancialGroup(id, FinancialGroupState.PROVISIONING, zero).currentRevision());
        assertEquals(maximum, new FinancialGroup(id, FinancialGroupState.ARCHIVED, maximum).currentRevision());
    }
}
