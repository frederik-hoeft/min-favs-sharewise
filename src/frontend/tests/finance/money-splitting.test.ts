// @vitest-environment node
import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { Currency, EUR, Money, parseInteger } from '@/core/finance/money';
import { parseAmount } from '@/app/(app)/app/groups/view/_components/amount-input';
import { ExpenseAmount, MAX_EXPENSE_MINOR } from '@/core/finance/expense-amount';
import { FinancialRevision, isCanonicalUuid } from '@/core/finance/identifiers';
import { calculateSplit } from '@/core/finance/splitting';
import type { AllocationCandidate, SplitIssue, SplitResult } from '@/core/finance/models';
import { ALICE, BOB, CHARLIE } from './finance-fixture';

interface WireAllocation { participantId: string; amountMinor: string }
interface Vector {
    name: string; totalAmountMinor: string; participantIds: string[]; strategy: 'equal' | 'fixed';
    allocations?: WireAllocation[]; expected?: WireAllocation[]; error?: SplitIssue;
}
const MAX_INT8 = BigInt('9223372036854775807');
const vectors: { version: number; cases: Vector[] } = JSON.parse(readFileSync(new URL('../../../tests/resources/finance/split-vectors.json', import.meta.url), 'utf8'));
function execute(v: Vector): SplitResult {
    let total: Money;
    try { total = new Money(parseInteger(v.totalAmountMinor)); } catch { return { ok: false, issue: 'invalid_total' }; }
    if (!v.participantIds.every(isCanonicalUuid)) return { ok: false, issue: 'invalid_participants' };
    if (v.strategy === 'equal') return calculateSplit(total, v.participantIds, { strategy: 'equal' });
    if (v.strategy !== 'fixed' || !v.allocations) throw new Error('Invalid vector configuration');
    const allocations: AllocationCandidate[] = [];
    for (const share of v.allocations) {
        if (!isCanonicalUuid(share.participantId)) return { ok: false, issue: 'invalid_allocations' };
        let amount: Money;
        try { amount = new Money(parseInteger(share.amountMinor)); } catch { return { ok: false, issue: 'invalid_share' }; }
        allocations.push({ participantId: share.participantId, amount });
    }
    return calculateSplit(total, v.participantIds, { strategy: 'fixed', allocations });
}
describe('exact money', () => {
    it('accepts properly grouped financial inputs without relaxing the wire or amount bounds', () => {
        expect(parseAmount('21,474,836.47', true)?.amountMinor).toBe(MAX_EXPENSE_MINOR);
        expect(parseAmount('1,234.5')?.amountMinor).toBe(BigInt(123450));
        expect(parseAmount('0')?.amountMinor).toBe(BigInt(0));
        for (const invalid of ['21,474,836.48', '1,00', '1,,000', '1.234,56', '1,234.567', '1,234\n', '-1,234', '1e3']) expect(parseAmount(invalid)).toBeNull();
    });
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
        const max = new Money(MAX_EXPENSE_MINOR);
        expect(ExpenseAmount.tryFromMoney(max)?.toMoney()).toEqual(max);
        expect(ExpenseAmount.tryFromMoney(max.add(max))).toBeNull();
        expect(max.add(max).subtract(max).compareTo(max)).toBe(0);
        expect(ExpenseAmount.tryFromMoney(new Money(BigInt(0)))?.amountMinor).toBe(BigInt(0));
        expect(ExpenseAmount.tryFromMoney(new Money(BigInt(-1)))).toBeNull();
        expect(ExpenseAmount.tryFromMoney(new Money(MAX_EXPENSE_MINOR + BigInt(1)))).toBeNull();
        expect(ExpenseAmount.tryFromMoney(new Money(MAX_INT8 * BigInt(10)))).toBeNull();
        expect(() => new ExpenseAmount(MAX_EXPENSE_MINOR + BigInt(1))).toThrow();
        expect(() => new ExpenseAmount(BigInt(-1))).toThrow();
        expect(Object.isFrozen(new ExpenseAmount(MAX_EXPENSE_MINOR))).toBe(true);
        expect(max.add(max).negate().amountMinor).toBe(BigInt(-4294967294));
        expect(() => max.add(new Money(BigInt(1), new Currency('USD', '$', 2)))).toThrow();
        expect(Object.isFrozen(max)).toBe(true);
        expect(Object.isFrozen(EUR)).toBe(true);
    });
    it('validates and orders canonical revision tokens independently of money', () => {
        const tokens = ['0000000000000000', '0000000000000001', '00000000000000ff', '0000000000000100', '0000000100000000', '7fffffffffffffff'];
        const decimal = ['0', '1', '255', '256', '4294967296', '9223372036854775807'];
        for (const [index, token] of tokens.entries()) {
            const parsed = FinancialRevision.parse(token);
            expect(parsed.toString()).toBe(token);
            expect(parsed.toDecimalString()).toBe(decimal[index]);
            if (index > 0) expect(parsed.compareTo(FinancialRevision.parse(tokens[index - 1]))).toBe(1);
        }
        expect(() => FinancialRevision.parse(tokens[0], true)).toThrow();
    });
    it.each(['0', '1', '00000000000000001', '00000000000000FF', '8000000000000000', '-000000000000001', '0x00000000000001', '0000000000000001\n', '000000000000000g', 1, null])('rejects invalid revision token %s', token => {
        expect(() => FinancialRevision.parse(token)).toThrow();
    });
});
describe('P3.3 shared vectors', () => {
    it('uses the shared version-2 corpus', () => { expect(vectors.version).toBe(2); expect(vectors.cases.length).toBeGreaterThanOrEqual(34); });
    it.each(vectors.cases)('$name', vector => {
        const result = execute(vector);
        if (vector.error) expect(result).toEqual({ ok: false, issue: vector.error });
        else {
            expect(result.ok).toBe(true);
            if (result.ok) {
                expect(result.allocations.map(a => ({ participantId: a.participantId, amountMinor: a.amount.amountMinor.toString() }))).toEqual(vector.expected);
                expect(Object.isFrozen(result.allocations)).toBe(true);
                expect(result.allocations.every(Object.isFrozen)).toBe(true);
            }
        }
    });
    it('preserves conservation and canonical ordering for permutations and boundary totals', () => {
        const permutations = [[ALICE, BOB, CHARLIE], [BOB, CHARLIE, ALICE], [CHARLIE, ALICE, BOB], [CHARLIE, BOB, ALICE], [ALICE, CHARLIE, BOB], [BOB, ALICE, CHARLIE]];
        for (const total of [...Array.from({ length: 20 }, (_, i) => BigInt(i + 1)), MAX_EXPENSE_MINOR]) {
            const baseline = calculateSplit(new Money(total), permutations[0], { strategy: 'equal' });
            for (const ids of permutations) {
                const result = calculateSplit(new Money(total), ids, { strategy: 'equal' });
                expect(result).toEqual(baseline);
                if (!result.ok) throw new Error('Expected valid split');
                expect(result.allocations.reduce((sum, a) => sum + a.amount.amountMinor, BigInt(0))).toBe(total);
                expect(result.allocations.every(a => a.amount instanceof ExpenseAmount)).toBe(true);
                expect(Object.isFrozen(result.allocations)).toBe(true);
                expect(result.allocations.every(Object.isFrozen)).toBe(true);
            }
        }
    });
});
