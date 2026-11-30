import type { Snapshot } from './Snapshot.ts';
import type { ActorRef } from './ActorRef.ts';
import type { ExpenseSummary } from './ExpenseSummary.ts';

export interface ExpenseList extends Snapshot {
    readonly items: readonly ExpenseSummary[];
    readonly actors: readonly ActorRef[];
}
