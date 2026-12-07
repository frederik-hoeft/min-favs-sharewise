// @vitest-environment node
import { describe, expect, it, vi } from 'vitest';
import { createApiClient, type ApiRequestHandler } from '@/lib/api';
import { createIdentityRuntime } from '@/core/identity';
import { ATTESTATION_HEADER } from '@/lib/api/authorization-protocol';
import { authenticationResponse, ControlledLocks, jsonResponse } from '../identity/support';
import { FinanceApi } from '@/core/finance/finance-api';
import { FinancialRevision } from '@/core/finance/identifiers';
import { Money } from '@/core/finance/money';
import { MAX_EXPENSE_MINOR } from '@/core/finance/expense-amount';
import { classifyFinanceProblem } from '@/core/finance/finance-problems';
import type { ExpenseInput } from '@/core/finance/models';
import { ALICE, BOB, CHARLIE, GROUP, FinanceFixture } from './finance-fixture';

const context = { groupId: GROUP };
const rev = (decimal: string) => FinancialRevision.parse(BigInt(decimal).toString(16).padStart(16, '0'));
const at = (value: string) => ({ ...context, maxRevision: rev(value) });
const equal: ExpenseInput = { name: 'Dinner', description: null, total: new Money(BigInt(1000)), participantIds: [ALICE, BOB, CHARLIE], split: { strategy: 'equal' } };
const wire = { name: 'Dinner', description: null, totalAmountMinor: 1000, participantIds: [ALICE, BOB, CHARLIE], splitStrategy: 'equal' };
const base = `http://sharewise.invalid/api/finance/v1/groups/${GROUP}`;
const snapshot = { groupId: GROUP, revision: '0000000000000001', state: 'open' };
const actors = [ALICE, BOB, CHARLIE].map(userId => ({ userId, status: 'active' }));
const KEY = '30000000-0000-4000-8000-000000000001';
const change = { revision: '0000000000000001', actorId: ALICE, createdAt: '2026-11-28T12:00:00Z' };
const expense = { key: KEY, change, payerId: ALICE, name: 'Dinner', description: null, totalAmountMinor: 1000, splitStrategy: 'equal', participantCount: 3 };
const allocations = [{ participantId: ALICE, amountMinor: 334 }, { participantId: BOB, amountMinor: 333 }, { participantId: CHARLIE, amountMinor: 333 }];
const detail = { ...snapshot, actors, expense: { ...expense, allocations } };
const response = (value: unknown, status = 200) => new Response(JSON.stringify(value), { status, headers: { 'content-type': 'application/json' } });
const apiFor = (value: unknown, status = 200) => new FinanceApi(createApiClient([], async () => response(value, status)));
const fixtureApi = (fixture = new FinanceFixture()) => ({ fixture, api: new FinanceApi(createApiClient([], fixture.fetch)) });

