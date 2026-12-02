import type { FinancialRevision } from '../identifiers.ts';

export interface EntityMutationResult {
    readonly groupId: string;
    readonly key: string;
    readonly revision: FinancialRevision;
}
