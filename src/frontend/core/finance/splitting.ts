import { isCanonicalUuid } from './identifiers.ts';
import { isExpenseAmount, Money } from './money.ts';

export interface Allocation {
    readonly participantId: string;
    readonly amount: Money;
}

export type SplitConfiguration = { readonly strategy: 'equal' } |
    { readonly strategy: 'fixed'; readonly allocations: readonly Allocation[] };
export type SplitIssue = 'invalid_total' | 'invalid_participants' | 'invalid_allocations' | 'invalid_share' | 'nonconservation';
export type SplitResult = { readonly ok: true; readonly allocations: readonly Allocation[] } |
    { readonly ok: false; readonly issue: SplitIssue };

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
