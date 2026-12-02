import type { Money } from '../money.ts';
import type { FinancialRevision } from '../identifiers.ts';

export interface SettlementInput {
    readonly senderId: string;
    readonly recipientId: string;
    readonly amount: Money;
}
export interface CorrectSettlementInput {
    readonly amount: Money;
    readonly expectedRevision: FinancialRevision;
}
