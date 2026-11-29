import { ApiError } from '@/lib/api';
import { FinancialRevision, isCanonicalUuid } from './identifiers.ts';
import { MAX_INT8, Money, parseInteger } from './money.ts';
import { calculateSplit } from './splitting.ts';
import { validateExpenseMetadata } from './metadata-validation.ts';
import type { Allocation, ActorList, ActorRef, BalanceView, ExpenseDetail, ExpenseInput, ExpenseList, ExpenseMutationResult,
    ExpenseSummary, FinancialReadContext, FinancialState, JournalEntry, JournalView, Snapshot } from './models/index.ts';

// Decode the wire representation and correlate the response; the provider owns business invariants.
function requireThat(condition: unknown, message: string): asserts condition {
    if (!condition) throw new RangeError(message);
}
function record(value: unknown): Record<string, unknown> {
    requireThat(value !== null && typeof value === 'object' && !Array.isArray(value), 'Expected object');
    return value as Record<string, unknown>;
}
function list<T>(value: unknown, decode: (item: unknown) => T): T[] {
    requireThat(Array.isArray(value), 'Expected array');
    return value.map(decode);
}
function text(value: unknown): string {
    requireThat(typeof value === 'string', 'Expected string');
    return value;
}
function uuid(value: unknown): string {
    requireThat(isCanonicalUuid(value), 'Expected canonical UUID');
    return value;
}
function oneOf<T extends string>(value: unknown, allowed: readonly T[]): T {
    const match = allowed.find(candidate => candidate === value);
    requireThat(match !== undefined, 'Unknown enum value');
    return match;
}
function money(value: unknown, int8 = false): Money {
    const amount = parseInteger(value);
    requireThat(!int8 || (amount >= -MAX_INT8 - BigInt(1) && amount <= MAX_INT8), 'Amount exceeds wire range');
    return new Money(amount);
}
function state(value: unknown): FinancialState { return oneOf(value, ['open', 'closed', 'archived']); }
function snapshot(value: Record<string, unknown>, context: FinancialReadContext): Snapshot {
    const groupId = uuid(value.groupId);
    const revision = FinancialRevision.parse(value.revision);
    requireThat(groupId === context.groupId, 'Unexpected group');
    requireThat(context.maxRevision === undefined || revision.compareTo(context.maxRevision) === 0, 'Unexpected snapshot revision');
    return { groupId, revision, state: state(value.state) };
}
function actor(value: unknown): ActorRef {
    const v = record(value);
    return { userId: uuid(v.userId), status: oneOf(v.status, ['active', 'inactive']) };
}
function actors(value: unknown): ActorRef[] {
    return list(value, actor);
}
function allocation(value: unknown): Allocation {
    const v = record(value);
    return { participantId: uuid(v.participantId), amount: money(v.amountMinor, true) };
}
function expense(value: unknown): ExpenseSummary {
    const v = record(value);
    const revision = FinancialRevision.parse(v.revision, true);
    requireThat(typeof v.participantCount === 'number' && Number.isSafeInteger(v.participantCount), 'Invalid participant count');
    const name = text(v.name);
    const description = v.description === null ? null : text(v.description);
    return { key: uuid(v.key), revision, payerId: uuid(v.payerId), name, description,
        total: money(v.totalAmountMinor, true), splitStrategy: oneOf(v.splitStrategy, ['equal', 'fixed']), participantCount: v.participantCount };
}
/** Convert malformed successful responses to the shared transport's unavailable-result class. */
export function decode<T>(value: unknown, decoder: (value: Record<string, unknown>) => T): T {
    try { return decoder(record(value)); }
    catch (cause) {
        throw new ApiError({ status: 0, code: 'invalid_response', title: 'Financial response unavailable',
            detail: 'The financial response did not satisfy its contract.', cause });
    }
}
export function decodeActors(value: unknown, groupId: string): ActorList {
    return decode(value, v => ({ ...snapshot(v, { groupId }), items: actors(v.items) }));
}
export function decodeExpenses(value: unknown, context: FinancialReadContext): ExpenseList {
    return decode(value, v => {
        const head = snapshot(v, context);
        const items = list(v.items, expense);
        const refs = actors(v.actors);
        return { ...head, items, actors: refs };
    });
}
export function decodeExpense(value: unknown, context: FinancialReadContext, key: string): ExpenseDetail {
    return decode(value, v => {
        const head = snapshot(v, context);
        const item = expense(v.expense);
        requireThat(item.key === key, 'Unexpected expense key');
        const allocations = list(record(v.expense).allocations, allocation);
        const refs = actors(v.actors);
        return { ...head, expense: { ...item, allocations }, actors: refs };
    });
}
export function decodeBalances(value: unknown, context: FinancialReadContext): BalanceView {
    return decode(value, v => {
        const head = snapshot(v, context);
        const totalExpenses = money(v.totalExpensesMinor);
        const remaining = money(v.remainingMinor);
        const items = list(v.items, item => ({ ...actor(item), balance: money(record(item).balanceMinor) }));
        return { ...head, totalExpenses, remaining, items };
    });
}
// Date.parse alone accepts normalized impossible dates and offset-free local times.
function isInstant(value: string): boolean {
    const match = /^(\d{4})-(\d{2})-(\d{2})T(?:[01]\d|2[0-3]):[0-5]\d:[0-5]\d(?:\.\d{1,9})?(?:Z|[+-]\d{2}:[0-5]\d)$/.exec(value);
    if (!match || !Number.isFinite(Date.parse(value))) return false;
    const year = Number(match[1]);
    const month = Number(match[2]);
    const day = Number(match[3]);
    const leap = year % 4 === 0 && (year % 100 !== 0 || year % 400 === 0);
    const days = [31, leap ? 29 : 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31];
    return month >= 1 && month <= 12 && day >= 1 && day <= days[month - 1];
}
function journalEntry(value: unknown): JournalEntry {
    const v = record(value);
    const revision = FinancialRevision.parse(v.revision, true);
    const createdAt = text(v.createdAt);
    requireThat(isInstant(createdAt), 'Invalid journal instant');
    const base = { revision, actorId: uuid(v.actorId), createdAt };
    switch (v.subject) {
        case 'expense': return { ...base, subject: 'expense', kind: oneOf(v.kind, ['create', 'update', 'delete']),
            expenseKey: uuid(v.expenseKey), expenseName: text(v.expenseName) };
        case 'group': return { ...base, subject: 'group', kind: oneOf(v.kind, ['update']), newState: state(v.newState) };
        default: throw new RangeError('Unknown journal subject');
    }
}
export function decodeHistory(value: unknown, context: FinancialReadContext): JournalView {
    return decode(value, v => {
        const head = snapshot(v, context);
        const items = list(v.items, journalEntry);
        return { ...head, items };
    });
}
export function decodeMutation(value: unknown, groupId: string, key?: string, expected?: FinancialRevision): ExpenseMutationResult {
    return decode(value, v => {
        const result = { groupId: uuid(v.groupId), key: uuid(v.key), revision: FinancialRevision.parse(v.revision, true) };
        requireThat(result.groupId === groupId && (key === undefined || key === result.key), 'Unexpected mutation identity');
        requireThat(expected === undefined || result.revision.compareTo(expected) > 0, 'Mutation version did not advance');
        return result;
    });
}
export function encodeExpense(input: ExpenseInput) {
    const result = calculateSplit(input.total, input.participantIds, input.split);
    if (!result.ok || Object.keys(validateExpenseMetadata(input.name, input.description)).length > 0) {
        throw new ApiError({ status: 400, code: 'validation_failed', title: 'Invalid expense', detail: 'The expense draft is invalid.' });
    }
    const base = { name: input.name, description: input.description, totalAmountMinor: input.total.amountMinor.toString() };
    return input.split.strategy === 'equal'
        ? { ...base, splitStrategy: 'equal' as const, participantIds: [...input.participantIds] }
        : { ...base, splitStrategy: 'fixed' as const, allocations: result.allocations.map(a => ({ participantId: a.participantId, amountMinor: a.amount.amountMinor.toString() })) };
}
