import type { Snapshot } from './Snapshot.ts';
import type { ActorRef } from './ActorRef.ts';
import type { Money } from '../money.ts';

export interface BalanceView extends Snapshot {
    readonly totalExpenses: Money;
    readonly remaining: Money;
    readonly items: readonly (ActorRef & { readonly balance: Money })[];
}
