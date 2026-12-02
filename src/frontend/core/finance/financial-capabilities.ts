import { assertUniqueBy } from '@/lib/collections';
import type { ActorRef, FinancialReadContext, FinancialState } from './models';

export type FinancialWrite = 'expense' | 'settlement' | 'lifecycle';
export type WriteEligibility = 'eligible' | 'historical' | 'not_open' | 'archived' | 'not_replicated' | 'inactive';

/** Presentation hints only: the provider independently admits and authorizes every command. */
export function writeEligibility(context: FinancialReadContext, state: FinancialState, actors: readonly ActorRef[], callerId?: string, kind: FinancialWrite = 'expense'): WriteEligibility {
    assertUniqueBy(actors, actor => actor.userId, 'Financial actor eligibility');
    if (context.maxRevision !== undefined) return 'historical';
    if (kind === 'expense' && state !== 'open') return 'not_open';
    if (state === 'archived') return 'archived';
    const caller = actors.find(actor => actor.userId === callerId);
    return !caller ? 'not_replicated' : caller.status === 'inactive' ? 'inactive' : 'eligible';
}

export function availableTransitions(state: FinancialState): readonly FinancialState[] {
    return state === 'open' ? ['closed', 'archived'] : state === 'closed' ? ['open', 'archived'] : [];
}
