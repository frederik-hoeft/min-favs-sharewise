import { isCanonicalUuid } from './identifiers.ts';
import { Money, type Currency } from './money.ts';
import { ExpenseAmount } from './expense-amount.ts';

import type { Allocation, SplitConfiguration, SplitResult } from './models/index.ts';

/** Sum supplied shares exactly, without recalculating or validating conservation. */
export function sumAllocations(allocations: readonly Allocation[], currency: Currency): Money {
    return allocations.reduce((sum, allocation) => sum.add(allocation.amount.toMoney()), new Money(BigInt(0), currency));
}

/** Canonical, pure cross-language accounting contract (M-04). */
export function calculateSplit(total: Money, participants: readonly string[], configuration: SplitConfiguration): SplitResult {
    if (total.amountMinor <= BigInt(0) || !ExpenseAmount.tryFromMoney(total)) return { ok: false, issue: 'invalid_total' };
    const ids = [...participants].sort();
    const unique = new Set(ids);
    if (ids.length === 0 || unique.size !== ids.length || !ids.every(isCanonicalUuid)) return { ok: false, issue: 'invalid_participants' };
    switch (configuration.strategy) {
        case 'equal': {
            const n = BigInt(ids.length);
            const q = total.amountMinor / n;
            const r = total.amountMinor % n;
            return { ok: true, allocations: Object.freeze(ids.map((participantId, index) => Object.freeze({ participantId,
                amount: new ExpenseAmount(q + (BigInt(index) < r ? BigInt(1) : BigInt(0))) }))) };
        }
        case 'fixed': {
            const shares = new Map<string, ExpenseAmount>();
            for (const { participantId, amount } of configuration.allocations) {
                if (!unique.has(participantId) || shares.has(participantId)) return { ok: false, issue: 'invalid_allocations' };
                const share = ExpenseAmount.tryFromMoney(amount);
                if (!share) return { ok: false, issue: 'invalid_share' };
                shares.set(participantId, share);
            }
            if (shares.size !== ids.length) return { ok: false, issue: 'invalid_allocations' };
            const allocations = Object.freeze(ids.map(participantId => Object.freeze({ participantId, amount: shares.get(participantId)! })));
            if (sumAllocations(allocations, total.currency).compareTo(total) !== 0) {
                return { ok: false, issue: 'nonconservation' };
            }
            return { ok: true, allocations };
        }
    }
}