describe('Finance REST contract', () => {
    it('uses the existing same-origin transport and canonical paths for all eight operations', async () => {
        const { fixture, api } = fixtureApi();
        await api.listActors(GROUP);
        expect((await api.listExpenses(context)).revision.toDecimalString()).toBe('0');
        const created = await api.createExpense(GROUP, equal);
        const key = created.key;
        await api.getExpense(at('1'), key);
        await api.correctExpense(GROUP, key, { ...equal, expectedRevision: created.revision });
        await api.getBalances(context);
        await api.getHistory(at('2'));
        await api.removeExpense(GROUP, key, rev('2'));
        expect(fixture.requests).toEqual([
            { method: 'GET', url: `${base}/actors`, body: undefined },
            { method: 'GET', url: `${base}/expenses`, body: undefined },
            { method: 'POST', url: `${base}/expenses`, body: wire },
            { method: 'GET', url: `${base}/expenses/${key}?maxRevision=0000000000000001`, body: undefined },
            { method: 'PUT', url: `${base}/expenses/${key}`, body: { ...wire, expectedRevision: '0000000000000001' } },
            { method: 'GET', url: `${base}/balances`, body: undefined },
            { method: 'GET', url: `${base}/history?maxRevision=0000000000000002`, body: undefined },
            { method: 'DELETE', url: `${base}/expenses/${key}?expectedRevision=0000000000000002`, body: undefined },
        ]);
    });
    it('uses exact fixed allocation DTOs rather than serializing domain objects or sending a payer', async () => {
        const { fixture, api } = fixtureApi();
        await api.createExpense(GROUP, { ...equal, total: new Money(MAX_EXPENSE_MINOR), participantIds: [BOB, ALICE], split: { strategy: 'fixed', allocations: [
            { participantId: BOB, amount: new Money(MAX_EXPENSE_MINOR) }, { participantId: ALICE, amount: new Money(BigInt(0)) },
        ] } });
        expect(fixture.requests[0].body).toEqual({ name: 'Dinner', description: null, totalAmountMinor: 2147483647, splitStrategy: 'fixed', allocations: [
            { participantId: ALICE, amountMinor: 0 }, { participantId: BOB, amountMinor: 2147483647 },
        ] });
    });
    it('serializes literal high hexadecimal coordinates without numeric conversion', async () => {
        const fetchImpl = vi.fn<typeof fetch>()
            .mockResolvedValueOnce(response({ ...snapshot, revision: '7fffffffffffffff', items: [] }))
            .mockResolvedValueOnce(response({ groupId: GROUP, key: KEY, revision: '0000000000000100' }));
        const api = new FinanceApi(createApiClient([], fetchImpl));
        await expect(api.getHistory({ ...context, maxRevision: FinancialRevision.parse('7fffffffffffffff') }))
            .resolves.toMatchObject({ revision: { value: '7fffffffffffffff' } });
        await expect(api.correctExpense(GROUP, KEY, { ...equal, expectedRevision: FinancialRevision.parse('00000000000000ff') }))
            .resolves.toMatchObject({ revision: { value: '0000000000000100' } });
        expect(fetchImpl.mock.calls[0][0]).toBe(`${base}/history?maxRevision=7fffffffffffffff`);
        expect(JSON.parse(String(fetchImpl.mock.calls[1][1]?.body))).toEqual({ ...wire, expectedRevision: '00000000000000ff' });
    });
    it('decodes literal numeric constituent boundaries exactly', async () => {
        const value = { ...detail, expense: { ...expense, totalAmountMinor: 2147483647, allocations: [
            { participantId: ALICE, amountMinor: 0 }, { participantId: BOB, amountMinor: 2147483647 },
        ] } };
        const decoded = await apiFor(value).getExpense(context, KEY);
        expect(decoded.expense.total.amountMinor).toBe(BigInt(2147483647));
        expect(decoded.expense.allocations.map(a => a.amount.amountMinor)).toEqual([BigInt(0), BigInt(2147483647)]);
    });
    it.each([-1, 0.5, 2147483648, 9007199254740992, '1', null, undefined])('rejects invalid constituent representation %j in totals and shares', async amountMinor => {
        await expect(apiFor({ ...detail, expense: { ...detail.expense, totalAmountMinor: amountMinor } }).getExpense(context, KEY)).rejects.toMatchObject({ code: 'invalid_response' });
        await expect(apiFor({ ...detail, expense: { ...detail.expense, allocations: [{ participantId: ALICE, amountMinor }] } }).getExpense(context, KEY)).rejects.toMatchObject({ code: 'invalid_response' });
    });
    it.each([null, [], {}, 0, '0', { amountMinor: 0 }, { amountMinor: '-0' }, { amountMinor: '01' }, { amountMinor: '1.0' }, { amountMinor: '1e3' }, { amountMinor: '1\n' }])('rejects malformed Money objects %j', async invalid => {
        const balance = { ...snapshot, totalExpenses: { amountMinor: '0' }, remaining: { amountMinor: '0' }, items: [{ ...actors[0], balance: { amountMinor: '0' } }] };
        await expect(apiFor({ ...balance, totalExpenses: invalid }).getBalances(context)).rejects.toMatchObject({ code: 'invalid_response' });
        await expect(apiFor({ ...balance, items: [{ ...actors[0], balance: invalid }] }).getBalances(context)).rejects.toMatchObject({ code: 'invalid_response' });
    });
    it('rejects obsolete balance and revision wire formats', async () => {
        await expect(apiFor({ ...snapshot, totalExpensesMinor: '0', remainingMinor: '0', items: [] }).getBalances(context)).rejects.toMatchObject({ code: 'invalid_response' });
        await expect(apiFor({ ...snapshot, revision: '1', items: [] }).getHistory(context)).rejects.toMatchObject({ code: 'invalid_response' });
    });
    it('delegates recovery and cancellation to the existing transport', async () => {
        const recover = vi.fn(async () => {});
        const handler: ApiRequestHandler = { kind: 'primary', begin: () => ({ recover: () => ({ key: 'primary', run: recover }) }) };
        const fetchImpl = vi.fn<typeof fetch>().mockResolvedValueOnce(response({ code: 'expired' }, 401)).mockResolvedValueOnce(response({ ...snapshot, actors, items: [expense] }));
        const api = new FinanceApi(createApiClient([handler], fetchImpl, 'https://sharewise.example'));
        await expect(api.listExpenses(context)).resolves.toMatchObject({ groupId: GROUP });
        expect(recover).toHaveBeenCalledOnce();
        expect(fetchImpl.mock.calls.map(c => c[0])).toEqual([`https://sharewise.example/api/finance/v1/groups/${GROUP}/expenses`, `https://sharewise.example/api/finance/v1/groups/${GROUP}/expenses`]);
        const controller = new AbortController(); controller.abort();
        await expect(api.listExpenses(context, controller.signal)).rejects.toMatchObject({ code: 'request_aborted' });
        expect(fetchImpl).toHaveBeenCalledTimes(2);
    });
    it('acquires real group-scoped supplementary credentials before replaying a Finance mutation', async () => {
        const fixture = new FinanceFixture();
        const trace: string[] = [];
        const now = Date.parse('2026-11-28T12:00:00Z');
        const runtime = createIdentityRuntime({ origin: 'https://sharewise.test', locks: () => new ControlledLocks().manager,
            attestationCaches: { now: () => now }, fetchImpl: async (target, init) => {
                const url = new URL(String(target));
                trace.push(url.pathname);
                const headers = new Headers(init?.headers);
                expect(headers.get('Authorization')).toBe('Bearer primary');
                if (url.pathname === '/api/groups/v1/domain-principal/attestations') {
                    expect(headers.get(ATTESTATION_HEADER)).toBeNull();
                    expect(JSON.parse(String(init?.body))).toEqual({ kind: 'membership', scope: GROUP });
                    return jsonResponse({ attestation: 'header.payload.signature', expiresAt: new Date(now + 120000).toISOString() });
                }
                if (!headers.has(ATTESTATION_HEADER)) return jsonResponse({ code: 'attestation_required', authorization: {
                    requirementId: 'member', credential: { authority: 'groups', kind: 'membership', scope: GROUP }, cache: { policy: 'path_affine' },
                } }, 401);
                expect(headers.get(ATTESTATION_HEADER)).toBe('header.payload.signature');
                return fixture.fetch(target, init);
            } });
        try {
            runtime.session.accept(authenticationResponse('primary'));
            const api = new FinanceApi(runtime.forSession(runtime.session.getSessionId()!).api);
            await expect(api.createExpense(GROUP, equal)).resolves.toMatchObject({ revision: rev('1') });
            expect(trace).toEqual([`/api/finance/v1/groups/${GROUP}/expenses`, '/api/groups/v1/domain-principal/attestations', `/api/finance/v1/groups/${GROUP}/expenses`]);
            expect(fixture.requests).toHaveLength(1);

            // P4.5 FA-07: the warm route (same method and path) takes 1 request; another route of the same
            // group takes 2, reusing the cached group credential without a new issuance.
            trace.length = 0;
            await api.createExpense(GROUP, equal);
            expect(trace).toEqual([`/api/finance/v1/groups/${GROUP}/expenses`]);
            trace.length = 0;
            await api.listActors(GROUP);
            expect(trace).toEqual([`/api/finance/v1/groups/${GROUP}/actors`, `/api/finance/v1/groups/${GROUP}/actors`]);
        } finally { runtime.dispose(); }
    });
    it('rejects invalid local identities and revisions without dispatch', async () => {
        const fetchImpl = vi.fn<typeof fetch>();
        const api = new FinanceApi(createApiClient([], fetchImpl));
        await expect(api.listActors('../groups')).rejects.toThrow();
        await expect(api.removeExpense(GROUP, KEY, rev('0'))).rejects.toThrow();
        expect(fetchImpl).not.toHaveBeenCalled();
    });
    const invalidCommands: { name: string; input: ExpenseInput }[] = [
        { name: 'zero total', input: { ...equal, total: new Money(BigInt(0)) } },
        { name: 'negative total', input: { ...equal, total: new Money(BigInt(-1)) } },
        { name: 'first excessive total', input: { ...equal, total: new Money(BigInt('2147483648')) } },
        { name: 'total beyond safe integer range', input: { ...equal, total: new Money(BigInt('9007199254740993')) } },
        { name: 'negative fixed share', input: { ...equal, participantIds: [ALICE], split: { strategy: 'fixed', allocations: [
            { participantId: ALICE, amount: new Money(BigInt(-1)) },
        ] } } },
        { name: 'first excessive fixed share', input: { ...equal, total: new Money(MAX_EXPENSE_MINOR), participantIds: [ALICE], split: { strategy: 'fixed', allocations: [
            { participantId: ALICE, amount: new Money(BigInt('2147483648')) },
        ] } } },
        { name: 'nonconserving fixed sum above int4', input: { ...equal, total: new Money(MAX_EXPENSE_MINOR), participantIds: [ALICE, BOB], split: { strategy: 'fixed', allocations: [
            { participantId: ALICE, amount: new Money(MAX_EXPENSE_MINOR) }, { participantId: BOB, amount: new Money(MAX_EXPENSE_MINOR) },
        ] } } },
    ];
    describe.each(['create', 'correct'] as const)('%s expense outbound validation', operation => {
        it.each(invalidCommands)('rejects $name without dispatch', async ({ input }) => {
            const fetchImpl = vi.fn<typeof fetch>();
            const api = new FinanceApi(createApiClient([], fetchImpl));
            const result = operation === 'create' ? api.createExpense(GROUP, input)
                : api.correctExpense(GROUP, KEY, { ...input, expectedRevision: rev('1') });
            await expect(result).rejects.toMatchObject({ code: 'validation_failed' });
            expect(fetchImpl).not.toHaveBeenCalled();
        });
    });
    it('enforces exact success status and mutation identity/version', async () => {
        const ack = { groupId: GROUP, key: KEY, revision: '0000000000000002' };
        await expect(apiFor(ack).createExpense(GROUP, equal)).rejects.toMatchObject({ code: 'unexpected_response' });
        await expect(apiFor({ ...ack, key: BOB }).correctExpense(GROUP, KEY, { ...equal, expectedRevision: rev('1') })).rejects.toMatchObject({ code: 'invalid_response' });
        await expect(apiFor({ ...ack, revision: '0000000000000001' }).removeExpense(GROUP, KEY, rev('1'))).rejects.toMatchObject({ code: 'invalid_response' });
    });
    it.each([
        { ...detail, groupId: BOB }, { ...detail, revision: '0000000000000002' },
        { ...detail, expense: { ...detail.expense, key: BOB } },
        { ...detail, expense: { ...detail.expense, splitStrategy: 'weighted' } },
        { ...detail, expense: { ...detail.expense, totalAmountMinor: '1000' } },
        { ...detail, expense: { ...detail.expense, totalAmountMinor: '01000' } },
        { ...detail, expense: { ...detail.expense, totalAmountMinor: 2147483648 } },
        { ...detail, expense: { ...detail.expense, name: null } },
        { ...detail, expense: { ...detail.expense, participantCount: 2.5 } },
        { ...detail, expense: { ...detail.expense, allocations: null } },
    ])('rejects malformed or mismatched detail %j', async value => {
        await expect(apiFor(value).getExpense(at('1'), KEY)).rejects.toMatchObject({ code: 'invalid_response' });
    });
    it('decodes persisted expense text without applying the current command policy', async () => {
        const name = '😀'.repeat(129);
        const description = '\n' + 'x'.repeat(1025);
        const historical = { ...expense, name, description };
        await expect(apiFor({ ...detail, expense: { ...historical, allocations } }).getExpense(at('1'), KEY)).resolves.toMatchObject({ expense: { name, description } });
        await expect(apiFor({ ...snapshot, actors, items: [historical] }).listExpenses(at('1'))).resolves.toMatchObject({ items: [{ name, description }] });
    });
    it('decodes expense projections without revalidating provider business invariants', async () => {
        const shares = [...allocations.slice(0, 2), { ...allocations[2], amountMinor: 0 }];
        const result = await apiFor({ ...detail, actors: [actors[0]], expense: { ...detail.expense, change: { ...change, revision: '0000000000000002' }, participantCount: 2, allocations: shares } }).getExpense(at('1'), KEY);
        expect(result.expense.participantCount).toBe(2);
        expect(result.expense.allocations.map(a => a.amount.amountMinor)).toEqual([BigInt(334), BigInt(333), BigInt(0)]);
        expect(result.expense.change.revision.toDecimalString()).toBe('2');
        const ledger = await apiFor({ ...snapshot, actors, items: [expense, { ...expense, change: { ...change, revision: '0000000000000002' } }] }).listExpenses(context);
        expect(ledger.items.map(item => item.change.revision.toDecimalString())).toEqual(['1', '2']);
    });
    it('decodes journal entries as supplied without checking order or completeness', async () => {
        const entry = { revision: '0000000000000001', actorId: ALICE, createdAt: '2026-11-28T12:00:00Z', subject: 'expense', kind: 'create', expense: { key: KEY, name: 'Dinner', payerId: ALICE, totalAmountMinor: 1000 } };
        const head = { ...snapshot, revision: '0000000000000005' };
        const history = await apiFor({ ...head, items: [entry, { ...entry, revision: '0000000000000003' }] }).getHistory(context);
        expect(history.items.map(item => item.revision.toDecimalString())).toEqual(['1', '3']);
        await expect(apiFor({ ...head, items: [] }).getHistory(context)).resolves.toMatchObject({ items: [] });
        await expect(apiFor({ ...snapshot, items: [{ ...entry, subject: 'group' }] }).getHistory(context)).rejects.toMatchObject({ code: 'invalid_response' });
    });
    it('requires UTC timestamps and rejects normalized impossible dates', async () => {
        const entry = { revision: '0000000000000001', actorId: ALICE, createdAt: '2026-11-28T13:00:00.123456789+01:00', subject: 'expense', kind: 'create', expense: { key: KEY, name: 'Dinner', payerId: ALICE, totalAmountMinor: 1000 } };
        await expect(apiFor({ ...snapshot, items: [entry] }).getHistory(context)).rejects.toMatchObject({ code: 'invalid_response' });
        await expect(apiFor({ ...snapshot, items: [{ ...entry, createdAt: '2026-11-28T12:00:00.123456789Z' }] }).getHistory(context)).resolves.toMatchObject({ items: [{ revision: rev('1') }] });
        await expect(apiFor({ ...snapshot, items: [{ ...entry, createdAt: '2026-02-31T12:00:00Z' }] }).getHistory(context)).rejects.toMatchObject({ code: 'invalid_response' });
    });
    it('counts supplementary letters and normalizes accepted fixture metadata', async () => {
        const { api } = fixtureApi();
        const name = '\u{10400}'.repeat(128);
        const created = await api.createExpense(GROUP, { ...equal, name: ` ${name} `, description: '  ' });
        expect((await api.getExpense(context, created.key)).expense).toMatchObject({ name, description: null });
        await expect(api.createExpense(GROUP, { ...equal, name: name + '\u{10400}' })).rejects.toMatchObject({ code: 'validation_failed' });
        await expect(api.createExpense(GROUP, { ...equal, name: 'Hi\nthere' })).rejects.toMatchObject({ code: 'validation_failed' });
        await expect(api.createExpense(GROUP, { ...equal, name: '... + €' })).rejects.toMatchObject({ code: 'validation_failed' });
        await expect(api.createExpense(GROUP, { ...equal, description: '\t' })).rejects.toMatchObject({ code: 'validation_failed' });
    });
    it.each(['Dinner\u200B', 'Dinner\u202E', 'Dinner 😀'])('preserves authoritative Unicode field rejection for %s', async name => {
        const fieldErrors = [{ field: 'name', code: 'unsupported_character', message: 'Unsupported character.' }];
        const fetchImpl = vi.fn<typeof fetch>().mockResolvedValue(response({ code: 'validation_failed', fieldErrors }, 400));
        const api = new FinanceApi(createApiClient([], fetchImpl));
        await expect(api.createExpense(GROUP, { ...equal, name })).rejects.toMatchObject({ code: 'validation_failed', fieldErrors });
        expect(fetchImpl).toHaveBeenCalledOnce();
    });
    it('decodes exact balance amounts without rechecking conservation or revision-zero semantics', async () => {
        const value = '18446744073709551614';
        const balance = { ...snapshot, totalExpenses: { amountMinor: value }, remaining: { amountMinor: value }, items: [
            { ...actors[0], balance: { amountMinor: value } }, { ...actors[1], balance: { amountMinor: `-${value}` } },
        ] };
        await expect(apiFor(balance).getBalances(context)).resolves.toMatchObject({ remaining: { amountMinor: BigInt(value) } });
        const inconsistent = await apiFor({ ...balance, revision: '0000000000000000', remaining: { amountMinor: '0' }, items: [balance.items[0]] }).getBalances(at('0'));
        expect(inconsistent.totalExpenses.amountMinor).toBe(BigInt(value));
        expect(inconsistent.remaining.amountMinor).toBe(BigInt(0));
        expect(inconsistent.items[0].balance.amountMinor).toBe(BigInt(value));
        await expect(apiFor({ ...balance, remaining: 0 }).getBalances(context)).rejects.toMatchObject({ code: 'invalid_response' });
    });
    it('does not trust Finance codes under incompatible status codes', async () => {
        const error = await apiFor({ code: 'finance_payer_required' }, 404).listExpenses(context).catch(e => e);
        expect(classifyFinanceProblem(error).kind).toBe('denied');
        const payer = await apiFor({ code: 'finance_payer_required' }, 403).listExpenses(context).catch(e => e);
        expect(classifyFinanceProblem(payer).kind).toBe('finance_payer_required');
    });
});

