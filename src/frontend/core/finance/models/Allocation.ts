import type { Money } from '../money.ts';

export interface Allocation {
    readonly participantId: string;
    readonly amount: Money;
}
