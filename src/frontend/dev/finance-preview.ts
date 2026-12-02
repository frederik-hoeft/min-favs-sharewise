/** Temporary, offline browser acceptance provider. Apply only to a disposable development worktree. */
import { createIdentityRuntime } from '../core/identity';
import { FinanceApi } from '../core/finance/finance-api';
import { Money } from '../core/finance/money';
import type { GroupWorkspace } from '../core/groups';
import { createApiClient } from '../lib/api';
import { ALICE, BOB, CHARLIE, GROUP, FinanceFixture } from '../tests/finance/finance-fixture';

const EMPTY = '10000000-0000-4000-8000-000000000002';
const CLOSED = '10000000-0000-4000-8000-000000000003';
const ARCHIVED = '10000000-0000-4000-8000-000000000004';
const MEMBER = '10000000-0000-4000-8000-000000000005';
const ACTOR_LAG = '10000000-0000-4000-8000-000000000006';
const OTHER_ALICE = '21000000-0000-4000-8000-000000000001';
const FORMER = '20000000-0000-4000-8000-000000000005';
const SESSION = 'a7bce821-a603-40aa-9c38-f138e6d1c909';
const CREATED = '2026-11-20T10:15:00Z';
const active = [ALICE, BOB, CHARLIE, OTHER_ALICE];
const profiles = new Map([[ALICE, 'Alice'], [BOB, 'Bob'], [CHARLIE, 'Charlie Alexander Montgomery with a long display name'], [OTHER_ALICE, 'Alice'], [FORMER, 'David (former member)']]);

function workspace(id: string, name: string, description: string, actors: readonly string[], callerRole: 'admin' | 'member' = 'admin'): GroupWorkspace {
    const members = actors.map((userId, index) => ({
        id: `40000000-0000-4000-8000-${id.slice(-10)}${String(index + 1).padStart(2, '0')}`,
        userId, role: (callerRole === 'admin' ? index === 0 : index === 1) ? 'admin' as const : 'member' as const, joinedAt: CREATED,
    }));
    return { group: { id, name, description, memberCount: members.length, callerRole, createdAt: CREATED, version: 0 },
        members, callerMembershipId: members[0].id };
}

function json(value: unknown, status = 200): Response {
    return new Response(JSON.stringify(value), { status, headers: { 'content-type': 'application/json' } });
}
function problem(status: number, code: string): Response {
    return json({ status, code, title: code, detail: 'Temporary Finance preview: operation unavailable.' }, status);
}