describe('stateful REST fixture', () => {
    it('preserves exact historical versions, tombstones, journal labels and balances', async () => {
        const { api } = fixtureApi();
        const { key } = await api.createExpense(GROUP, equal);
        expect((await api.getExpense(context, key)).expense.allocations.map(a => a.amount.amountMinor.toString())).toEqual(['334', '333', '333']);
        expect((await api.getBalances(context)).items.map(a => a.balance.amountMinor.toString())).toEqual(['666', '-333', '-333']);
        await api.correctExpense(GROUP, key, { ...equal, name: 'Lunch', expectedRevision: rev('1') });
        await api.removeExpense(GROUP, key, rev('2'));
        expect((await api.listExpenses(at('0'))).items).toEqual([]);
        expect((await api.getExpense(at('1'), key)).expense.name).toBe('Dinner');
        expect((await api.getExpense(at('2'), key)).expense.name).toBe('Lunch');
        expect((await api.listExpenses(context)).items).toEqual([]);
        await expect(api.getExpense(context, key)).rejects.toMatchObject({ code: 'finance_expense_not_found' });
        expect((await api.getBalances(context)).remaining.amountMinor).toBe(BigInt(0));
        expect((await api.getHistory(context)).items.map(e => e.subject === 'expense' ? [e.kind, e.expense.name] : [])).toEqual([['delete', 'Lunch'], ['update', 'Lunch'], ['create', 'Dinner']]);
        await expect(api.getHistory(at('4'))).rejects.toMatchObject({ code: 'finance_invalid_revision' });
    });
    it('resolves historical projections at a group coordinate between expense versions', async () => {
        const { fixture, api } = fixtureApi();
        const first = await api.createExpense(GROUP, equal);
        fixture.callerId = BOB;
        await api.createExpense(GROUP, { ...equal, name: 'Museum', total: new Money(BigInt(300)), participantIds: [ALICE] });
        fixture.callerId = ALICE;
        await api.correctExpense(GROUP, first.key, { ...equal, name: 'Lunch', total: new Money(BigInt(1200)), expectedRevision: first.revision });
        await api.removeExpense(GROUP, first.key, rev('3'));
        const zero = await api.getBalances(at('0'));
        expect(zero.revision.toDecimalString()).toBe('0');
        expect(zero.totalExpenses.amountMinor).toBe(BigInt(0));
        expect(zero.items.every(a => a.balance.amountMinor === BigInt(0))).toBe(true);
        expect((await api.getHistory(at('0'))).items).toEqual([]);
        const previous = await api.getExpense(at('2'), first.key);
        expect(previous.revision.toDecimalString()).toBe('2');
        expect(previous.expense.change.revision.toDecimalString()).toBe('1');
        expect(previous.expense.name).toBe('Dinner');
        const balances = await api.getBalances(at('2'));
        expect(balances.revision.toDecimalString()).toBe('2');
        expect(balances.totalExpenses.amountMinor).toBe(BigInt(1300));
        expect(balances.remaining.amountMinor).toBe(BigInt(366));
        expect(Object.fromEntries(balances.items.map(a => [a.userId, a.balance.amountMinor.toString()]))).toEqual({ [ALICE]: '366', [BOB]: '-33', [CHARLIE]: '-333' });
        const history = await api.getHistory(at('2'));
        expect(history.revision.toDecimalString()).toBe('2');
        expect(history.items.map(e => [e.revision.toDecimalString(), e.subject === 'expense' ? e.expense.name : 'group'])).toEqual([['2', 'Museum'], ['1', 'Dinner']]);
        await expect(api.getExpense(at('4'), first.key)).rejects.toMatchObject({ code: 'finance_expense_not_found' });
    });
    it('distinguishes unrelated writes, stale versions, and non-payer attempts without allocating failed revisions', async () => {
        const { fixture, api } = fixtureApi();
        const first = await api.createExpense(GROUP, equal);
        fixture.callerId = BOB;
        await api.createExpense(GROUP, equal);
        await expect(api.removeExpense(GROUP, first.key, first.revision)).rejects.toMatchObject({ code: 'finance_payer_required' });
        fixture.callerId = ALICE;
        const updated = await api.correctExpense(GROUP, first.key, { ...equal, expectedRevision: first.revision });
        expect(updated.revision.toDecimalString()).toBe('3');
        await expect(api.correctExpense(GROUP, first.key, { ...equal, expectedRevision: first.revision })).rejects.toMatchObject({ code: 'finance_expense_version_conflict' });
        expect((await api.getHistory(context)).revision.toDecimalString()).toBe('3');
    });
    it('retains former actors in existing splits but cannot reintroduce a removed inactive participant', async () => {
        const { fixture, api } = fixtureApi();
        const first = await api.createExpense(GROUP, equal);
        fixture.setActor(BOB, 'inactive');
        await expect(api.createExpense(GROUP, equal)).rejects.toMatchObject({ code: 'finance_actor_inactive' });
        await api.correctExpense(GROUP, first.key, { ...equal, expectedRevision: first.revision });
        const second = await api.correctExpense(GROUP, first.key, { ...equal, participantIds: [ALICE, CHARLIE], expectedRevision: rev('2') });
        await expect(api.correctExpense(GROUP, first.key, { ...equal, expectedRevision: second.revision })).rejects.toMatchObject({ code: 'finance_actor_inactive' });
        expect((await api.getExpense(at('1'), first.key)).actors.find(a => a.userId === BOB)?.status).toBe('inactive');
    });
    it('permits reads during caller replication lag and rejects writes, readiness, lifecycle and admission appropriately', async () => {
        const { fixture, api } = fixtureApi();
        fixture.setReady(false);
        await expect(api.listActors(GROUP)).rejects.toMatchObject({ code: 'finance_group_not_ready' });
        fixture.setReady(true);
        fixture.setActor(ALICE, null);
        expect((await api.listExpenses(context)).actors).toEqual([]);
        await expect(api.createExpense(GROUP, equal)).rejects.toMatchObject({ code: 'finance_actor_not_ready' });
        fixture.setActor(ALICE, 'active');
        fixture.setState('closed');
        expect((await api.listExpenses(context)).state).toBe('closed');
        expect((await api.listExpenses(at('0'))).state).toBe('open');
        await expect(api.createExpense(GROUP, equal)).rejects.toMatchObject({ code: 'finance_group_not_open' });
        fixture.denied = true;
        await expect(api.listExpenses(context)).rejects.toMatchObject({ status: 404, code: 'group_not_found' });
    });
    it('does not replay an unknown mutation outcome and isolates group histories', async () => {
        const { fixture, api } = fixtureApi();
        const otherGroup = '10000000-0000-4000-8000-000000000002';
        fixture.addGroup(otherGroup);
        fixture.loseNextMutationResponse = true;
        await expect(api.createExpense(GROUP, equal)).rejects.toMatchObject({ code: 'network_error' });
        expect(fixture.requests).toHaveLength(1);
        expect((await api.listExpenses(context)).items).toHaveLength(1);
        expect((await api.listExpenses({ groupId: otherGroup })).items).toEqual([]);
    });
});

