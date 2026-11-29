import type { Snapshot } from './Snapshot.ts';
import type { JournalEntry } from './JournalEntry.ts';

export interface JournalView extends Snapshot { readonly items: readonly JournalEntry[] }
