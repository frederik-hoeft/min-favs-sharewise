import type { FinancialRevision } from '../identifiers.ts';

export interface ExpenseMutationResult {
    readonly groupId: string;
    readonly key: string;
    readonly revision: FinancialRevision;
}
