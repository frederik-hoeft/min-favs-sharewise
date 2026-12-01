import { EUR, Money } from '@/core/finance/money';
import { ExpenseAmount, MAX_EXPENSE_MINOR } from '@/core/finance/expense-amount';

export function parseAmount(text: string, positive = false): Money | null {
    try { const money = EUR.parse(text); return (!positive || money.amountMinor > BigInt(0)) && ExpenseAmount.tryFromMoney(money) ? money : null; } catch { return null; }
}
const MAX_EXPENSE_LABEL = new Money(MAX_EXPENSE_MINOR).toString();
export const TOTAL_AMOUNT_ERROR = `Enter a positive amount up to ${MAX_EXPENSE_LABEL} with at most two decimal places.`;
export const SHARE_AMOUNT_ERROR = `Enter a nonnegative amount up to ${MAX_EXPENSE_LABEL} with at most two decimal places.`;
