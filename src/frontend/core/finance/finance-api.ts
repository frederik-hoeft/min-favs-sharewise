import type { ApiClient } from '@/lib/api';
import { FinancialRevision, isCanonicalUuid } from './identifiers.ts';
import { decodeActors, decodeBalances, decodeExpense, decodeExpenses, decodeHistory, decodeLifecycle, decodeMutation, decodeSettlement, decodeSettlements, encodeExpense, encodeSettlement, encodeSettlementAmount } from './finance-codecs.ts';
import type { ActorList, BalanceView, CorrectExpenseInput, ExpenseDetail, ExpenseInput, ExpenseList,
    EntityMutationResult, FinancialReadContext, JournalView, SettlementList, SettlementDetail, LifecycleInput, Snapshot, SettlementInput, CorrectSettlementInput } from './models/index.ts';

function groupPath(groupId: string): string {
    if (!isCanonicalUuid(groupId)) throw new RangeError('Invalid group UUID');
    return `/finance/v1/groups/${groupId}`;
}
function expensePath(groupId: string, key: string): string {
    if (!isCanonicalUuid(key)) throw new RangeError('Invalid expense UUID');
    return `${groupPath(groupId)}/expenses/${key}`;
}
function settlementPath(groupId: string, key: string): string {
    if (!isCanonicalUuid(key)) throw new RangeError('Invalid settlement UUID');
    return `${groupPath(groupId)}/settlements/${key}`;
}
function bounded(path: string, context: FinancialReadContext): string {
    return context.maxRevision === undefined ? path : `${path}?maxRevision=${context.maxRevision.toString()}`;
}
function expected(revision: FinancialRevision): string { return FinancialRevision.parse(revision.toString(), true).toString(); }

/** Finance owns contracts, not credentials, HTTP recovery or request lifetime. */
export class FinanceApi {
    constructor(private readonly client: ApiClient) {}

    async listExpenses(context: FinancialReadContext, signal?: AbortSignal): Promise<ExpenseList> {
        return decodeExpenses(await this.client.get<unknown>(bounded(`${groupPath(context.groupId)}/expenses`, context), { expectedStatus: 200, signal }), context);
    }
    async getExpense(context: FinancialReadContext, key: string, signal?: AbortSignal): Promise<ExpenseDetail> {
        return decodeExpense(await this.client.get<unknown>(bounded(expensePath(context.groupId, key), context), { expectedStatus: 200, signal }), context, key);
    }
    async listActors(groupId: string, signal?: AbortSignal): Promise<ActorList> {
        return decodeActors(await this.client.get<unknown>(`${groupPath(groupId)}/actors`, { expectedStatus: 200, signal }), groupId);
    }
    async createExpense(groupId: string, input: ExpenseInput, signal?: AbortSignal): Promise<EntityMutationResult> {
        return decodeMutation(await this.client.post<unknown>(`${groupPath(groupId)}/expenses`, encodeExpense(input), { expectedStatus: 201, signal }), groupId);
    }
    async correctExpense(groupId: string, key: string, input: CorrectExpenseInput, signal?: AbortSignal): Promise<EntityMutationResult> {
        const body = { ...encodeExpense(input), expectedRevision: expected(input.expectedRevision) };
        return decodeMutation(await this.client.put<unknown>(expensePath(groupId, key), body, { expectedStatus: 200, signal }), groupId, key, input.expectedRevision);
    }
    async removeExpense(groupId: string, key: string, revision: FinancialRevision, signal?: AbortSignal): Promise<EntityMutationResult> {
        return decodeMutation(await this.client.delete<unknown>(`${expensePath(groupId, key)}?expectedRevision=${expected(revision)}`, { expectedStatus: 200, signal }), groupId, key, revision);
    }
    async getBalances(context: FinancialReadContext, signal?: AbortSignal): Promise<BalanceView> {
        return decodeBalances(await this.client.get<unknown>(bounded(`${groupPath(context.groupId)}/balances`, context), { expectedStatus: 200, signal }), context);
    }
    async getHistory(context: FinancialReadContext, signal?: AbortSignal): Promise<JournalView> {
        return decodeHistory(await this.client.get<unknown>(bounded(`${groupPath(context.groupId)}/history`, context), { expectedStatus: 200, signal }), context);
    }
    async transition(groupId: string, input: LifecycleInput, signal?: AbortSignal): Promise<Snapshot> {
        const body = { newState: input.newState, expectedRevision: FinancialRevision.parse(input.expectedRevision.value).value };
        return decodeLifecycle(await this.client.post<unknown>(`${groupPath(groupId)}/transitions`, body, { expectedStatus: 200, signal }), groupId, input);
    }
    async listSettlements(context: FinancialReadContext, signal?: AbortSignal): Promise<SettlementList> {
        return decodeSettlements(await this.client.get<unknown>(bounded(`${groupPath(context.groupId)}/settlements`, context), { expectedStatus: 200, signal }), context);
    }
    async getSettlement(context: FinancialReadContext, key: string, signal?: AbortSignal): Promise<SettlementDetail> {
        return decodeSettlement(await this.client.get<unknown>(bounded(settlementPath(context.groupId, key), context), { expectedStatus: 200, signal }), context, key);
    }
    async createSettlement(groupId: string, input: SettlementInput, signal?: AbortSignal): Promise<EntityMutationResult> {
        return decodeMutation(await this.client.post<unknown>(`${groupPath(groupId)}/settlements`, encodeSettlement(input), { expectedStatus: 201, signal }), groupId);
    }
    async correctSettlement(groupId: string, key: string, input: CorrectSettlementInput, signal?: AbortSignal): Promise<EntityMutationResult> {
        const body = { amountMinor: encodeSettlementAmount(input.amount), expectedRevision: expected(input.expectedRevision) };
        return decodeMutation(await this.client.put<unknown>(settlementPath(groupId, key), body, { expectedStatus: 200, signal }), groupId, key, input.expectedRevision);
    }
    async removeSettlement(groupId: string, key: string, revision: FinancialRevision, signal?: AbortSignal): Promise<EntityMutationResult> {
        return decodeMutation(await this.client.delete<unknown>(`${settlementPath(groupId, key)}?expectedRevision=${expected(revision)}`, { expectedStatus: 200, signal }), groupId, key, revision);
    }
    async getExpenseHistory(context: FinancialReadContext, key: string, signal?: AbortSignal): Promise<JournalView> {
        return decodeHistory(await this.client.get<unknown>(bounded(`${expensePath(context.groupId, key)}/history`, context), { expectedStatus: 200, signal }), context, { subject: 'expense', key });
    }
    async getSettlementHistory(context: FinancialReadContext, key: string, signal?: AbortSignal): Promise<JournalView> {
        return decodeHistory(await this.client.get<unknown>(bounded(`${settlementPath(context.groupId, key)}/history`, context), { expectedStatus: 200, signal }), context, { subject: 'settlement', key });
    }

}
