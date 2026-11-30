import { assertUniqueBy } from '@/lib/collections';
import { EUR, Money } from '@/core/finance/money';
import { ExpenseAmount, MAX_EXPENSE_MINOR } from '@/core/finance/expense-amount';
import { calculateSplit } from '@/core/finance/splitting';
import type { Allocation, AllocationCandidate, SplitConfiguration, ActorRef, ExpenseInput, ExpenseDetail } from '@/core/finance/models';
import { validateExpenseMetadata } from '@/core/finance/metadata-validation';
import type { ApiError } from '@/lib/api';

export interface ExpenseDraft {
    readonly name: string;
    readonly description: string;
    readonly total: string;
    readonly participantIds: readonly string[];
    readonly strategy: SplitConfiguration['strategy'];
    readonly fixed: Readonly<Record<string, string>>;
}
export function newDraft(actors: readonly ActorRef[]): ExpenseDraft {
    return { name: '', description: '', total: '', participantIds: actors.filter(a => a.status === 'active').map(a => a.userId).sort(), strategy: 'equal', fixed: {} };
}
export function expenseDraft(detail: ExpenseDetail): ExpenseDraft {
    const e = detail.expense;
    assertUniqueBy(e.allocations, a => a.participantId, 'Correction draft allocations');
    return { name: e.name, description: e.description ?? '', total: e.total.toInput(), participantIds: e.allocations.map(a => a.participantId).sort(), strategy: e.splitStrategy, fixed: e.splitStrategy === 'fixed' ? Object.fromEntries(e.allocations.map(a => [a.participantId, a.amount.toInput()])) : {} };
}
export function changeParticipants(draft: ExpenseDraft, ids: readonly string[]): ExpenseDraft {
    assertUniqueBy(ids, id => id, 'Participant selection');
    const participantIds = [...ids].sort();
    return { ...draft, participantIds, fixed: Object.fromEntries(participantIds.flatMap(id => draft.fixed[id] === undefined ? [] : [[id, draft.fixed[id]]])) };
}
export function eligibleParticipants(actors: readonly ActorRef[], preceding?: ExpenseDetail): readonly ActorRef[] {
    const retained = new Set(preceding?.expense.allocations.map(a => a.participantId));
    return actors.filter(a => a.status === 'active' || retained.has(a.userId));
}
export function parseAmount(text: string, positive = false): Money | null {
    try { const money = EUR.parse(text); return (!positive || money.amountMinor > BigInt(0)) && ExpenseAmount.tryFromMoney(money) ? money : null; } catch { return null; }
}
const MAX_EXPENSE_LABEL = new Money(MAX_EXPENSE_MINOR).toString();
export const TOTAL_AMOUNT_ERROR = `Enter a positive amount up to ${MAX_EXPENSE_LABEL} with at most two decimal places.`;
export const SHARE_AMOUNT_ERROR = `Enter a nonnegative amount up to ${MAX_EXPENSE_LABEL} with at most two decimal places.`;

export type DraftErrors = Partial<Record<'name' | 'description' | 'total' | 'participants' | 'strategy' | 'split' | 'form', string>> & { shares?: Readonly<Record<string, string>> };
export function validateDraft(draft: ExpenseDraft, eligible: readonly ActorRef[], through: 0 | 1 | 2): DraftErrors {
    const text = validateExpenseMetadata(draft.name, draft.description || null);
    const errors: DraftErrors = {};
    if (text.name) errors.name = text.name === 'required' ? 'Enter an expense name.' : text.name === 'too_long' ? 'Use at most 128 characters.' : text.name === 'unsupported_character' ? 'Include at least one letter or number.' : 'Remove control characters.';
    if (text.description) errors.description = text.description === 'too_long' ? 'Use at most 1024 characters.' : 'Remove tabs and other control characters.';
    if (!parseAmount(draft.total, true)) errors.total = TOTAL_AMOUNT_ERROR;
    const ids = new Set(eligible.map(a => a.userId));
    if (draft.participantIds.length === 0 || new Set(draft.participantIds).size !== draft.participantIds.length || draft.participantIds.some(id => !ids.has(id))) errors.participants = 'Select at least one eligible participant; remove any unavailable selections.';
    if (through > 0) {
        if (draft.strategy === 'fixed') {
            const shares = Object.fromEntries(draft.participantIds.filter(id => !parseAmount(draft.fixed[id] ?? '')).map(id => [id, SHARE_AMOUNT_ERROR]));
            if (Object.keys(shares).length) errors.shares = shares;
        }
        if (!errors.total && !errors.participants && !errors.shares && !previewDraft(draft)) errors.split = 'Allocated amounts must equal the expense total.';
    }
    return errors;
}
export function previewDraft(draft: ExpenseDraft, preceding?: ExpenseDetail): { input: ExpenseInput; allocations: readonly Allocation[] } | null {
    const total = parseAmount(draft.total, true); if (!total) return null;
    let split: SplitConfiguration = { strategy: 'equal' };
    if (draft.strategy === 'fixed') {
        const allocations: AllocationCandidate[] = [];
        for (const id of draft.participantIds) {
            const amount = parseAmount(draft.fixed[id] ?? ''); if (!amount) return null;
            allocations.push({ participantId: id, amount });
        }
        split = { strategy: 'fixed', allocations };
    }
    const result = calculateSplit(total, draft.participantIds, split);
    if (!result.ok) return null;
    const old = preceding?.expense;
    const unchanged = old && old.total.toMoney().compareTo(total) === 0 && old.splitStrategy === draft.strategy && old.allocations.length === result.allocations.length && result.allocations.every(a => old.allocations.some(b => a.participantId === b.participantId && (draft.strategy === 'equal' || a.amount.amountMinor === b.amount.amountMinor)));
    return { input: { name: draft.name, description: draft.description || null, total, participantIds: draft.participantIds, split }, allocations: unchanged ? old.allocations : result.allocations };
}
export function serverDraftErrors(error: ApiError, draft: ExpenseDraft): DraftErrors {
    const errors: DraftErrors = {};
    const shares: Record<string, string> = {};
    for (const field of error.fieldErrors) {
        if (field.field === 'name' || field.field === 'description') errors[field.field] ??= field.message;
        else if (field.field === 'totalAmountMinor') errors.total ??= field.message;
        else if (/^participantIds(?:\[\d+\])?$/.test(field.field) || /^allocations\[\d+\]\.participantId$/.test(field.field)) errors.participants ??= field.message;
        else if (field.field === 'splitStrategy') errors.strategy ??= field.message;
        else if (field.field === 'allocations') errors.split ??= field.message;
        else {
            const match = /^allocations\[(\d+)\]\.amountMinor$/.exec(field.field);
            const id = match && [...draft.participantIds].sort()[Number(match[1])];
            if (id && draft.strategy === 'fixed') shares[id] ??= field.message;
            else errors.form = 'The request was rejected. Check all expense details.';
        }
    }
    if (Object.keys(shares).length) errors.shares = shares;
    if (!Object.keys(errors).length) errors.form = 'The request was rejected. Check all expense details.';
    return errors;
}
export function errorStep(errors: DraftErrors): 0 | 1 | 2 {
    return errors.name || errors.description || errors.total || errors.participants ? 0 : errors.strategy || errors.split || errors.shares ? 1 : 2;
}
