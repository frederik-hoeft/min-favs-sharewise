import type { FinancialRevision } from '../identifiers.ts';

export interface FinancialReadContext {
    readonly groupId: string;
    readonly maxRevision?: FinancialRevision;
}
