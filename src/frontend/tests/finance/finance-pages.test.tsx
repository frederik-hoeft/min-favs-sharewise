import { act, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import axe from 'axe-core';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { IdentityProvider } from '@/app/identity-provider';
import { RequireAuthentication } from '@/components/auth/RequireAuthentication';
import { createIdentityRuntime, type IdentityRuntime } from '@/core/identity';
import { FinanceApi } from '@/core/finance/finance-api';
import { Money } from '@/core/finance/money';
import { createApiClient } from '@/lib/api';
import GroupViewLayout from '@/app/(app)/app/groups/view/layout';
import ExpensesPage from '@/app/(app)/app/groups/view/page';
import DetailPage from '@/app/(app)/app/groups/view/expenses/detail/page';
import { authenticationResponse } from '../identity/support';
import { TestProviders } from '../support/TestProviders';
import { deferred, json, problem, scriptedClient, workspace } from '../groups/support';
import { ALICE, BOB, CHARLIE, GROUP, FinanceFixture } from './finance-fixture';

let fixture: FinanceFixture;
let groups: ReturnType<typeof scriptedClient>;
let runtime: IdentityRuntime;
let api: FinanceApi;
let path: string;
let search: string;
let hold: Promise<Response> | undefined;
const push = vi.fn();
const replace = vi.fn();
vi.mock('next/navigation', async importOriginal => ({
    ...await importOriginal<typeof import('next/navigation')>(),
    usePathname: () => path,
    useSearchParams: () => new URLSearchParams(search),
    useRouter: () => ({ push, replace, back: vi.fn(), forward: vi.fn(), refresh: vi.fn(), prefetch: vi.fn() }),
}));
const groupPath = (id = GROUP) => `/api/groups/v1/groups/${id}/workspace`;
function roster(id = GROUP) {
    const value = workspace({ id });
    return { ...value, members: value.members.map((member, i) => ({ ...member, userId: [ALICE, BOB, CHARLIE][i] })) };
}
function page(detail = false) {
    return <TestProviders><IdentityProvider runtime={runtime}><RequireAuthentication><GroupViewLayout>{detail ? <DetailPage /> : <ExpensesPage />}</GroupViewLayout></RequireAuthentication></IdentityProvider></TestProviders>;
}
function detailRoute(key: string) { path = '/app/groups/view/expenses/detail'; search = `id=${GROUP}&expenseKey=${key}`; }
async function seed(name = 'Dinner', description: string | null = 'Restaurant') {
    return api.createExpense(GROUP, { name, description, total: new Money(BigInt(1000)), participantIds: [ALICE, BOB], split: { strategy: 'fixed', allocations: [{ participantId: ALICE, amount: new Money(BigInt(1000)) }, { participantId: BOB, amount: new Money(BigInt(0)) }] } });
}
beforeEach(() => {
    fixture = new FinanceFixture(); groups = scriptedClient(true); api = new FinanceApi(createApiClient([], fixture.fetch));
    groups.respond('GET', groupPath(), json(200, roster()));
    path = '/app/groups/view'; search = `id=${GROUP}`; hold = undefined; push.mockReset(); replace.mockReset();
    runtime = createIdentityRuntime({ fetchImpl: (input, init) => String(input).includes('/api/finance/') ? hold ?? fixture.fetch(input, init) : groups.fetchImpl(input, init) });
    runtime.session.accept(authenticationResponse('finance-access-token'));
    vi.spyOn(window, 'matchMedia').mockImplementation(query => ({ matches: query.includes('min-width'), media: query, onchange: null, addListener() {}, removeListener() {}, addEventListener() {}, removeEventListener() {}, dispatchEvent: () => false }));
});
afterEach(() => { runtime.dispose(); vi.restoreAllMocks(); });

describe('P4.4 expense read routes', () => {
    it('shows revision zero and the existing organizational aside, with no dead mutation links', async () => {
        const { container } = render(page());
        expect(await screen.findByRole('heading', { name: 'No expenses yet' })).toBeVisible();
        expect(screen.getByRole('complementary', { name: 'Group information' })).toBeInTheDocument();
        expect(within(screen.getByRole('navigation', { name: 'Group financial sections' })).getByRole('link', { name: 'Expenses' })).toHaveAttribute('aria-current', 'page');
        expect(screen.queryByRole('link', { name: 'Add expense' })).not.toBeInTheDocument();
        expect((await axe.run(container, { rules: { 'color-contrast': { enabled: false } } })).violations).toEqual([]);
    });
    it('renders newest revisions first and filters names and descriptions without another request', async () => {
        const first = await seed(); const second = await seed('Museum', 'Tickets');
        render(page());
        const list = await screen.findByRole('list', { name: 'Expenses' });
        const links = within(list).getAllByRole('link');
        expect(links[0]).toHaveAttribute('href', `/app/groups/view/expenses/detail?id=${GROUP}&expenseKey=${second.key}`);
        expect(links[1]).toHaveAttribute('href', `/app/groups/view/expenses/detail?id=${GROUP}&expenseKey=${first.key}`);
        const requests = fixture.requests.length;
        await userEvent.setup().type(screen.getByRole('textbox', { name: 'Search expenses' }), 'restaurant');
        expect(within(list).getAllByRole('link')).toHaveLength(1);
        expect(fixture.requests).toHaveLength(requests);
    });
    it('renders stored zero allocation and retained former actor on a deep link', async () => {
        const result = await seed(); fixture.setActor(BOB, 'inactive'); detailRoute(result.key);
        render(page(true));
        expect(await screen.findByRole('heading', { name: 'Dinner' })).toBeVisible();
        const allocations = screen.getByRole('list', { name: 'Allocations' });
        expect(within(allocations).getByText('€0.00')).toBeInTheDocument();
        expect(within(allocations).getByText('Former')).toBeInTheDocument();
        expect(screen.getByRole('link', { name: 'Back to expenses' })).toHaveAttribute('href', `/app/groups/view?id=${GROUP}`);
    });
    it('does not request a malformed expense key', async () => {
        detailRoute('malformed'); render(page(true));
        expect(await screen.findByRole('heading', { name: 'Expense not found' })).toBeVisible();
        expect(fixture.requests).toHaveLength(0);
    });
    it('retries provisioning and keeps actor lag distinct from missing data', async () => {
        fixture.setReady(false); render(page());
        expect(await screen.findByRole('heading', { name: 'Finances are being prepared' })).toBeVisible();
        fixture.setReady(true); fixture.setActor(ALICE, null);
        await userEvent.setup().click(screen.getByRole('button', { name: 'Try again' }));
        expect(await screen.findByText(/financial actor is not ready/)).toBeVisible();
        expect(screen.getByRole('heading', { name: 'No expenses yet' })).toBeVisible();
    });
    it('keeps Finance denial local when organizational membership is valid', async () => {
        fixture.denied = true; groups.respond('GET', groupPath(), json(200, roster())); render(page());
        expect(await screen.findByRole('heading', { name: 'Financial access unavailable' })).toBeVisible();
        await waitFor(() => expect(groups.requests.filter(r => r.path === groupPath())).toHaveLength(2));
        expect(screen.getByRole('complementary', { name: 'Group information' })).toBeInTheDocument();
        expect(fixture.requests).toHaveLength(1);
    });
    it('clears private workspace information when organizational admission fails', async () => {
        fixture.denied = true; groups.respond('GET', groupPath(), problem(404, 'group_not_found')); render(page());
        await waitFor(() => expect(groups.requests.filter(r => r.path === groupPath())).toHaveLength(2));
        await waitFor(() => expect(screen.queryByRole('heading', { name: 'Flat share' })).not.toBeInTheDocument());
    });
    it('ignores a delayed response after changing the expense key', async () => {
        const first = await seed('Dinner'); const second = await seed('Museum');
        const pending = deferred<Response>(); hold = pending.promise; detailRoute(first.key);
        const view = render(page(true)); await screen.findByText('Loading expense…');
        hold = undefined; detailRoute(second.key); view.rerender(page(true));
        expect(await screen.findByRole('heading', { name: 'Museum' })).toBeVisible();
        const old = await fixture.fetch(`http://localhost/api/finance/v1/groups/${GROUP}/expenses/${first.key}`);
        await act(async () => pending.resolve(old));
        expect(screen.queryByRole('heading', { name: 'Dinner' })).not.toBeInTheDocument();
    });
});
