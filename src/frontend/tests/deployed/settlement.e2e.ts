import { setTimeout as delay } from 'node:timers/promises';
import { afterEach, describe, expect, it } from 'vitest';
import { FinanceApi } from '@/core/finance/finance-api.ts';
import { FinancialRevision } from '@/core/finance/identifiers.ts';
import { Money } from '@/core/finance/money.ts';
import type { BalanceView, ExpenseInput, FinancialReadContext } from '@/core/finance/models/index.ts';
import { ApiError } from '@/lib/api';
import { DeployedAccount } from './account-fixture.ts';

const GROUPS = '/groups/v1';
const ISSUANCE = '/api/groups/v1/domain-principal/attestations';
const accounts: DeployedAccount[] = [];

async function register() {
    const account = new DeployedAccount();
    accounts.push(account);
    await account.register();
    const sessionId = account.runtime.session.getSessionId();
    if (!sessionId) throw new Error('Expected authenticated session');
    const scoped = account.runtime.forSession(sessionId);
    return { account, api: scoped.api, finance: new FinanceApi(scoped.api), userId: (await scoped.account.getAccount()).userId };
}

/** The exact balance view through the production client, including revision and both actors. */
async function assertBalances(finance: FinanceApi, context: FinancialReadContext, revision: FinancialRevision,
    senderId: string, recipientId: string, total: number, senderBalance: number): Promise<void> {
    const view: BalanceView = await finance.getBalances(context);
    expect(view).toMatchObject({ groupId: context.groupId, revision, state: 'open',
        totalExpenses: { amountMinor: BigInt(total) }, remaining: { amountMinor: BigInt(Math.abs(senderBalance)) } });
    expect(view.items).toHaveLength(2);
    expect(view.items).toEqual(expect.arrayContaining([
        expect.objectContaining({ userId: senderId, status: 'active', balance: expect.objectContaining({ amountMinor: BigInt(senderBalance) }) }),
        expect.objectContaining({ userId: recipientId, status: 'active', balance: expect.objectContaining({ amountMinor: BigInt(-senderBalance) }) }),
    ]));
}

afterEach(async () => {
    for (const account of accounts.splice(0)) await account.dispose();
});

