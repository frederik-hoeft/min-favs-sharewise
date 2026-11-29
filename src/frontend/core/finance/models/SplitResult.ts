import type { Allocation } from './Allocation.ts';
import type { SplitIssue } from './SplitIssue.ts';

export type SplitResult = { readonly ok: true; readonly allocations: readonly Allocation[] } |
    { readonly ok: false; readonly issue: SplitIssue };
