import type { AllocationCandidate } from './AllocationCandidate.ts';

export type SplitConfiguration = { readonly strategy: 'equal' } |
    { readonly strategy: 'fixed'; readonly allocations: readonly AllocationCandidate[] };
