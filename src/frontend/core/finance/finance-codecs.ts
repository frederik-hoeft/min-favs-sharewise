import { ApiError } from '@/lib/api';
import { FinancialRevision, isCanonicalUuid } from './identifiers.ts';
import { isExpenseAmount, Money, parseInteger } from './money.ts';
import { calculateSplit } from './splitting.ts';
import { validateExpenseMetadata } from './metadata-validation.ts';
import type { Allocation, ActorList, ActorRef, BalanceView, ExpenseDetail, ExpenseInput, ExpenseList, ExpenseMutationResult,
    ExpenseSummary, FinancialReadContext, FinancialState, JournalEntry, JournalView, Snapshot } from './models/index.ts';

// The transport parses JSON, but it does not attest to its shape or domain invariants.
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
function unique<T>(items: readonly T[], key: (item: T) => string): void {
    requireThat(new Set(items.map(key)).size === items.length, 'Duplicate identity');
}
function descending<T>(items: readonly T[], revision: (item: T) => FinancialRevision): void {
    requireThat(items.every((item, index) => index === 0 || revision(items[index - 1]).compareTo(revision(item)) > 0), 'Invalid revision order');
}
function money(value: unknown, kind: 'total' | 'share' | 'aggregate' | 'signed'): Money {
    const result = new Money(parseInteger(value));
    requireThat(kind === 'signed' || (kind === 'aggregate' ? result.amountMinor >= BigInt(0) : isExpenseAmount(result, kind === 'total')), 'Invalid amount');
    return result;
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
    const items = list(value, actor);
    unique(items, item => item.userId);
    return items;
}
function allocation(value: unknown): Allocation {
    const v = record(value);
    return { participantId: uuid(v.participantId), amount: money(v.amountMinor, 'share') };
}
function expense(value: unknown, head: FinancialRevision): ExpenseSummary {
    const v = record(value);
    const revision = FinancialRevision.parse(v.revision, true);
    requireThat(revision.compareTo(head) <= 0, 'Expense version exceeds snapshot');
    requireThat(typeof v.participantCount === 'number' && Number.isSafeInteger(v.participantCount) && v.participantCount > 0, 'Invalid participant count');
    const name = text(v.name);
    const description = v.description === null ? null : text(v.description);
    requireThat(Object.keys(validateExpenseMetadata(name, description)).length === 0, 'Invalid expense metadata');
    return { key: uuid(v.key), revision, payerId: uuid(v.payerId), name, description,
        total: money(v.totalAmountMinor, 'total'), splitStrategy: oneOf(v.splitStrategy, ['equal', 'fixed']), participantCount: v.participantCount };
}
function containsActors(items: readonly ActorRef[], ids: readonly string[]): void {
    const known = new Set(items.map(item => item.userId));
    requireThat(ids.every(id => known.has(id)), 'Missing referenced actor');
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
        const items = list(v.items, item => expense(item, head.revision));
        const refs = actors(v.actors);
        unique(items, item => item.key);
        descending(items, item => item.revision);
        containsActors(refs, items.map(item => item.payerId));
        return { ...head, items, actors: refs };
    });
}
export function decodeExpense(value: unknown, context: FinancialReadContext, key: string): ExpenseDetail {
    return decode(value, v => {
        const head = snapshot(v, context);
        const item = expense(v.expense, head.revision);
        requireThat(item.key === key, 'Unexpected expense key');
        const allocations = list(record(v.expense).allocations, allocation);
        unique(allocations, a => a.participantId);
        requireThat(allocations.length === item.participantCount, 'Allocation count mismatch');
        requireThat(allocations.reduce((sum, a) => sum + a.amount.amountMinor, BigInt(0)) === item.total.amountMinor, 'Nonconserving allocation');
        const refs = actors(v.actors);
        containsActors(refs, [item.payerId, ...allocations.map(a => a.participantId)]);
        return { ...head, expense: { ...item, allocations }, actors: refs };
    });
}
export function decodeBalances(value: unknown, context: FinancialReadContext): BalanceView {
    return decode(value, v => {
        const head = snapshot(v, context);
        const totalExpenses = money(v.totalExpensesMinor, 'aggregate');
        const remaining = money(v.remainingMinor, 'aggregate');
        const items = list(v.items, item => ({ ...actor(item), balance: money(record(item).balanceMinor, 'signed') }));
        unique(items, item => item.userId);
        const { net, positive } = items.reduce((sum, { balance }) => ({ net: sum.net + balance.amountMinor,
            positive: sum.positive + (balance.amountMinor > BigInt(0) ? balance.amountMinor : BigInt(0)) }),
        { net: BigInt(0), positive: BigInt(0) });
        requireThat(net === BigInt(0) && positive === remaining.amountMinor, 'Inconsistent balance totals');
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
function journalEntry(value: unknown, head: FinancialRevision): JournalEntry {
    const v = record(value);
    const revision = FinancialRevision.parse(v.revision, true);
    requireThat(revision.compareTo(head) <= 0, 'Journal version exceeds snapshot');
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
        const items = list(v.items, item => journalEntry(item, head.revision));
        descending(items, item => item.revision);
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
