import type { Allocation } from './Allocation.ts';

export type SplitConfiguration = { readonly strategy: 'equal' } |
    { readonly strategy: 'fixed'; readonly allocations: readonly Allocation[] };
