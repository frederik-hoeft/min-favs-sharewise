import type { Money } from '../money.ts';

export interface AllocationCandidate {
    readonly participantId: string;
    readonly amount: Money;
}
