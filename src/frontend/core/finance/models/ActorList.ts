import type { Snapshot } from './Snapshot.ts';
import type { ActorRef } from './ActorRef.ts';

export interface ActorList extends Snapshot { readonly items: readonly ActorRef[] }
