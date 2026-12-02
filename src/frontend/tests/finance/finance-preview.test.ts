// @vitest-environment node
import { describe, expect, it } from 'vitest';
import { createFinancePreviewFetch, type FinancePreviewControls } from '../../dev/finance-preview';
import { FinanceApi } from '@/core/finance/finance-api';
import { Money } from '@/core/finance/money';
import { createApiClient } from '@/lib/api';
import { ALICE, BOB, GROUP } from './finance-fixture';

const origin = 'http://sharewise.invalid';
const id = (n: number) => `10000000-0000-4000-8000-00000000000${n}`;
async function preview() {
    let controls: FinancePreviewControls | undefined;
    const fetchImpl = createFinancePreviewFetch(origin, value => { controls = value; });
    const api = new FinanceApi(createApiClient([], fetchImpl, origin));
    await api.listActors(GROUP);
    if (!controls) throw new Error('Preview controls not initialized');
    return { api, controls, fetchImpl };
}

describe('Isolated P5 preview provider', () => {
    it('seeds effective and removed settlements, former actors, lifecycle states and distinct admission cases', async () => {
        const { api, fetchImpl } = await preview();
        const list = await api.listSettlements({ groupId: GROUP });
        expect(list.items).toHaveLength(3);
        const corrected = list.items.find(item => item.senderId === BOB && item.recipientId === ALICE)!;
        expect(corrected.amount.amountMinor).toBe(BigInt(7000));
        expect(corrected.change.actorId).toBe(ALICE);
        const history = await api.getSettlementHistory({ groupId: GROUP }, corrected.key);
        expect(history.items.map(item => item.actorId)).toEqual([ALICE, BOB]);
        expect((await api.getHistory({ groupId: GROUP })).items.some(item => item.subject === 'settlement' && item.kind === 'delete')).toBe(true);
        expect(list.actors.some(actor => actor.status === 'inactive')).toBe(true);
        expect(await api.getBalances({ groupId: id(3) })).toMatchObject({ state: 'closed', remaining: { amountMinor: BigInt(3000) } });
        expect(await api.getBalances({ groupId: id(4) })).toMatchObject({ state: 'archived', remaining: { amountMinor: BigInt(0) } });
        expect((await api.listActors(id(6))).items.some(actor => actor.userId === ALICE)).toBe(false);
        const workspace = await fetchImpl(`${origin}/api/groups/v1/groups/${id(5)}/workspace`);
        expect(await workspace.json()).toMatchObject({ group: { callerRole: 'member' } });
        expect((await fetchImpl('https://external.invalid/api/finance/v1/')).status).toBe(403);
    });
    it('commits genuine competing revisions and simulates a lost acknowledgment without undoing the write', async () => {
        const { api, controls } = await preview();
        const list = await api.listSettlements({ groupId: GROUP });
        const current = list.items.find(item => item.senderId === BOB && item.recipientId === ALICE)!;
        await controls.correctSettlement(GROUP, current.key, 7100);
        await expect(api.correctSettlement(GROUP, current.key, { amount: new Money(BigInt(7200)), expectedRevision: current.change.revision })).rejects.toMatchObject({ code: 'finance_settlement_version_conflict' });
        await controls.advanceHead(GROUP);
        await expect(api.transition(GROUP, { newState: 'closed', expectedRevision: list.revision })).rejects.toMatchObject({ code: 'finance_group_revision_conflict' });
        const before = await api.listSettlements({ groupId: GROUP });
        await controls.loseNextMutationResponse();
        await expect(api.createSettlement(GROUP, { senderId: ALICE, recipientId: BOB, amount: new Money(BigInt(100)) })).rejects.toBeDefined();
        expect((await api.listSettlements({ groupId: GROUP })).items).toHaveLength(before.items.length + 1);
        const empty = await api.getBalances({ groupId: id(2) });
        await controls.setAuthorityUnavailable(true);
        await expect(api.transition(id(2), { newState: 'archived', expectedRevision: empty.revision })).rejects.toMatchObject({ code: 'finance_authority_unavailable' });
        await controls.setAuthorityUnavailable(false);
        expect(await api.transition(id(2), { newState: 'archived', expectedRevision: empty.revision })).toMatchObject({ state: 'archived' });
    });
});
