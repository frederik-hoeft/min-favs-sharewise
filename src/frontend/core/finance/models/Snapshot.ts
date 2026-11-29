import type { FinancialState } from './FinancialState.ts';
import type { FinancialRevision } from '../identifiers.ts';

export interface Snapshot {
    readonly groupId: string;
    readonly revision: FinancialRevision;
    readonly state: FinancialState;
}