async function seed(fixture: FinanceFixture) {
    fixture.addGroup(EMPTY);
    fixture.addGroup(CLOSED);
    fixture.addGroup(ARCHIVED);
    fixture.addGroup(MEMBER);
    fixture.addGroup(ACTOR_LAG);
    fixture.setActor(ALICE, null, ACTOR_LAG);
    fixture.setActor(OTHER_ALICE, 'active');
    fixture.setActor(FORMER, 'active');
    const api = new FinanceApi(createApiClient([], fixture.fetch, 'http://preview.invalid'));
    async function add(groupId: string, payer: string, name: string, amount: bigint, ids: readonly string[], description: string | null = null) {
        fixture.callerId = payer;
        return api.createExpense(groupId, { name, description, total: new Money(amount), participantIds: ids, split: { strategy: 'equal' } });
    }
    await add(GROUP, ALICE, 'Apartment', BigInt(48000), [...active, FORMER], 'Accommodation for the weekend.');
    await add(GROUP, BOB, 'Dinner', BigInt(12000), active);
    await add(GROUP, CHARLIE, 'Museum tickets', BigInt(8000), active);
    const groceries = await add(GROUP, ALICE, 'Groceries', BigInt(4000), active);
    await api.correctExpense(GROUP, groceries.key, { name: 'Groceries and snacks', description: 'Updated receipt', total: new Money(BigInt(4800)), participantIds: active, split: { strategy: 'equal' }, expectedRevision: groceries.revision });
    const taxi = await add(GROUP, ALICE, 'Taxi', BigInt(4000), active);
    await api.removeExpense(GROUP, taxi.key, taxi.revision);
    await add(GROUP, ALICE, 'A particularly long expense name for checking wrapping and narrow screen layouts', BigInt(1), active);
    async function transfer(groupId: string, author: string, senderId: string, recipientId: string, minor: number) {
        fixture.callerId = author;
        return api.createSettlement(groupId, { senderId, recipientId, amount: new Money(BigInt(minor)) });
    }
    const corrected = await transfer(GROUP, BOB, BOB, ALICE, 7500);
    fixture.callerId = ALICE;
    await api.correctSettlement(GROUP, corrected.key, { amount: new Money(BigInt(7000)), expectedRevision: corrected.revision });
    fixture.setActor(FORMER, 'inactive');
    await transfer(GROUP, ALICE, FORMER, ALICE, 4000);
    await transfer(GROUP, BOB, BOB, CHARLIE, 2500); // Alice is an administrator but not a party.
    const removed = await transfer(GROUP, ALICE, ALICE, OTHER_ALICE, 300);
    await api.removeSettlement(GROUP, removed.key, removed.revision);
    await add(CLOSED, ALICE, 'Train tickets', BigInt(9000), [ALICE, BOB, CHARLIE]);
    fixture.setState('closed', CLOSED);
    await transfer(CLOSED, BOB, BOB, ALICE, 3000); // Charlie still owes 30 EUR overall.
    await add(ARCHIVED, ALICE, 'Accommodation', BigInt(4000), [ALICE, BOB]);
    await transfer(ARCHIVED, BOB, BOB, ALICE, 2000);
    fixture.callerId = ALICE;
    const settled = await api.getBalances({ groupId: ARCHIVED });
    await api.transition(ARCHIVED, { newState: 'archived', expectedRevision: settled.revision });
    await add(MEMBER, BOB, 'Lunch', BigInt(1500), [ALICE, BOB, CHARLIE]);
    fixture.callerId = ALICE;
}

/** Acceptance-only controls simulate real changes in the in-memory provider, not UI state overrides. */
export interface FinancePreviewControls {
    loseNextMutationResponse(): Promise<void>;
    setAuthorityUnavailable(value: boolean): Promise<void>;
    correctSettlement(groupId: string, key: string, amountMinor: number): Promise<void>;
    advanceHead(groupId: string): Promise<void>;
}

