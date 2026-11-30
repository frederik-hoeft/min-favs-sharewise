import { EUR, Money } from './money.ts';

export const MAX_EXPENSE_MINOR = BigInt(2147483647);
const ZERO = BigInt(0);

/** Accepted nonnegative EUR constituent. Arithmetic explicitly widens to Money. */
export class ExpenseAmount {
    readonly currency = EUR;

    constructor(readonly amountMinor: bigint) {
        if (typeof amountMinor !== 'bigint' || amountMinor < ZERO || amountMinor > MAX_EXPENSE_MINOR) {
            throw new RangeError('Expense amount out of range');
        }
        Object.freeze(this);
    }

    static tryFromMoney(money: Money): ExpenseAmount | null {
        if (money.currency !== EUR) throw new RangeError('Expected EUR');
        return money.amountMinor < ZERO || money.amountMinor > MAX_EXPENSE_MINOR ? null : new ExpenseAmount(money.amountMinor);
    }

    toMoney(): Money { return new Money(this.amountMinor, this.currency); }
    toString(locale?: string): string { return this.toMoney().toString(locale); }
    toInput(): string { return this.toMoney().toInput(); }
}
