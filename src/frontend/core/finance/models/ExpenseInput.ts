import type { SplitConfiguration } from './SplitConfiguration.ts';
import type { Money } from '../money.ts';

export type ExpenseInput = {
    readonly name: string;
    readonly description: string | null;
    readonly total: Money;
    readonly participantIds: readonly string[];
    readonly split: SplitConfiguration;
};
