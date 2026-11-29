/** Temporary, offline browser acceptance provider. Apply only to a disposable development worktree. */
import { createIdentityRuntime } from '@/core/identity';
import { FinanceApi } from '@/core/finance/finance-api';
import { Money } from '@/core/finance/money';
import type { GroupWorkspace } from '@/core/groups';
import { createApiClient } from '@/lib/api';
import { ALICE, BOB, CHARLIE, GROUP, FinanceFixture } from '@/tests/finance/finance-fixture';

const EMPTY = '10000000-0000-4000-8000-000000000002';
const CLOSED = '10000000-0000-4000-8000-000000000003';
const OTHER_ALICE = '20000000-0000-4000-8000-000000000004';
const FORMER = '20000000-0000-4000-8000-000000000005';
const SESSION = 'a7bce821-a603-40aa-9c38-f138e6d1c909';
const CREATED = '2026-11-20T10:15:00Z';
const active = [ALICE, BOB, CHARLIE, OTHER_ALICE];
const profiles = new Map([[ALICE, 'Alice'], [BOB, 'Bob'], [CHARLIE, 'Charlie'], [OTHER_ALICE, 'Alice'], [FORMER, 'David (former member)']]);

function workspace(id: string, name: string, description: string, actors: readonly string[]): GroupWorkspace {
    const members = actors.map((userId, index) => ({
        id: `40000000-0000-4000-8000-${id.slice(-10)}${String(index + 1).padStart(2, '0')}`,
        userId, role: index === 0 ? 'admin' as const : 'member' as const, joinedAt: CREATED,
    }));
    return { group: { id, name, description, memberCount: members.length, callerRole: 'admin', createdAt: CREATED, version: 0 },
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
    fixture.setActor(FORMER, 'inactive');
    await add(CLOSED, ALICE, 'Train tickets', BigInt(9000), [ALICE, BOB, CHARLIE]);
    fixture.setState('closed', CLOSED);
    fixture.callerId = ALICE;
}

/** No fallback to the network. All state belongs to this single preview runtime. */
export function createFinancePreviewFetch(origin: string = typeof location !== 'undefined' ? location.origin : 'http://sharewise.invalid'): typeof fetch {
    const fixture = new FinanceFixture();
    const groups = new Map([
        [GROUP, workspace(GROUP, 'Lisbon weekender', 'A shared weekend away with friends.', active)],
        [EMPTY, workspace(EMPTY, 'Empty group', 'For testing revision zero and the empty state.', [ALICE, BOB, CHARLIE])],
        [CLOSED, workspace(CLOSED, 'Closed trip', 'For testing read-only financial views.', [ALICE, BOB, CHARLIE])],
    ]);
    let seeded: Promise<void> | undefined;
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
            await (seeded ??= seed(fixture));
            if (init?.signal?.aborted) throw new DOMException('Aborted', 'AbortError');
            return fixture.fetch(input, init);
        }
        return problem(501, 'preview_not_implemented');
    };
}

export function createFinancePreviewRuntime() {
    // Do not share fake cookie/session events with real application tabs.
    return createIdentityRuntime({ fetchImpl: createFinancePreviewFetch(), channel: () => undefined });
}
