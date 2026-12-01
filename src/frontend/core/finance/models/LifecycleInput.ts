import type { FinancialRevision } from '../identifiers.ts';
import type { FinancialState } from './FinancialState.ts';

export interface LifecycleInput {
    readonly newState: FinancialState;
    readonly expectedRevision: FinancialRevision;
}