/** No fallback to the network. All state belongs to this single preview runtime. */
export function createFinancePreviewFetch(origin: string = typeof location !== 'undefined' ? location.origin : 'http://sharewise.invalid', expose?: (controls: FinancePreviewControls) => void): typeof fetch {
    const fixture = new FinanceFixture();
    const groups = new Map([
        [GROUP, workspace(GROUP, 'Lisbon weekender', 'A shared weekend away with friends. We use this group to organize accommodation, transportation, groceries, museum visits and other activities.\nLong descriptions can be expanded and collapsed while keeping group information available on all screen sizes.\nA longer line provides another opportunity to check wrapping and narrow-screen layout without changing the existing finance fixtures.', active)],
        [EMPTY, workspace(EMPTY, 'Empty group', 'For testing revision zero and the empty state.', [ALICE, BOB, CHARLIE])],
        [CLOSED, workspace(CLOSED, 'Closed trip', 'Expenses frozen; record the remaining €30 from Charlie to Alice to settle this group.', [ALICE, BOB, CHARLIE])],
        [ARCHIVED, workspace(ARCHIVED, 'Archived trip', 'Settled and archived; all financial writes disabled, history remains available.', [ALICE, BOB, CHARLIE])],
        [MEMBER, workspace(MEMBER, 'Member view', 'Alice is a member, not the group administrator.', [ALICE, BOB, CHARLIE], 'member')],
        [ACTOR_LAG, workspace(ACTOR_LAG, 'Actor replication pending', 'Organizational membership is visible, but Alice is not yet a financial actor.', [ALICE, BOB, CHARLIE])],
    ]);
    let seeded: Promise<void> | undefined;
    const ensureSeeded = () => seeded ??= seed(fixture);
    const api = new FinanceApi(createApiClient([], fixture.fetch, origin));
    const controls: FinancePreviewControls = {
        async loseNextMutationResponse() { await ensureSeeded(); fixture.loseNextMutationResponse = true; },
        async setAuthorityUnavailable(value) { await ensureSeeded(); fixture.authorityUnavailable = value; },
        async correctSettlement(groupId, key, amountMinor) {
            await ensureSeeded();
            const current = await api.getSettlement({ groupId }, key);
            await api.correctSettlement(groupId, key, { amount: new Money(BigInt(amountMinor)), expectedRevision: current.settlement.change.revision });
        },
        async advanceHead(groupId) {
            await ensureSeeded();
            // Commit a real unrelated report to advance the shared revision (and affect balances).
            await api.createSettlement(groupId, { senderId: ALICE, recipientId: BOB, amount: new Money(BigInt(1)) });
        },
    };
    let signedIn = true;
    const credentials = () => ({ accessToken: 'finance-preview-only', tokenType: 'Bearer', sessionId: SESSION, expiresAt: new Date(Date.now() + 300_000).toISOString() });
    return async (input, init) => {
        const url = new URL(typeof input === 'string' ? input : input instanceof URL ? input.href : input.url);
        if (url.origin !== origin) return problem(403, 'preview_origin_mismatch');
        const path = url.pathname;
        const method = init?.method ?? 'GET';
        if (init?.signal?.aborted) throw new DOMException('Aborted', 'AbortError');
        if (path === '/api/iam/v1/auth/csrf' && method === 'GET') return json({ token: 'preview-csrf' });
        if (path === '/api/iam/v1/auth/refresh' && method === 'POST') return signedIn ? json(credentials()) : problem(401, 'unauthorized');
        if (path === '/api/iam/v1/auth/login' && method === 'POST') { signedIn = true; return json(credentials()); }
        if (path === '/api/iam/v1/auth/logout' && method === 'POST') { signedIn = false; return new Response(null, { status: 204 }); }
        if (!signedIn) return problem(401, 'unauthorized');
        if (path === '/api/iam/v1/account' && method === 'GET') return json({ userId: ALICE, displayName: 'Alice', email: 'alice@example.invalid' });
        if (path === '/api/iam/v1/profiles/lookup' && method === 'POST') {
            const { userIds } = JSON.parse(String(init?.body)) as { userIds: string[] };
            return json({ profiles: userIds.flatMap(userId => profiles.has(userId) ? [{ userId, displayName: profiles.get(userId) }] : []) });
        }
        if (path === '/api/groups/v1/groups' && method === 'GET') return json({ items: [...groups.values()].map(({ group }) => group) });
        const groupMatch = /^\/api\/groups\/v1\/groups\/([^/]+)(?:\/(workspace|invitations))?$/.exec(path);
        if (groupMatch && method === 'GET') {
            const value = groups.get(groupMatch[1]);
            if (!value) return problem(404, 'group_not_found');
            return json(groupMatch[2] === 'workspace' ? value : groupMatch[2] === 'invitations' ? { items: [] } : value.group);
        }
        if (path.startsWith('/api/finance/v1/')) {
            await ensureSeeded();
            const groupId = path.split('/')[5];
            fixture.administrator = groups.get(groupId)?.group.callerRole === 'admin';
            expose?.(controls);
            if (init?.signal?.aborted) throw new DOMException('Aborted', 'AbortError');
            return fixture.fetch(input, init);
        }
        return problem(501, 'preview_not_implemented');
    };
}

export function createFinancePreviewRuntime() {
    // Do not share fake cookie/session events with real application tabs.
    return createIdentityRuntime({ fetchImpl: createFinancePreviewFetch(undefined, controls => {
        if (typeof window !== 'undefined') Object.assign(window, { sharewiseFinancePreview: controls });
    }), channel: () => undefined });
}
