import type { ExpenseInput } from './ExpenseInput.ts';
import type { FinancialRevision } from '../identifiers.ts';

export type CorrectExpenseInput = ExpenseInput & { readonly expectedRevision: FinancialRevision };