describe('P5 read contract', () => {
    const expenseEntry = { ...change, subject: 'expense', kind: 'create', expense: { key: KEY, name: 'Dinner', payerId: ALICE, totalAmountMinor: 1000 } };
    const transfer = { key: KEY, senderId: BOB, recipientId: ALICE, amountMinor: 250 };
    const settlementEntry = { ...change, subject: 'settlement', kind: 'delete', settlement: transfer };
    it('requires nested positive version metadata and the canonical UTC timestamp', async () => {
        const decoded = await apiFor(detail).getExpense(context, KEY);
        expect(decoded.expense.change).toEqual({ actorId: ALICE, revision: rev('1'), createdAt: change.createdAt });
        for (const invalid of [undefined, { ...change, revision: rev('0').value }, { ...change, actorId: 'Alice' }, { ...change, createdAt: '2026-02-31T12:00:00Z' }]) {
            await expect(apiFor({ ...detail, expense: { ...detail.expense, change: invalid, revision: change.revision } }).getExpense(context, KEY)).rejects.toMatchObject({ code: 'invalid_response' });
        }
        await expect(apiFor({ ...detail, expense: { ...detail.expense, totalAmountMinor: 0 } }).getExpense(context, KEY)).rejects.toMatchObject({ code: 'invalid_response' });
    });
    it('decodes Settlement list and detail from exact immutable-version metadata', async () => {
        const item = { ...transfer, change: { ...change, actorId: BOB } };
        const fetchImpl = vi.fn<typeof fetch>().mockResolvedValueOnce(response({ ...snapshot, actors, items: [item] })).mockResolvedValueOnce(response({ ...snapshot, actors, settlement: item }));
        const api = new FinanceApi(createApiClient([], fetchImpl));
        expect((await api.listSettlements(at('1'))).items[0]).toMatchObject({ key: KEY, senderId: BOB, recipientId: ALICE, amount: { amountMinor: BigInt(250) }, change: { actorId: BOB, revision: rev('1') } });
        expect((await api.getSettlement(at('1'), KEY)).settlement.key).toBe(KEY);
        expect(fetchImpl.mock.calls.map(c => c[0])).toEqual([`${base}/settlements?maxRevision=${change.revision}`, `${base}/settlements/${KEY}?maxRevision=${change.revision}`]);
        await expect(apiFor({ ...snapshot, actors, settlement: { ...item, key: BOB } }).getSettlement(context, KEY)).rejects.toMatchObject({ code: 'invalid_response' });
        await expect(apiFor({ ...snapshot, actors, items: [{ ...item, amountMinor: 0 }] }).listSettlements(context)).rejects.toMatchObject({ code: 'invalid_response' });
    });
    it('uses the same discriminated journal codec for specialized histories with exact endpoint correlation', async () => {
        const fetchImpl = vi.fn<typeof fetch>().mockResolvedValueOnce(response({ ...snapshot, items: [expenseEntry] })).mockResolvedValueOnce(response({ ...snapshot, items: [settlementEntry] }));
        const api = new FinanceApi(createApiClient([], fetchImpl));
        expect((await api.getExpenseHistory(at('1'), KEY)).items[0]).toMatchObject({ subject: 'expense', expense: { key: KEY, total: { amountMinor: BigInt(1000) } } });
        expect((await api.getSettlementHistory(at('1'), KEY)).items[0]).toMatchObject({ subject: 'settlement', settlement: { key: KEY, amount: { amountMinor: BigInt(250) } }, kind: 'delete' });
        expect(fetchImpl.mock.calls.map(c => c[0])).toEqual([`${base}/expenses/${KEY}/history?maxRevision=${change.revision}`, `${base}/settlements/${KEY}/history?maxRevision=${change.revision}`]);
        for (const items of [[], [settlementEntry], [{ ...expenseEntry, expense: { ...expenseEntry.expense, key: BOB } }], [{ ...expenseEntry, revision: rev('2').value }]]) {
            await expect(apiFor({ ...snapshot, items }).getExpenseHistory(at('1'), KEY)).rejects.toMatchObject({ code: 'invalid_response' });
        }
        await expect(apiFor({ ...snapshot, items: [expenseEntry] }).getSettlementHistory(context, KEY)).rejects.toMatchObject({ code: 'invalid_response' });
        await expect(apiFor({ ...snapshot, items: [{ ...expenseEntry, subject: 'unknown' }] }).getHistory(context)).rejects.toMatchObject({ code: 'invalid_response' });
        await expect(apiFor({ ...snapshot, items: [{ ...expenseEntry, expense: undefined, expenseKey: KEY, expenseName: 'Dinner' }] }).getHistory(context)).rejects.toMatchObject({ code: 'invalid_response' });
    });
    it('returns a restricted historical journal even after removal, but not before creation', async () => {
        const { api } = fixtureApi();
        const first = await api.createExpense(GROUP, equal);
        const second = await api.createExpense(GROUP, equal);
        await api.removeExpense(GROUP, first.key, first.revision);
        await expect(api.getExpenseHistory(at('0'), first.key)).rejects.toMatchObject({ code: 'finance_expense_not_found' });
        const journal = await api.getExpenseHistory(context, first.key);
        expect(journal.revision.toDecimalString()).toBe('3');
        expect(journal.items.map(e => e.revision.toDecimalString())).toEqual(['3', '1']);
        expect((await api.getExpenseHistory(context, second.key)).items).toHaveLength(1);
    });
});

