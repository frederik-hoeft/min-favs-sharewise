import { isCanonicalUuid } from './identifiers.ts';
import { isExpenseAmount, Money, type Currency } from './money.ts';

import type { Allocation, SplitConfiguration, SplitResult } from './models/index.ts';

/** Sum supplied shares exactly, without recalculating or validating conservation. */
export function sumAllocations(allocations: readonly Allocation[], currency: Currency): Money {
    return allocations.reduce((sum, allocation) => sum.add(allocation.amount), new Money(BigInt(0), currency));
}

/** Canonical, pure cross-language accounting contract (M-04). */
export function calculateSplit(total: Money, participants: readonly string[], configuration: SplitConfiguration): SplitResult {
    if (!isExpenseAmount(total, true)) return { ok: false, issue: 'invalid_total' };
    const ids = [...participants].sort();
    const unique = new Set(ids);
    if (ids.length === 0 || unique.size !== ids.length || !ids.every(isCanonicalUuid)) return { ok: false, issue: 'invalid_participants' };
    switch (configuration.strategy) {
        case 'equal': {
            const n = BigInt(ids.length);
            const q = total.amountMinor / n;
            const r = total.amountMinor % n;
            return { ok: true, allocations: ids.map((participantId, index) => ({ participantId,
                amount: new Money(q + (BigInt(index) < r ? BigInt(1) : BigInt(0))) })) };
        }
        case 'fixed': {
            const shares = new Map<string, Money>();
            for (const { participantId, amount } of configuration.allocations) {
                if (!unique.has(participantId) || shares.has(participantId)) return { ok: false, issue: 'invalid_allocations' };
                if (!isExpenseAmount(amount)) return { ok: false, issue: 'invalid_share' };
                shares.set(participantId, amount);
            }
            if (shares.size !== ids.length) return { ok: false, issue: 'invalid_allocations' };
            const allocations = ids.map(participantId => ({ participantId, amount: shares.get(participantId)! }));
            if (allocations.reduce((sum, a) => sum + a.amount.amountMinor, BigInt(0)) !== total.amountMinor) {
                return { ok: false, issue: 'nonconservation' };
            }
            return { ok: true, allocations };
        }
    }
}
