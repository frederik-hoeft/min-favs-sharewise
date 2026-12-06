import { ApiError } from '@/lib/api';
import { FinancialRevision, isCanonicalUuid } from './identifiers.ts';
import { Money, parseInteger } from './money.ts';
import { ExpenseAmount } from './expense-amount.ts';
import { calculateSplit } from './splitting.ts';
import { validateExpenseMetadata } from './metadata-validation.ts';
import type { Allocation, ActorList, ActorRef, BalanceView, ExpenseDetail, ExpenseInput, ExpenseList, EntityMutationResult,
    ChangeMetadata, EntityHistorySelection, Settlement, SettlementDetail, SettlementList, ExpenseSummary, FinancialReadContext, FinancialState, JournalEntry, JournalView, Snapshot, LifecycleInput, SettlementInput } from './models/index.ts';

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
function money(value: unknown): Money { return new Money(parseInteger(record(value).amountMinor)); }
function expenseAmount(value: unknown): ExpenseAmount {
    requireThat(typeof value === 'number' && Number.isSafeInteger(value), 'Expected safe integer expense amount');
    return new ExpenseAmount(BigInt(value));
}
function positiveAmount(value: unknown): ExpenseAmount {
    const amount = expenseAmount(value);
    requireThat(amount.amountMinor > BigInt(0), 'Expected positive amount');
    return amount;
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
    return { participantId: uuid(v.participantId), amount: expenseAmount(v.amountMinor) };
}
function expense(value: unknown): ExpenseSummary {
    const v = record(value);
    const change = changeMetadata(v.change);
    requireThat(typeof v.participantCount === 'number' && Number.isSafeInteger(v.participantCount), 'Invalid participant count');
    const name = text(v.name);
    const description = v.description === null ? null : text(v.description);
    return { key: uuid(v.key), change, payerId: uuid(v.payerId), name, description,
        total: positiveAmount(v.totalAmountMinor), splitStrategy: oneOf(v.splitStrategy, ['equal', 'fixed']), participantCount: v.participantCount };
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
        const totalExpenses = money(v.totalExpenses);
        const remaining = money(v.remaining);
        const items = list(v.items, item => ({ ...actor(item), balance: money(record(item).balance) }));
        return { ...head, totalExpenses, remaining, items };
    });
}
// Date.parse alone accepts normalized impossible dates and offset-free local times.
function isInstant(value: string): boolean {
    const match = /^(\d{4})-(\d{2})-(\d{2})T(?:[01]\d|2[0-3]):[0-5]\d:[0-5]\d(?:\.\d{1,9})?Z$/.exec(value);
    if (!match || !Number.isFinite(Date.parse(value))) return false;
    const year = Number(match[1]);
    const month = Number(match[2]);
    const day = Number(match[3]);
    const leap = year % 4 === 0 && (year % 100 !== 0 || year % 400 === 0);
    const days = [31, leap ? 29 : 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31];
    return month >= 1 && month <= 12 && day >= 1 && day <= days[month - 1];
}
function changeMetadata(value: unknown): ChangeMetadata {
    const v = record(value);
    const revision = FinancialRevision.parse(v.revision, true);
    const createdAt = text(v.createdAt);
    requireThat(isInstant(createdAt), 'Invalid change instant');
    return { revision, actorId: uuid(v.actorId), createdAt };
}
function settlementPayload(value: unknown) {
    const v = record(value);
    return { key: uuid(v.key), senderId: uuid(v.senderId), recipientId: uuid(v.recipientId), amount: positiveAmount(v.amountMinor) };
}
function settlement(value: unknown): Settlement {
    const v = record(value);
    return { ...settlementPayload(v), change: changeMetadata(v.change) };
}
export function decodeSettlements(value: unknown, context: FinancialReadContext): SettlementList {
    return decode(value, v => ({ ...snapshot(v, context), items: list(v.items, settlement), actors: actors(v.actors) }));
}
export function decodeSettlement(value: unknown, context: FinancialReadContext, key: string): SettlementDetail {
    return decode(value, v => {
        const head = snapshot(v, context);
        const item = settlement(v.settlement);
        requireThat(item.key === key, 'Unexpected settlement key');
        return { ...head, settlement: item, actors: actors(v.actors) };
    });
}
function journalEntry(value: unknown): JournalEntry {
    const v = record(value);
    const base = changeMetadata(v);
    switch (v.subject) {
        case 'expense': {
            const expense = record(v.expense);
            return { ...base, subject: 'expense', kind: oneOf(v.kind, ['create', 'update', 'delete']),
                expense: { key: uuid(expense.key), name: text(expense.name), payerId: uuid(expense.payerId), total: positiveAmount(expense.totalAmountMinor) } };
        }
        case 'settlement': return { ...base, subject: 'settlement', kind: oneOf(v.kind, ['create', 'update', 'delete']), settlement: settlementPayload(v.settlement) };
        case 'group': return { ...base, subject: 'group', kind: oneOf(v.kind, ['update']), newState: state(v.newState) };
        default: throw new RangeError('Unknown journal subject');
    }
}
export function decodeHistory(value: unknown, context: FinancialReadContext, selection?: EntityHistorySelection): JournalView {
    return decode(value, v => {
        const head = snapshot(v, context);
        const items = list(v.items, journalEntry);
        if (selection) {
            requireThat(items.length > 0 && items.every(entry => entry.revision.compareTo(head.revision) <= 0 && (
                entry.subject === 'expense' && selection.subject === 'expense' && entry.expense.key === selection.key ||
                entry.subject === 'settlement' && selection.subject === 'settlement' && entry.settlement.key === selection.key)), 'Unexpected entity history');
        }
        return { ...head, items };
    });
}
export function decodeMutation(value: unknown, groupId: string, key?: string, expected?: FinancialRevision): EntityMutationResult {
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
    const base = { name: input.name, description: input.description, totalAmountMinor: Number(input.total.amountMinor) };
    return input.split.strategy === 'equal'
        ? { ...base, splitStrategy: 'equal' as const, participantIds: [...input.participantIds] }
        : { ...base, splitStrategy: 'fixed' as const, allocations: result.allocations.map(a => ({ participantId: a.participantId, amountMinor: Number(a.amount.amountMinor) })) };
}

export function decodeLifecycle(value: unknown, groupId: string, input: LifecycleInput): Snapshot {
    return decode(value, v => {
        const result = snapshot(v, { groupId, maxRevision: input.expectedRevision.successor() });
        requireThat(result.state === input.newState, 'Unexpected lifecycle state');
        return result;
    });
}

export function encodeSettlementAmount(amount: Money): number {
    if (amount.amountMinor <= BigInt(0) || !ExpenseAmount.tryFromMoney(amount)) {
        throw new ApiError({ status: 400, code: 'validation_failed', title: 'Invalid settlement amount', detail: 'Expected a positive bounded EUR amount.' });
    }
    return Number(amount.amountMinor);
}
export function encodeSettlement(input: SettlementInput) {
    if (!isCanonicalUuid(input.senderId) || !isCanonicalUuid(input.recipientId) || input.senderId === input.recipientId) {
        throw new ApiError({ status: 400, code: 'validation_failed', title: 'Invalid settlement parties', detail: 'Expected two distinct canonical actor IDs.' });
    }
    return { senderId: input.senderId, recipientId: input.recipientId, amountMinor: encodeSettlementAmount(input.amount) };
}