describe('P5 lifecycle command contract', () => {
    it('sends an exact zero expected head and correlates the committed successor', async () => {
        const { fixture, api } = fixtureApi();
        const result = await api.transition(GROUP, { newState: 'closed', expectedRevision: rev('0') });
        expect(result).toMatchObject({ groupId: GROUP, state: 'closed', revision: { value: '0000000000000001' } });
        expect(fixture.requests).toEqual([{ method: 'POST', url: `${base}/transitions`, body: { newState: 'closed', expectedRevision: '0000000000000000' } }]);
    });
    it.each([{ groupId: BOB }, { revision: '0000000000000000' }, { revision: '0000000000000002' }, { state: 'open' }])('rejects mismatched transition acknowledgment %j', async delta => {
        await expect(apiFor({ ...snapshot, state: 'closed', ...delta }).transition(GROUP, { newState: 'closed', expectedRevision: rev('0') })).rejects.toMatchObject({ code: 'invalid_response' });
    });
    it('correlates high hexadecimal revisions without loss of precision', async () => {
        const expectedRevision = FinancialRevision.parse('7ffffffffffffffe');
        await expect(apiFor({ ...snapshot, revision: '7fffffffffffffff', state: 'closed' }).transition(GROUP, { newState: 'closed', expectedRevision })).resolves.toMatchObject({ revision: { value: '7fffffffffffffff' } });
        await expect(apiFor({ ...snapshot, revision: '7fffffffffffffff', state: 'closed' }).transition(GROUP, { newState: 'closed', expectedRevision: expectedRevision.successor() })).rejects.toMatchObject({ code: 'invalid_response' });
    });
    it.each([
        ['finance_settlement_not_found', 404], ['finance_settlement_version_conflict', 409], ['finance_settlement_party_required', 403],
        ['finance_group_archived', 409], ['finance_group_revision_conflict', 409], ['finance_invalid_transition', 409],
        ['finance_group_unsettled', 409], ['finance_authority_unavailable', 503],
    ] as const)('classifies only the agreed %s status pair', async (code, status) => {
        const result = await apiFor({ status, code, title: code }, status).transition(GROUP, { newState: 'closed', expectedRevision: rev('0') }).catch(classifyFinanceProblem);
        expect(result).toMatchObject({ kind: code });
        const mismatched = await apiFor({ status: 500, code, title: code }, 500).transition(GROUP, { newState: 'closed', expectedRevision: rev('0') }).catch(classifyFinanceProblem);
        expect(mismatched).toMatchObject({ kind: 'unavailable' });
    });
    it('rejects transitions in the provider order: admission, input, archival authority, then locked state', async () => {
        const send = async (fixture: FinanceFixture, body: unknown) => {
            const response = await fixture.fetch(`${base}/transitions`, { method: 'POST', body: JSON.stringify(body) });
            return [response.status, (await response.json()).code];
        };
        const malformed = { newState: 'archived', expectedRevision: 'not-a-revision' };
        const archive = { newState: 'archived', expectedRevision: '0000000000000000' };

        const nonAdmin = new FinanceFixture();
        nonAdmin.administrator = false;
        nonAdmin.setActor(ALICE, 'inactive');
        nonAdmin.setReady(false);
        expect(await send(nonAdmin, malformed)).toEqual([403, 'finance_administrator_required']);

        const unavailable = new FinanceFixture();
        unavailable.authorityUnavailable = true;
        unavailable.setReady(false);
        expect(await send(unavailable, malformed)).toEqual([400, 'validation_failed']);
        expect(await send(unavailable, archive)).toEqual([503, 'finance_authority_unavailable']);
        expect(await send(unavailable, { newState: 'closed', expectedRevision: '0000000000000000' })).toEqual([409, 'finance_group_not_ready']);

        const inactive = new FinanceFixture();
        inactive.setActor(ALICE, 'inactive');
        expect(await send(inactive, { newState: 'closed', expectedRevision: '0000000000000005' })).toEqual([409, 'finance_actor_inactive']);
    });
});

