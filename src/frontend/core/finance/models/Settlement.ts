import type { ExpenseAmount } from '../expense-amount.ts';
import type { VersionedFinancialEntity } from './ChangeMetadata.ts';
import type { Snapshot } from './Snapshot.ts';
import type { ActorRef } from './ActorRef.ts';

export interface Settlement extends VersionedFinancialEntity {
    readonly senderId: string;
    readonly recipientId: string;
    readonly amount: ExpenseAmount;
}
export interface SettlementList extends Snapshot {
    readonly items: readonly Settlement[];
    readonly actors: readonly ActorRef[];
}
export interface SettlementDetail extends Snapshot {
    readonly settlement: Settlement;
    readonly actors: readonly ActorRef[];
}
