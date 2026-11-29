package de.hsh.favs.sharewise.finance.internal.accounting;

import java.util.List;

public sealed interface SplitConfiguration permits SplitConfiguration.Equal, SplitConfiguration.Fixed {
    record Equal() implements SplitConfiguration {}

    record Fixed(List<AllocationCandidate> allocations) implements SplitConfiguration {
        public Fixed {
            allocations = List.copyOf(allocations);
        }
    }
}