describe('P5.4 Settlement commands and projection', () => {
    it('uses shared group revisions, immutable parties, former counterparties and exact historic balances', async () => {
        const { fixture, api } = fixtureApi();
        await api.createExpense(GROUP, { ...equal, participantIds: [BOB], split: { strategy: 'equal' } });
        fixture.setActor(BOB, 'inactive');
        const created = await api.createSettlement(GROUP, { senderId: BOB, recipientId: ALICE, amount: new Money(BigInt(500)) });
        expect(created.revision.value).toBe(rev('2').value);
        expect(fixture.requests.at(-1)).toMatchObject({ method: 'POST', url: `${base}/settlements`, body: { senderId: BOB, recipientId: ALICE, amountMinor: 500 } });
        fixture.setState('closed');
        const corrected = await api.correctSettlement(GROUP, created.key, { amount: new Money(BigInt(1000)), expectedRevision: created.revision });
        expect(corrected.revision.value).toBe(rev('4').value);
        expect(fixture.requests.at(-1)?.body).toEqual({ amountMinor: 1000, expectedRevision: rev('2').value });
        expect((await api.getBalances(at('2'))).remaining.amountMinor).toBe(BigInt(500));
        const balance = await api.getBalances(context);
        expect(balance.remaining.amountMinor).toBe(BigInt(0));
        expect(balance.totalExpenses.amountMinor).toBe(BigInt(1000));
        expect(balance.items.find(item => item.userId === BOB)).toMatchObject({ status: 'inactive', balance: { amountMinor: BigInt(0) } });
        await expect(api.correctSettlement(GROUP, created.key, { amount: new Money(BigInt(1)), expectedRevision: created.revision })).rejects.toMatchObject({ code: 'finance_settlement_version_conflict' });
        await api.removeSettlement(GROUP, created.key, corrected.revision);
        expect((await api.listSettlements(context)).items).toHaveLength(0);
        expect((await api.getSettlement(at('4'), created.key)).settlement).toMatchObject({ senderId: BOB, recipientId: ALICE, amount: { amountMinor: BigInt(1000) } });
        expect((await api.getSettlementHistory(context, created.key)).items.map(item => item.kind)).toEqual(['delete', 'update', 'create']);
        await expect(api.getSettlement(context, created.key)).rejects.toMatchObject({ code: 'finance_settlement_not_found' });
        expect((await api.getBalances(context)).remaining.amountMinor).toBe(BigInt(1000));
    });
    it('checks caller participation and lifecycle without treating zero balances as an input constraint', async () => {
        const { fixture, api } = fixtureApi();
        await expect(api.createSettlement(GROUP, { senderId: BOB, recipientId: CHARLIE, amount: new Money(BigInt(10)) })).rejects.toMatchObject({ code: 'finance_settlement_party_required' });
        const created = await api.createSettlement(GROUP, { senderId: ALICE, recipientId: BOB, amount: new Money(BigInt(10)) });
        fixture.callerId = CHARLIE;
        await expect(api.removeSettlement(GROUP, created.key, created.revision)).rejects.toMatchObject({ code: 'finance_settlement_party_required' });
        fixture.callerId = ALICE;
        await expect(api.transition(GROUP, { newState: 'archived', expectedRevision: created.revision })).rejects.toMatchObject({ code: 'finance_group_unsettled' });
        const removed = await api.removeSettlement(GROUP, created.key, created.revision);
        await api.transition(GROUP, { newState: 'archived', expectedRevision: removed.revision });
        await expect(api.createSettlement(GROUP, { senderId: ALICE, recipientId: BOB, amount: new Money(BigInt(10)) })).rejects.toMatchObject({ code: 'finance_group_archived' });
    });
    it('rejects invalid command values before transport and mismatched acknowledgments after transport', async () => {
        const fetchImpl = vi.fn<typeof fetch>().mockResolvedValue(response({ groupId: GROUP, key: BOB, revision: rev('2').value }));
        const api = new FinanceApi(createApiClient([], fetchImpl));
        for (const amount of [BigInt(0), BigInt(-1), MAX_EXPENSE_MINOR + BigInt(1)]) {
            await expect(api.createSettlement(GROUP, { senderId: ALICE, recipientId: BOB, amount: new Money(amount) })).rejects.toMatchObject({ code: 'validation_failed' });
        }
        await expect(api.createSettlement(GROUP, { senderId: ALICE, recipientId: ALICE, amount: new Money(BigInt(1)) })).rejects.toMatchObject({ code: 'validation_failed' });
        expect(fetchImpl).not.toHaveBeenCalled();
        await expect(api.correctSettlement(GROUP, KEY, { amount: new Money(BigInt(1)), expectedRevision: rev('1') })).rejects.toMatchObject({ code: 'invalid_response' });
        expect(fetchImpl).toHaveBeenCalledOnce();
    });
});