describe('deployed Settlement provider (real Finance client, HTTPS edge and PostgreSQL)', () => {
    it('reports, corrects, removes and settles payments with revision-aware balances and journal', async () => {
        const sender = await register();
        const recipient = await register();
        const groupId = (await sender.api.post<{ id: string }>(`${GROUPS}/groups`, { name: 'Settlement smoke' }, { expectedStatus: 201 })).id;
        const invitation = await sender.api.post<{ token: string }>(`${GROUPS}/groups/${groupId}/invitations`, { maxUses: 1 }, { expectedStatus: 201 });
        await recipient.api.post(`${GROUPS}/invitations/redeem`, { token: invitation.token });
        const context: FinancialReadContext = { groupId };

        // The root and actor events are asynchronous. Retry only reads, and fail
        // immediately on any error other than the documented not-ready outcome.
        const start = sender.account.traces.length;
        const deadline = Date.now() + 15_000;
        for (;;) {
            try {
                const actors = await sender.finance.listActors(groupId);
                expect(actors.state).toBe('open');
                if ([sender.userId, recipient.userId].every(userId => actors.items.some(actor => actor.userId === userId && actor.status === 'active'))) break;
            } catch (error) {
                if (!(error instanceof ApiError) || error.code !== 'finance_group_not_ready') throw error;
            }
            if (Date.now() >= deadline) throw new Error('Finance actor projection did not become ready');
            await delay(200);
        }
        const cold = sender.account.traces.slice(start, start + 3);
        expect(cold.map(item => item.target)).toEqual([
            `/api/finance/v1/groups/${groupId}/actors`, ISSUANCE, `/api/finance/v1/groups/${groupId}/actors`,
        ]);
        expect(cold[0]).toMatchObject({ status: 401, code: 'attestation_required', credentials: [] });
        expect(cold[1]).toMatchObject({ status: 200, acquisition: { authority: 'groups', kind: 'membership', scope: groupId } });
        expect(cold[2].credentials).toHaveLength(1);
        expect([200, 409]).toContain(cold[2].status);

        const zero: FinancialRevision = FinancialRevision.parse('0000000000000000');
        await assertBalances(sender.finance, context, zero, sender.userId, recipient.userId, 0, 0);
        const expense: ExpenseInput = { name: 'Dinner', description: null, total: new Money(BigInt(1000)),
            participantIds: [sender.userId, recipient.userId], split: { strategy: 'equal' } };
        const paid = await sender.finance.createExpense(groupId, expense);
        expect(await sender.finance.getExpense(context, paid.key)).toMatchObject({ revision: paid.revision, expense: { name: expense.name } });
        await assertBalances(sender.finance, context, paid.revision, sender.userId, recipient.userId, 1000, 500);
        const created = await sender.finance.createSettlement(groupId, {
            senderId: sender.userId, recipientId: recipient.userId, amount: new Money(BigInt(500)),
        });
        expect(created.revision).toEqual(paid.revision.successor());
        const first = await sender.finance.getSettlement(context, created.key);
        expect(first.revision).toEqual(created.revision);
        expect(first.settlement).toMatchObject({ key: created.key, senderId: sender.userId, recipientId: recipient.userId,
            change: { actorId: sender.userId, revision: created.revision }, amount: { amountMinor: BigInt(500) } });
        await assertBalances(sender.finance, context, created.revision, sender.userId, recipient.userId, 1000, 1000);
        const adjustedExpense = await sender.finance.correctExpense(groupId, paid.key, {
            ...expense, name: 'Lunch', expectedRevision: paid.revision,
        });
        expect(adjustedExpense.revision).toEqual(created.revision.successor());
        expect(await sender.finance.getExpense(context, paid.key)).toMatchObject({ revision: adjustedExpense.revision, expense: { name: 'Lunch' } });

        await assertBalances(sender.finance, context, adjustedExpense.revision, sender.userId, recipient.userId, 1000, 1000);

        // The recipient is a distinct authenticated runtime with a cold Finance
        // credential cache. A mutation challenges once, acquires and replays.
        const recipientStart = recipient.account.traces.length;
        const corrected = await recipient.finance.correctSettlement(groupId, created.key, {
            amount: new Money(BigInt(750)), expectedRevision: created.revision,
        });
        const correctionTrace = recipient.account.traces.slice(recipientStart);
        expect(correctionTrace.map(item => [item.method, item.status])).toEqual([['PUT', 401], ['POST', 200], ['PUT', 200]]);
        expect(correctionTrace[1].acquisition).toEqual({ authority: 'groups', kind: 'membership', scope: groupId });
        expect(corrected.revision).toEqual(adjustedExpense.revision.successor());
        expect((await sender.finance.listSettlements(context)).items).toEqual([
            expect.objectContaining({ key: created.key, amount: expect.objectContaining({ amountMinor: BigInt(750) }),
                change: expect.objectContaining({ actorId: recipient.userId, revision: corrected.revision }) }),
        ]);
        await assertBalances(sender.finance, context, corrected.revision, sender.userId, recipient.userId, 1000, 1250);
        await expect(sender.finance.correctSettlement(groupId, created.key, {
            amount: new Money(BigInt(999)), expectedRevision: created.revision,
        })).rejects.toMatchObject({ status: 409, code: 'finance_settlement_version_conflict' });
        expect((await sender.finance.getSettlement(context, created.key)).settlement.amount.amountMinor).toBe(BigInt(750));
        expect((await sender.finance.getSettlement({ groupId, maxRevision: created.revision }, created.key)).settlement).toEqual(first.settlement);
        await expect(sender.finance.getSettlement({ groupId, maxRevision: FinancialRevision.parse('0000000000000000') }, created.key))
            .rejects.toMatchObject({ status: 404, code: 'finance_settlement_not_found' });

        // Lose the real successful response after the committed deletion. The
        // client must not replay it; reconcile through the current journal.
        await expect(recipient.finance.removeSettlement(groupId, created.key, created.revision))
            .rejects.toMatchObject({ status: 409, code: 'finance_settlement_version_conflict' });
        const transport = recipient.account.transport;
        const deletionStart = transport.traces.length;
        const target = `/api/finance/v1/groups/${groupId}/settlements/${created.key}?expectedRevision=${corrected.revision.toString()}`;
        // A rejected request need not teach the cache its route affinity. Arm
        // only on the committed mutation response, never on an issuance response.
        transport.afterResponse = async trace => {
            if (trace.method === 'DELETE' && trace.target === target && trace.status === 200) transport.loseNextSuccess = true;
        };
        try {
            await expect(recipient.finance.removeSettlement(groupId, created.key, corrected.revision))
                .rejects.toMatchObject({ code: 'network_error' });
        } finally {
            transport.afterResponse = undefined;
            transport.loseNextSuccess = false;
        }
        const deletionTrace = transport.traces.slice(deletionStart);
        expect(deletionTrace.at(-1)).toMatchObject({ method: 'DELETE', target, status: 200 });
        const deletionStatuses = deletionTrace.filter(trace => trace.method === 'DELETE').map(trace => trace.status);
        expect([[200], [401, 200]]).toContainEqual(deletionStatuses);
        const removed = corrected.revision.successor();
        const current = await sender.finance.listSettlements(context);
        expect(current.revision).toEqual(removed);
        expect(current.items).toEqual([]);
        await expect(sender.finance.getSettlement(context, created.key)).rejects.toMatchObject({ status: 404, code: 'finance_settlement_not_found' });
        await assertBalances(sender.finance, context, removed, sender.userId, recipient.userId, 1000, 500);
        const history = await sender.finance.getSettlementHistory(context, created.key);
        expect(history.revision).toEqual(removed);
        expect(history.items.map(entry => [entry.kind, entry.revision, entry.actorId])).toEqual([
            ['delete', removed, recipient.userId], ['update', corrected.revision, recipient.userId], ['create', created.revision, sender.userId],
        ]);
        expect(history.items.map(entry => entry.subject === 'settlement' ? entry.settlement.amount.amountMinor : null)).toEqual([BigInt(750), BigInt(750), BigInt(500)]);
        const mixed = await sender.finance.getHistory(context);
        expect(mixed.items.map(entry => [entry.subject, entry.revision])).toEqual([
            ['settlement', removed], ['settlement', corrected.revision], ['expense', adjustedExpense.revision],
            ['settlement', created.revision], ['expense', paid.revision],
        ]);
        expect((await sender.finance.getExpenseHistory(context, paid.key)).items.map(entry => entry.revision))
            .toEqual([adjustedExpense.revision, paid.revision]);
        expect((await sender.finance.getSettlementHistory({ groupId, maxRevision: created.revision }, created.key)).items)
            .toEqual([history.items[2]]);

        // The debtor now pays the creditor, so both exact net positions are zero.
        const repayment = await recipient.finance.createSettlement(groupId, {
            senderId: recipient.userId, recipientId: sender.userId, amount: new Money(BigInt(500)),
        });
        expect(repayment.revision).toEqual(removed.successor());
        await assertBalances(sender.finance, context, repayment.revision, sender.userId, recipient.userId, 1000, 0);
        await assertBalances(recipient.finance, context, repayment.revision, sender.userId, recipient.userId, 1000, 0);

        const historical: readonly [FinancialRevision, number, number][] = [
            [zero, 0, 0], [paid.revision, 1000, 500], [created.revision, 1000, 1000],
            [adjustedExpense.revision, 1000, 1000], [corrected.revision, 1000, 1250], [removed, 1000, 500],
        ];
        for (const [revision, total, position] of historical) {
            await assertBalances(sender.finance, { groupId, maxRevision: revision }, revision,
                sender.userId, recipient.userId, total, position);
        }
    });
});
