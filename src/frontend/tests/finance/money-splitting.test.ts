// @vitest-environment node
import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { Currency, EUR, MAX_INT8, Money, isExpenseAmount, parseInteger } from '@/core/finance/money';
import { FinancialRevision } from '@/core/finance/identifiers';
import { calculateSplit } from '@/core/finance/splitting';
import type { SplitIssue, SplitResult } from '@/core/finance/models';
import { ALICE, BOB, CHARLIE } from './finance-fixture';

interface WireAllocation { participantId: string; amountMinor: string }
interface Vector {
    name: string; totalAmountMinor: string; participantIds: string[]; strategy: 'equal' | 'fixed';
    allocations?: WireAllocation[]; expected?: WireAllocation[]; error?: SplitIssue;
}
const vectors: { version: number; cases: Vector[] } = JSON.parse(readFileSync(new URL('../../../../docs/internal/tasks/p4.4-finance-workspace/split-vectors.json', import.meta.url), 'utf8'));
function execute(v: Vector): SplitResult {
    let total: Money;
    try { total = new Money(parseInteger(v.totalAmountMinor)); } catch { return { ok: false, issue: 'invalid_total' }; }
    if (v.strategy === 'equal') return calculateSplit(total, v.participantIds, { strategy: 'equal' });
    try {
        return calculateSplit(total, v.participantIds, { strategy: 'fixed', allocations: (v.allocations ?? []).map(a => ({ participantId: a.participantId, amount: new Money(parseInteger(a.amountMinor)) })) });
    } catch { return { ok: false, issue: 'invalid_share' }; }
}
describe('exact money', () => {
    it('formats all minor digits and sign without floating-point rounding', () => {
        expect(new Money(BigInt(-1)).toString()).toBe('-€0.01');
        expect(new Money(BigInt(0)).toString()).toBe('€0.00');
        expect(new Money(MAX_INT8 * BigInt(10)).toString()).toBe('€922,337,203,685,477,580.70');
        expect(new Money(BigInt('123456')).toString('de-DE')).toBe('1.234,56 €');
        expect(EUR.parse('92233720368547758.07').amountMinor).toBe(MAX_INT8);
        expect(EUR.parse('001.2').toInput()).toBe('1.20');
        expect(new Money(BigInt(-1)).toInput()).toBe('-0.01');
    });
    it.each(['', '-1', '1e3', '1.001', '1,00', ' 1', '1.'])('rejects invalid input %s', input => expect(() => EUR.parse(input)).toThrow());
    it.each(['-0', '01', '+1', '1.0', ' 1', '1e3', 1, null])('rejects noncanonical wire integer %s', input => expect(() => parseInteger(input)).toThrow());
    it('separates operation bounds from exact aggregate arithmetic', () => {
        const max = new Money(MAX_INT8);
        expect(isExpenseAmount(max, true)).toBe(true);
        expect(isExpenseAmount(max.add(max))).toBe(false);
        expect(max.add(max).subtract(max).compareTo(max)).toBe(0);
        expect(isExpenseAmount(new Money(BigInt(0)), true)).toBe(false);
        expect(() => max.add(new Money(BigInt(1), new Currency('USD', '$', 2)))).toThrow();
        expect(Object.isFrozen(max)).toBe(true);
        expect(Object.isFrozen(EUR)).toBe(true);
    });
    it('validates revisions independently of money', () => {
        expect(FinancialRevision.parse('10').compareTo(FinancialRevision.parse('9'))).toBe(1);
        expect(() => FinancialRevision.parse('0', true)).toThrow();
        expect(() => FinancialRevision.parse('9223372036854775808')).toThrow();
    });
});
describe('P3.3 shared vectors', () => {
    it.each(vectors.cases)('$name', vector => {
        const result = execute(vector);
        if (vector.error) expect(result).toEqual({ ok: false, issue: vector.error });
        else {
            expect(result.ok).toBe(true);
            if (result.ok) expect(result.allocations.map(a => ({ participantId: a.participantId, amountMinor: a.amount.amountMinor.toString() }))).toEqual(vector.expected);
        }
    });
    it('preserves conservation and canonical ordering for permutations and boundary totals', () => {
        const permutations = [[ALICE, BOB, CHARLIE], [BOB, CHARLIE, ALICE], [CHARLIE, ALICE, BOB], [CHARLIE, BOB, ALICE], [ALICE, CHARLIE, BOB], [BOB, ALICE, CHARLIE]];
        for (const total of [...Array.from({ length: 20 }, (_, i) => BigInt(i + 1)), MAX_INT8]) {
            const baseline = calculateSplit(new Money(total), permutations[0], { strategy: 'equal' });
            for (const ids of permutations) {
                const result = calculateSplit(new Money(total), ids, { strategy: 'equal' });
                expect(result).toEqual(baseline);
                if (!result.ok) throw new Error('Expected valid split');
                expect(result.allocations.reduce((sum, a) => sum + a.amount.amountMinor, BigInt(0))).toBe(total);
                expect(result.allocations.every(a => isExpenseAmount(a.amount))).toBe(true);
            }
        }
    });
});
