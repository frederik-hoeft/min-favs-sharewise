import { GroupDirectoryProvider } from "@/app/(app)/app/_components/group-directory-context";
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import axe from 'axe-core';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { IdentityProvider } from '@/app/identity-provider';
import { RequireAuthentication } from '@/components/auth/RequireAuthentication';
import { createIdentityRuntime, type IdentityRuntime } from '@/core/identity';
import { FinanceApi } from '@/core/finance/finance-api';
import { Money } from '@/core/finance/money';
import { userAvatarColor } from '@/components/participants/user-presentation';
import { createApiClient } from '@/lib/api';
import GroupViewLayout from '@/app/(app)/app/groups/view/layout';
import ExpensesPage from '@/app/(app)/app/groups/view/page';
import NewExpensePage from '@/app/(app)/app/groups/view/expenses/new/page';
import DetailPage from '@/app/(app)/app/groups/view/expenses/detail/page';
import EditExpensePage from '@/app/(app)/app/groups/view/expenses/edit/page';
import SettlementPage from '@/app/(app)/app/groups/view/settlements/page';
import SettlementDetailPage from '@/app/(app)/app/groups/view/settlements/detail/page';
import NewSettlementPage from '@/app/(app)/app/groups/view/settlements/new/page';
import EditSettlementPage from '@/app/(app)/app/groups/view/settlements/edit/page';
import BalancesPage from '@/app/(app)/app/groups/view/balances/page';
import HistoryPage from '@/app/(app)/app/groups/view/history/page';
import { authenticationResponse, SESSION_TWO } from '../identity/support';
import { TestProviders } from '../support/TestProviders';
import { ContractErrorBoundary } from '../support/ContractErrorBoundary';
import { deferred, json, problem, scriptedClient, workspace } from '../groups/support';
import { ALICE, BOB, CHARLIE, GROUP, FinanceFixture } from './finance-fixture';

let fixture: FinanceFixture;
let groups: ReturnType<typeof scriptedClient>;
let runtime: IdentityRuntime;
let api: FinanceApi;
let path: string;
let search: string;
let hold: Promise<Response> | undefined;
let interceptFinance: ((url: string, init?: RequestInit) => Promise<Response> | undefined) | undefined;
const push = vi.fn();
const replace = vi.fn();
vi.mock('next/navigation', async importOriginal => ({
    ...await importOriginal<typeof import('next/navigation')>(),
    usePathname: () => path,
    useSearchParams: () => new URLSearchParams(search),
    useRouter: () => ({ push, replace, back: vi.fn(), forward: vi.fn(), refresh: vi.fn(), prefetch: vi.fn() }),
}));
const groupPath = (id = GROUP) => `/api/groups/v1/groups/${id}/workspace`;
function roster(id = GROUP, callerRole: 'admin' | 'member' = 'admin') {
    const value = workspace({ id, callerRole });
    return { ...value, members: value.members.map((member, i) => ({ ...member, userId: [ALICE, BOB, CHARLIE][i] })) };
}
function page(detail = false) {
    return <TestProviders><IdentityProvider runtime={runtime}><RequireAuthentication><GroupDirectoryProvider><GroupViewLayout>{path.endsWith('/settlements/new') ? <NewSettlementPage /> : path.endsWith('/settlements/edit') ? <EditSettlementPage /> : path.endsWith('/settlements/detail') ? <SettlementDetailPage /> : path.endsWith('/settlements') ? <SettlementPage /> : path.endsWith('/expenses/new') ? <NewExpensePage /> : path.endsWith('/expenses/edit') ? <EditExpensePage /> : path.endsWith('/balances') ? <BalancesPage /> : path.endsWith('/history') ? <HistoryPage /> : detail ? <DetailPage /> : <ExpensesPage />}</GroupViewLayout></GroupDirectoryProvider></RequireAuthentication></IdentityProvider></TestProviders>;
}
function detailRoute(key: string) { path = '/app/groups/view/expenses/detail'; search = `id=${GROUP}&expenseKey=${key}`; }
async function seed(name = 'Dinner', description: string | null = 'Restaurant') {
    return api.createExpense(GROUP, { name, description, total: new Money(BigInt(1000)), participantIds: [ALICE, BOB], split: { strategy: 'fixed', allocations: [{ participantId: ALICE, amount: new Money(BigInt(1000)) }, { participantId: BOB, amount: new Money(BigInt(0)) }] } });
}
beforeEach(() => {
    // jsdom has no layout engine; real geometry is reserved for browser acceptance.
    vi.stubGlobal('ResizeObserver', class { observe() {} unobserve() {} disconnect() {} });
    fixture = new FinanceFixture(); groups = scriptedClient(true, true); api = new FinanceApi(createApiClient([], fixture.fetch));
    groups.respond('GET', groupPath(), json(200, roster()));
    path = '/app/groups/view'; search = `id=${GROUP}`; hold = undefined; interceptFinance = undefined; push.mockReset(); replace.mockReset();
    runtime = createIdentityRuntime({ fetchImpl: (input, init) => String(input).includes('/api/finance/') ? interceptFinance?.(String(input), init) ?? (String(input).endsWith('/actors') && !path.endsWith('/new') && !path.endsWith('/edit') ? undefined : hold?.then(response => response.clone())) ?? fixture.fetch(input, init) : groups.fetchImpl(input, init) });
    runtime.session.accept(authenticationResponse('finance-access-token'));
    vi.spyOn(window, 'matchMedia').mockImplementation(query => ({ matches: query.includes('min-width'), media: query, onchange: null, addListener() {}, removeListener() {}, addEventListener() {}, removeEventListener() {}, dispatchEvent: () => false }));
});
afterEach(() => { runtime.dispose(); vi.restoreAllMocks(); vi.unstubAllGlobals(); });

describe('component-local Finance preconditions', () => {
    it.each([
        ['expenses', 'Expense ledger', '/app/groups/view'],
        ['balances', 'Group balances', '/app/groups/view/balances'],
        ['history', 'Financial history', '/app/groups/view/history'],
    ])('fails fast on ambiguous %s rendering keys', async (endpoint, diagnostic, route) => {
        await seed();
        const wire = await (await fixture.fetch(`http://localhost/api/finance/v1/groups/${GROUP}/${endpoint}`)).json();
        wire.items.push({ ...wire.items[0] });
        hold = Promise.resolve(json(200, wire));
        path = route;
        render(<ContractErrorBoundary>{page()}</ContractErrorBoundary>, { onCaughtError: () => {} });
        expect(await screen.findByText(`${diagnostic}: expected unique identities`)).toBeVisible();
    });
    it.each([false, true])('fails fast on duplicate persisted allocations (correction: %s)', async correction => {
        const result = await seed();
        const url = `http://localhost/api/finance/v1/groups/${GROUP}/expenses/${result.key}`;
        const wire = await (await fixture.fetch(url)).json();
        wire.expense.allocations.push({ ...wire.expense.allocations[0], amountMinor: 250 });
        interceptFinance = request => request.endsWith(`/expenses/${result.key}`) ? Promise.resolve(json(200, wire)) : undefined;
        if (correction) editRoute(result.key); else detailRoute(result.key);
        render(<ContractErrorBoundary>{page(!correction)}</ContractErrorBoundary>, { onCaughtError: () => {} });
        expect(await screen.findByText(`${correction ? 'Correction draft allocations' : 'Allocation list'}: expected unique identities`)).toBeVisible();
        expect(screen.queryByRole('button', { name: 'Save changes' })).not.toBeInTheDocument();
    });
    it('displays the actual sum of stored shares without requiring conservation', async () => {
        const result = await seed();
        const wire = await (await fixture.fetch(`http://localhost/api/finance/v1/groups/${GROUP}/expenses/${result.key}`)).json();
        wire.expense.allocations[0].amountMinor = 750;
        hold = Promise.resolve(json(200, wire));
        detailRoute(result.key); render(page(true));
        expect(await screen.findByRole('heading', { name: '€10.00' })).toBeVisible();
        expect(within(screen.getByRole('list', { name: 'Allocations' })).getByText('€7.50')).toBeVisible();
        expect(screen.getByText('Total allocated').parentElement).toHaveTextContent('€7.50');
    });
});

describe('P4.4 expense read routes', () => {
    it('shows revision zero and the existing organizational aside, with an available creation route', async () => {
        const { container } = render(page());
        expect(await screen.findByRole('heading', { name: 'No expenses yet' })).toBeVisible();
        expect(screen.getByRole('complementary', { name: 'Group information' })).toBeInTheDocument();
        expect(within(screen.getByRole('navigation', { name: 'Group financial sections' })).getByRole('link', { name: 'Expenses' })).toHaveAttribute('aria-current', 'page');
        expect(screen.getByRole('link', { name: 'Add expense' })).toHaveAttribute('href', `/app/groups/view/expenses/new?id=${GROUP}`);
        expect((await axe.run(container, { rules: { 'color-contrast': { enabled: false } } })).violations).toEqual([]);
    });
    it('renders newest revisions first and filters names and descriptions without another request', async () => {
        const first = await seed(); const second = await seed('Museum', 'Tickets');
        render(page());
        const list = await screen.findByRole('list', { name: 'Expenses' });
        const links = within(list).getAllByRole('link');
        expect(links[0]).toHaveAttribute('href', `/app/groups/view/expenses/detail?id=${GROUP}&expenseKey=${second.key}`);
        expect(links[1]).toHaveAttribute('href', `/app/groups/view/expenses/detail?id=${GROUP}&expenseKey=${first.key}`);
        expect(links[0]).toHaveAccessibleName(/Museum.*€10\.00.*Paid by.*#00000001.*2 participants/);
        expect(within(links[0].closest('li')!).getByText('#00000001').parentElement).toHaveClass('mantine-VisuallyHidden-root');
        expect(links[0].querySelector('[data-identity-reference]')).toBeNull();
        const requests = fixture.requests.length;
        await userEvent.setup().type(screen.getByRole('textbox', { name: 'Search expenses' }), 'restaurant');
        expect(within(list).getAllByRole('link')).toHaveLength(1);
        expect(fixture.requests).toHaveLength(requests);
    });
    it('keeps expense row navigation separate from its compact identity preview', async () => {
        const result = await seed(); const { container } = render(page());
        const list = await screen.findByRole('list', { name: 'Expenses' });
        const link = within(list).getByRole('link');
        const name = await within(list).findByText('Member 00000001');
        const target = name.parentElement!;
        expect(target.closest('a')).toBeNull();
        expect(link).toHaveAttribute('href', `/app/groups/view/expenses/detail?id=${GROUP}&expenseKey=${result.key}`);
        const user = userEvent.setup();
        await user.pointer([{ keys: '[TouchA]', target }, { keys: '[/TouchA]', target }]);
        expect(within(await screen.findByRole('tooltip')).getByText(ALICE)).toBeVisible();
        expect(push).not.toHaveBeenCalled(); expect(replace).not.toHaveBeenCalled();
        await user.keyboard('{Escape}');
        await waitFor(() => expect(screen.queryByRole('tooltip')).not.toBeInTheDocument());
        expect((await axe.run(container, { rules: { 'color-contrast': { enabled: false } } })).violations).toEqual([]);
    });
    it('offers expense editing through its transparent overflow menu', async () => {
        const result = await seed(); detailRoute(result.key); render(page(true));
        const menu = await screen.findByRole('button', { name: 'Expense actions' });
        expect(menu).toHaveAttribute('data-variant', 'subtle');
        await userEvent.setup().click(menu);
        expect(screen.getByRole('menuitem', { name: 'Edit expense' })).toHaveAttribute('href', `/app/groups/view/expenses/edit?id=${GROUP}&expenseKey=${result.key}`);
    });
    it('renders stored zero allocation and retained former actor on a deep link', async () => {
        const result = await seed(); fixture.setActor(BOB, 'inactive'); detailRoute(result.key);
        render(page(true));
        expect(await screen.findByRole('heading', { name: 'Dinner' })).toBeVisible();
        const allocations = screen.getByRole('list', { name: 'Allocations' });
        expect(within(allocations).getByText('€0.00')).toBeInTheDocument();
        expect(within(allocations).getByText('Left')).toBeInTheDocument();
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
        expect(fixture.requests.filter(r => !r.url.endsWith('/actors'))).toHaveLength(1);
    });
    it('treats a missing Finance provider as a non-disclosing denial without losing authorized group information', async () => {
        const missing = vi.fn(async () => json(404, { status: 404, title: 'Not Found' }));
        interceptFinance = missing;
        groups.respond('GET', groupPath(), json(200, roster()));
        render(page());
        expect(await screen.findByText('The requested financial information does not exist or you do not have access to it.')).toBeVisible();
        await waitFor(() => expect(groups.requests.filter(r => r.path === groupPath())).toHaveLength(2));
        expect(screen.getByRole('complementary', { name: 'Group information' })).toBeVisible();
        expect(screen.queryByRole('link', { name: 'Add expense' })).not.toBeInTheDocument();
        expect(screen.queryByRole('button', { name: 'Try again' })).not.toBeInTheDocument();
        expect(missing).toHaveBeenCalledTimes(2);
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

function creationRoute() { path = '/app/groups/view/expenses/new'; search = `id=${GROUP}`; }
async function fillCreation(total = '10.00') {
    const user = userEvent.setup();
    const name = await screen.findByRole('textbox', { name: /^Name/ });
    await user.type(name, 'Lunch');
    await user.type(screen.getByRole('textbox', { name: /Total amount/ }), total);
    await user.click(screen.getByRole('button', { name: 'Next' }));
    return user;
}
async function chooseFixed(user: ReturnType<typeof userEvent.setup>) {
    await user.click(screen.getByRole('combobox', { name: 'Split strategy' }));
    await user.click(await screen.findByRole('option', { name: 'Fixed amounts' }));
}
function mutations() { return fixture.requests.filter(r => r.method !== 'GET'); }

describe('P4.4 expense creation wizard', () => {
    it('defaults to all active actors and submits an exact equal split once, then reloads committed detail', async () => {
        creationRoute(); const view = render(page());
        const user = await fillCreation();
        expect(screen.getByRole('textbox', { name: /Total amount/ })).toHaveAttribute('readonly');
        const preview = screen.getByRole('list', { name: 'Allocation preview' });
        expect(within(preview).getByText('€3.34')).toBeVisible();
        expect(within(preview).getAllByText('€3.33')).toHaveLength(2);
        await user.click(screen.getByRole('button', { name: 'Next' }));
        expect(screen.getByRole('textbox', { name: /^Name/ })).toHaveAttribute('readonly');
        const submit = screen.getByRole('button', { name: 'Create expense' });
        act(() => { submit.click(); submit.click(); });
        await waitFor(() => expect(replace).toHaveBeenCalledOnce());
        expect(mutations()).toHaveLength(1);
        expect(mutations()[0].body).toEqual({ name: 'Lunch', description: null, totalAmountMinor: 1000, participantIds: [ALICE, BOB, CHARLIE], splitStrategy: 'equal' });
        const key = (await api.listExpenses({ groupId: GROUP })).items[0].key;
        expect(replace).toHaveBeenCalledWith(`/app/groups/view/expenses/detail?id=${GROUP}&expenseKey=${key}`);
        detailRoute(key); view.rerender(page(true));
        expect(await screen.findByRole('heading', { name: 'Lunch' })).toBeVisible();
        expect(screen.getByText('Expense created.')).toBeVisible();
        expect(within(screen.getByRole('list', { name: 'Allocations' })).getByText('€3.34')).toBeVisible();
    });
    it('uses exact zero shares for one cent and does not submit when Enter is pressed in the participant picker', async () => {
        creationRoute(); render(page()); const user = userEvent.setup();
        const name = await screen.findByRole('textbox', { name: /^Name/ });
        await user.type(name, 'Cent');
        await user.type(screen.getByRole('textbox', { name: /Total amount/ }), '0.01');
        const picker = screen.getByRole('combobox', { name: /^Participants \(/ });
        const split = screen.getByRole('region', { name: 'Split expense' });
        expect(split).not.toContainElement(name);
        expect(split).not.toContainElement(screen.getByRole('textbox', { name: /Total amount/ }));
        expect(split).not.toContainElement(screen.getByRole('textbox', { name: 'Note' }));
        expect(split).toContainElement(picker);
        expect(split).toContainElement(screen.getByRole('button', { name: 'Next' }));
        await user.click(picker); await user.keyboard('{Enter}{Escape}');
        expect(mutations()).toHaveLength(0);
        expect(picker).toHaveAccessibleName('Participants (3 selected)');
        await user.click(screen.getByRole('button', { name: 'Next' }));
        expect(within(screen.getByRole('list', { name: 'Allocation preview' })).getAllByText('€0.00')).toHaveLength(2);
    });
    it('keeps fixed values for unchanged participants and does not redistribute when the total changes', async () => {
        creationRoute(); render(page()); const user = await fillCreation(); await chooseFixed(user);
        const fields = screen.getAllByRole('textbox', { name: /Share for/ });
        expect(fields).toHaveLength(3);
        expect(screen.getByRole('button', { name: 'Next' })).toBeDisabled();
        await user.type(fields[0], '6.00'); await user.type(fields[1], '4.00'); await user.type(fields[2], '0');
        expect(screen.getByRole('button', { name: 'Next' })).toBeEnabled();
        await user.click(screen.getByRole('button', { name: 'Back' }));
        const total = screen.getByRole('textbox', { name: /Total amount/ }); await user.clear(total); await user.type(total, '11.00');
        await user.click(screen.getByRole('button', { name: 'Next' }));
        expect(screen.getAllByRole('textbox', { name: /Share for/ }).map(el => (el as HTMLInputElement).value)).toEqual(['6.00', '4.00', '0']);
        expect(screen.getByRole('button', { name: 'Next' })).toBeDisabled();
        await user.click(screen.getByRole('button', { name: 'Back' }));
        const removes = screen.getAllByRole('button', { name: /^Remove / });
        await user.click(removes[2]);
        const picker = screen.getByRole('combobox', { name: 'Participants (2 selected)' });
        await user.click(picker);
        await user.click(await screen.findByRole('option', { name: /#00000003/ }));
        await user.click(screen.getByRole('button', { name: 'Next' }));
        expect(screen.getAllByRole('textbox', { name: /Share for/ }).map(el => (el as HTMLInputElement).value)).toEqual(['6.00', '4.00', '']);
        expect(mutations()).toHaveLength(0);
    });
    it('retains the draft and focuses the exact field after server validation', async () => {
        creationRoute(); render(page()); const user = await fillCreation();
        const unsupported = 'Lunch\u200B';
        // Step 1 is already complete; name remains editable during split configuration.
        fireEvent.change(screen.getByRole('textbox', { name: /^Name/ }), { target: { value: unsupported } });
        await user.click(screen.getByRole('button', { name: 'Next' }));
        hold = Promise.resolve(problem(400, 'validation_failed', { fieldErrors: [{ field: 'name', code: 'unsupported_character', message: 'Name rejected.' }] }));
        await user.click(screen.getByRole('button', { name: 'Create expense' }));
        const name = await screen.findByRole('textbox', { name: /^Name/ });
        await waitFor(() => expect(name).toHaveAccessibleDescription('Name rejected.'));
        expect(name).toHaveValue(unsupported); expect(name).toHaveFocus();
        expect(replace).not.toHaveBeenCalled();
    });
    it('requires explicit reconciliation after a committed response is lost', async () => {
        creationRoute(); render(page()); const user = await fillCreation();
        await user.click(screen.getByRole('button', { name: 'Next' }));
        fixture.loseNextMutationResponse = true;
        await user.click(screen.getByRole('button', { name: 'Create expense' }));
        expect(await screen.findByText(/outcome of this expense creation is unknown/)).toBeVisible();
        expect(screen.getByRole('button', { name: 'Create expense' })).toBeDisabled();
        await user.click(screen.getByRole('button', { name: 'Refresh ledger' }));
        expect(await screen.findByText(/Current expenses · revision 1/)).toBeVisible();
        expect(mutations()).toHaveLength(1);
        const confirm = vi.spyOn(window, 'confirm').mockReturnValue(false);
        await user.click(screen.getByRole('button', { name: 'Continue editing after review' }));
        expect(confirm).toHaveBeenCalledOnce(); expect(screen.getByRole('button', { name: 'Create expense' })).toBeDisabled();
        expect(replace).not.toHaveBeenCalled();
    });
    it('aborts an abandoned creation recovery before dispatching its dependent ledger read', async () => {
        creationRoute(); const view = render(page()); const user = await fillCreation();
        await user.click(screen.getByRole('button', { name: 'Next' }));
        fixture.loseNextMutationResponse = true;
        await user.click(screen.getByRole('button', { name: 'Create expense' }));
        await screen.findByText(/outcome of this expense creation is unknown/);
        const pending = deferred<Response>();
        const recoveryFetch = vi.fn((_url: string, _init?: RequestInit) => pending.promise);
        const ledgerFetch = vi.fn();
        interceptFinance = (url, init) => {
            if (url.endsWith('/actors')) return recoveryFetch(url, init);
            if (url.endsWith('/expenses')) ledgerFetch(url);
            return undefined;
        };
        await user.click(screen.getByRole('button', { name: 'Refresh ledger' }));
        await waitFor(() => expect(recoveryFetch).toHaveBeenCalledOnce());
        const signal = recoveryFetch.mock.calls[0][1]?.signal;
        expect(signal?.aborted).toBe(false);
        // Same-document navigation can dispose the form while the read is pending.
        balanceRoute(); view.rerender(page());
        await screen.findByRole('list', { name: 'Group balances' });
        expect(signal?.aborted).toBe(true);
        // Simulate a fetch implementation that resolves even after observing cancellation.
        const late = await fixture.fetch(`http://localhost/api/finance/v1/groups/${GROUP}/actors`);
        await act(async () => pending.resolve(late));
        expect(ledgerFetch).not.toHaveBeenCalled();
        expect(replace).not.toHaveBeenCalled();
        expect(screen.getByRole('list', { name: 'Group balances' })).toBeVisible();
        expect(screen.queryByText(/Current expenses · revision/)).not.toBeInTheDocument();
        expect(mutations()).toHaveLength(1);
    });
    it('does not expose a creation form to an inactive or unreplicated caller', async () => {
        fixture.setActor(ALICE, null); creationRoute(); render(page());
        expect(await screen.findByText(/financial actor is not ready/)).toBeVisible();
        expect(screen.queryByRole('textbox', { name: /^Name/ })).not.toBeInTheDocument();
    });
    it('keeps the draft when actor eligibility changes and revalidates the selected IDs', async () => {
        creationRoute(); render(page()); const user = await fillCreation(); await user.click(screen.getByRole('button', { name: 'Next' }));
        fixture.setActor(BOB, 'inactive');
        await user.click(screen.getByRole('button', { name: 'Create expense' }));
        expect(await screen.findByText(/Financial eligibility changed\. Refresh/)).toBeVisible();
        await user.click(screen.getByRole('button', { name: 'Refresh financial actors' }));
        await waitFor(() => expect(screen.queryByText(/Financial eligibility changed\. Refresh/)).not.toBeInTheDocument());
        await user.click(screen.getByRole('button', { name: 'Create expense' }));
        expect(await screen.findByText(/Select at least one eligible participant/)).toBeVisible();
        expect(screen.getByRole('textbox', { name: /^Name/ })).toHaveValue('Lunch');
        expect(mutations()).toHaveLength(1);
    });
    it('guards dirty cancellation and application navigation', async () => {
        creationRoute(); render(page()); const user = userEvent.setup();
        await user.type(await screen.findByRole('textbox', { name: /^Name/ }), 'Draft');
        const confirm = vi.spyOn(window, 'confirm').mockReturnValue(false);
        await user.click(screen.getByRole('button', { name: 'Cancel' }));
        expect(confirm).toHaveBeenCalledOnce(); expect(replace).not.toHaveBeenCalled();
        const link = within(screen.getByRole('navigation', { name: 'Group financial sections' })).getByRole('link', { name: 'Expenses' });
        expect(fireEvent.click(link, { button: 0 })).toBe(false);
        expect(confirm).toHaveBeenCalledTimes(2);
        confirm.mockReturnValue(true); await user.click(screen.getByRole('button', { name: 'Cancel' }));
        expect(replace).toHaveBeenCalledWith(`/app/groups/view?id=${GROUP}`);
    });
});

describe('P4.4 creation boundaries', () => {
    it('submits the maximum bounded expense, retaining explicit zero', async () => {
        creationRoute(); render(page()); const user = await fillCreation('21,474,836.47'); await chooseFixed(user);
        const [first, second, third] = screen.getAllByRole('textbox', { name: /Share for/ });
        await user.type(first, '21,474,836.47'); await user.type(second, '0'); await user.type(third, '0');
        await user.click(screen.getByRole('button', { name: 'Next' }));
        const allocationList = screen.getByRole('list', { name: 'Allocation preview' });
        expect(within(allocationList).getByText('€21,474,836.47')).toBeVisible();
        expect(within(allocationList).getAllByText('€0.00')).toHaveLength(2);
        await user.click(screen.getByRole('button', { name: 'Create expense' }));
        await waitFor(() => expect(replace).toHaveBeenCalledOnce());
        expect(mutations()[0].body).toMatchObject({ totalAmountMinor: 2147483647, splitStrategy: 'fixed', allocations: [
            { participantId: ALICE, amountMinor: 2147483647 }, { participantId: BOB, amountMinor: 0 }, { participantId: CHARLIE, amountMinor: 0 },
        ] });
    });
    it('blocks excessive total and fixed share with localized field feedback', async () => {
        creationRoute(); render(page()); const user = await fillCreation('21474836.48');
        expect(screen.getByText(/Enter a positive amount up to/)).toBeVisible();
        const total = screen.getByRole('textbox', { name: /Total amount/ });
        await user.clear(total); await user.type(total, '21,474,836.47');
        await user.click(screen.getByRole('button', { name: 'Next' })); await chooseFixed(user);
        const [first, second, third] = screen.getAllByRole('textbox', { name: /Share for/ });
        await user.type(first, '21474836.48'); await user.type(second, '0'); await user.type(third, '0');
        await user.click(screen.getByRole('button', { name: 'Next' }));
        expect(screen.getByText(/Enter a nonnegative amount up to/)).toBeVisible();
        expect(mutations()).toHaveLength(0);
    });
    it('distinguishes duplicate names by actor identifier in the native participant control', async () => {
        const duplicateProfiles = () => json(200, { profiles: [ALICE, BOB, CHARLIE].map(userId => ({ userId, displayName: 'Alex' })) });
        groups.respond('POST', '/api/iam/v1/profiles/lookup', duplicateProfiles, duplicateProfiles);
        creationRoute(); const { container } = render(page());
        const picker = await screen.findByRole('combobox', { name: /^Participants \(/ });
        const pills = await screen.findByRole('group', { name: 'Selected participants' });
        await waitFor(() => expect(within(pills).getAllByRole('button', { name: /Remove .*Alex/ })).toHaveLength(3));
        expect(pills).not.toContainElement(picker);
        const user = userEvent.setup();
        const name = within(pills).getAllByText('Alex')[1].parentElement!;
        await user.hover(name);
        expect(within(await screen.findByRole('tooltip')).getByText(BOB)).toBeVisible();
        expect(picker).toHaveAccessibleName('Participants (3 selected)');
        await user.unhover(name);
        await waitFor(() => expect(screen.queryByRole('tooltip')).not.toBeInTheDocument());
        expect(screen.getByRole('region', { name: 'Selected participant list' })).toContainElement(pills);
        expect(screen.queryByRole('button', { name: 'Select all' })).not.toBeInTheDocument();
        expect(screen.queryByRole('button', { name: 'Deselect all' })).not.toBeInTheDocument();
        await user.click(picker);
        expect(screen.queryAllByRole('option')).toHaveLength(0);
        await user.keyboard('{Escape}');
        await user.click(screen.getByRole('button', { name: /Remove .*#00000002/ }));
        expect(picker).toHaveAccessibleName('Participants (2 selected)');
        await user.click(picker); await user.type(picker, '00000002');
        const option = await screen.findByRole('option', { name: /Alex.*#00000002/ });
        expect(option).toBeVisible(); expect(screen.getAllByRole('option')).toHaveLength(1);
        await user.keyboard('{ArrowDown}{Enter}');
        expect(screen.getByRole('button', { name: /Remove .*#00000002/ })).toBeVisible();
        expect(picker).toHaveValue('');
        expect(picker).toHaveAccessibleName('Participants (3 selected)');
        await user.click(picker);
        expect(screen.queryAllByRole('option')).toHaveLength(0);
        await user.keyboard('{Escape}');
        expect((await axe.run(container, { rules: { 'color-contrast': { enabled: false } } })).violations).toEqual([]);
    });
    it('fails fast on duplicate financial actor identities before initializing a draft', async () => {
        const response = await fixture.fetch(`http://localhost/api/finance/v1/groups/${GROUP}/actors`);
        const wire = await response.json();
        wire.items.push(wire.items.find((actor: { userId: string }) => actor.userId === BOB));
        hold = Promise.resolve(json(200, wire));
        creationRoute();
        render(<ContractErrorBoundary>{page()}</ContractErrorBoundary>, { onCaughtError: () => {} });
        expect(await screen.findByText('Financial actor eligibility: expected unique identities')).toBeVisible();
        expect(screen.queryByRole('combobox', { name: /^Participants/ })).not.toBeInTheDocument();
        expect(mutations()).toHaveLength(0);
    });
    it('clears the draft after terminal financial admission denial', async () => {
        creationRoute(); render(page()); const user = await fillCreation(); await user.click(screen.getByRole('button', { name: 'Next' }));
        fixture.denied = true; groups.respond('GET', groupPath(), json(200, roster()));
        await user.click(screen.getByRole('button', { name: 'Create expense' }));
        expect(await screen.findByRole('heading', { name: 'Financial access unavailable' })).toBeVisible();
        expect(screen.queryByRole('textbox', { name: /^Name/ })).not.toBeInTheDocument();
        expect(screen.getByRole('complementary', { name: 'Group information' })).toBeInTheDocument();
    });
});

function editRoute(key: string) { path = '/app/groups/view/expenses/edit'; search = `id=${GROUP}&expenseKey=${key}`; }
async function advanceCorrection(user = userEvent.setup()) {
    await screen.findByRole('textbox', { name: /^Name/ });
    await user.click(screen.getByRole('button', { name: 'Next' }));
    await user.click(screen.getByRole('button', { name: 'Next' }));
    return user;
}
async function externalCorrection(key: string, name: string) {
    const current = await api.getExpense({ groupId: GROUP }, key);
    const e = current.expense;
    return api.correctExpense(GROUP, key, { name, description: e.description, total: e.total.toMoney(), participantIds: e.allocations.map(a => a.participantId), split: { strategy: 'fixed', allocations: e.allocations.map(a => ({ participantId: a.participantId, amount: a.amount.toMoney() })) }, expectedRevision: e.change.revision });
}
async function openRemoval(user = userEvent.setup()) {
    await user.click(await screen.findByRole('button', { name: 'Expense actions' }));
    await user.click(await screen.findByRole('menuitem', { name: 'Remove expense' }));
    return screen.findByRole('dialog', { name: 'Remove expense?' });
}

describe('P4.4 expense correction', () => {
    it('blocks an excessive correction and submits the maximum with exact shares', async () => {
        const result = await seed(); editRoute(result.key); render(page()); const user = userEvent.setup();
        const total = await screen.findByRole('textbox', { name: /Total amount/ });
        await user.clear(total); await user.type(total, '21474836.48');
        await user.click(screen.getByRole('button', { name: 'Next' }));
        expect(screen.getByText(/Enter a positive amount up to/)).toBeVisible();
        const before = mutations().length;
        expect(before).toBe(1);
        await user.clear(total); await user.type(total, '21,474,836.47');
        await user.click(screen.getByRole('button', { name: 'Next' }));
        await user.click(screen.getByRole('combobox', { name: 'Split strategy' }));
        await user.click(await screen.findByRole('option', { name: 'Equal split' }));
        await user.click(screen.getByRole('button', { name: 'Next' }));
        expect(screen.getByRole('heading', { name: 'Review expense' })).toBeVisible();
        await user.click(screen.getByRole('button', { name: 'Save changes' }));
        await waitFor(() => expect(mutations()).toHaveLength(before + 1));
        expect(mutations().at(-1)?.body).toMatchObject({ totalAmountMinor: 2147483647, expectedRevision: '0000000000000001' });
        await waitFor(() => expect(replace).toHaveBeenCalledOnce());
    });
    it('admits correction atomically and allows retry or return when actor choices fail', async () => {
        const result = await seed();
        const failActors = vi.fn(async () => problem(503, 'unavailable'));
        interceptFinance = url => url.endsWith('/actors') ? failActors() : undefined;
        editRoute(result.key); render(page());
        const retry = await screen.findByRole('button', { name: 'Try again' });
        expect(fixture.requests.filter(r => r.method === 'GET' && r.url.endsWith(`/expenses/${result.key}`))).toHaveLength(1);
        expect(failActors).toHaveBeenCalledOnce();
        expect(screen.queryByRole('textbox', { name: /^Name/ })).not.toBeInTheDocument();
        expect(screen.queryByRole('button', { name: 'Save changes' })).not.toBeInTheDocument();
        expect(screen.getByRole('link', { name: 'Back to expense' })).toHaveAttribute('href', `/app/groups/view/expenses/detail?id=${GROUP}&expenseKey=${result.key}`);
        interceptFinance = undefined;
        await userEvent.setup().click(retry);
        expect(await screen.findByRole('textbox', { name: /^Name/ })).toHaveValue('Dinner');
        expect(fixture.requests.filter(r => r.method === 'GET' && r.url.endsWith(`/expenses/${result.key}`))).toHaveLength(2);
    });
    it('does not expose partially loaded correction data after actor admission is denied', async () => {
        const result = await seed('Private expense');
        interceptFinance = url => url.endsWith('/actors') ? Promise.resolve(problem(404, 'not_found')) : undefined;
        groups.respond('GET', groupPath(), json(200, roster()));
        editRoute(result.key); render(page());
        expect(await screen.findByText('The requested financial information does not exist or you do not have access to it.')).toBeVisible();
        expect(screen.queryByText('Private expense')).not.toBeInTheDocument();
        expect(screen.queryByRole('textbox', { name: /^Name/ })).not.toBeInTheDocument();
        expect(screen.getByRole('link', { name: 'Back to expenses' })).toHaveAttribute('href', `/app/groups/view?id=${GROUP}`);
        await waitFor(() => expect(groups.requests.filter(r => r.path === groupPath())).toHaveLength(2));
        expect(screen.getByRole('complementary', { name: 'Group information' })).toBeVisible();
    });
    it('shows the same persisted allocation sum in both steps of a metadata-only equal correction', async () => {
        const result = await api.createExpense(GROUP, { name: 'Dinner', description: null, total: new Money(BigInt(1000)), participantIds: [ALICE, BOB], split: { strategy: 'equal' } });
        const wire = await (await fixture.fetch(`http://localhost/api/finance/v1/groups/${GROUP}/expenses/${result.key}`)).json();
        wire.expense.allocations[0].amountMinor = 250;
        interceptFinance = request => request.endsWith(`/expenses/${result.key}`) ? Promise.resolve(json(200, wire)) : undefined;
        editRoute(result.key); render(page()); const user = userEvent.setup();
        await user.type(await screen.findByRole('textbox', { name: 'Note' }), 'Updated note');
        for (const heading of ['Configure split', 'Review expense']) {
            await user.click(screen.getByRole('button', { name: 'Next' }));
            expect(screen.getByRole('heading', { name: heading })).toBeVisible();
            const shares = within(screen.getByRole('list', { name: 'Allocation preview' })).getAllByRole('listitem');
            expect(within(shares[0]).getByText('€2.50')).toBeVisible();
            expect(within(shares[1]).getByText('€5.00')).toBeVisible();
            const totals = within(screen.getByRole('status', { name: 'Allocation totals' }));
            expect(totals.getByText('Total expense').parentElement).toHaveTextContent('€10.00');
            expect(totals.getByText('Allocated').parentElement).toHaveTextContent('€7.50');
            expect(totals.getByText('Remaining').parentElement).toHaveTextContent('€2.50');
        }
        expect(screen.getByRole('button', { name: 'Save changes' })).toBeEnabled();
    });
    it('retains a former participant and stored equal shares after a metadata-only correction with unrelated head advancement', async () => {
        const result = await api.createExpense(GROUP, { name: 'Legacy', description: null, total: new Money(BigInt(1)), participantIds: [ALICE, BOB], split: { strategy: 'equal' } });
        fixture.seedLegacyEqualShares(result.key, [{ participantId: ALICE, amountMinor: 0 }, { participantId: BOB, amountMinor: 1 }]);
        fixture.setActor(BOB, 'inactive'); fixture.setActor(CHARLIE, 'inactive');
        editRoute(result.key); const view = render(page()); const user = userEvent.setup();
        await user.type(await screen.findByRole('textbox', { name: 'Note' }), 'Updated description');
        expect(screen.getByRole('button', { name: /Remove .*#00000002/ })).toBeVisible();
        await user.click(screen.getByRole('button', { name: 'Next' }));
        const preview = screen.getByRole('list', { name: 'Allocation preview' });
        const shares = within(preview).getAllByRole('listitem');
        expect(within(shares[0]).getByText('€0.00')).toBeVisible();
        expect(within(shares[1]).getByText('€0.01')).toBeVisible();
        await user.click(screen.getByRole('button', { name: 'Next' }));
        await api.createExpense(GROUP, { name: 'Unrelated', description: null, total: new Money(BigInt(1)), participantIds: [ALICE], split: { strategy: 'equal' } });
        await user.click(screen.getByRole('button', { name: 'Save changes' }));
        await waitFor(() => expect(replace).toHaveBeenCalledOnce());
        expect(mutations().at(-1)?.body).toMatchObject({ expectedRevision: '0000000000000001', participantIds: [ALICE, BOB], description: 'Updated description', splitStrategy: 'equal' });
        const actual = await api.getExpense({ groupId: GROUP }, result.key);
        expect(actual.expense.allocations.map(a => [a.participantId, a.amount.amountMinor.toString()])).toEqual([[ALICE, '0'], [BOB, '1']]);
        detailRoute(result.key); view.rerender(page(true));
        expect(await screen.findByText('Expense corrected.')).toBeVisible();
        expect(screen.getByText('Updated description')).toBeVisible();
    });
    it('keeps stale draft until explicit rebase, revalidates and uses the latest entity revision', async () => {
        const result = await seed(); editRoute(result.key); render(page()); const user = userEvent.setup();
        const name = await screen.findByRole('textbox', { name: /^Name/ }); await user.clear(name); await user.type(name, 'My draft');
        await advanceCorrection(user);
        await externalCorrection(result.key, 'Their change');
        await user.click(screen.getByRole('button', { name: 'Save changes' }));
        expect(await screen.findByText(/Another change was committed/)).toBeVisible();
        expect(screen.getByRole('textbox', { name: /^Name/ })).toHaveValue('My draft');
        expect(screen.getByRole('button', { name: 'Save changes' })).toBeDisabled();
        await user.click(screen.getByRole('button', { name: 'Load current expense' }));
        expect(await screen.findByText('Their change')).toBeVisible();
        expect(screen.getByText('Originally loaded · revision 1')).toBeVisible();
        expect(screen.getByText('Current committed · revision 2')).toBeVisible();
        await user.click(screen.getByRole('button', { name: 'Rebase my draft' }));
        expect(screen.getByRole('textbox', { name: /^Name/ })).toHaveValue('My draft');
        await advanceCorrection(user); await user.click(screen.getByRole('button', { name: 'Save changes' }));
        await waitFor(() => expect(replace).toHaveBeenCalledOnce());
        expect(mutations().filter(r => r.method === 'PUT').map(r => r.body)).toEqual([expect.objectContaining({ expectedRevision: '0000000000000001', name: 'Their change' }), expect.objectContaining({ expectedRevision: '0000000000000001', name: 'My draft' }), expect.objectContaining({ expectedRevision: '0000000000000002', name: 'My draft' })]);
        expect((await api.getExpense({ groupId: GROUP }, result.key)).expense.name).toBe('My draft');
    });
    it('requires review after a lost committed correction response and supports explicit discard', async () => {
        const result = await seed(); editRoute(result.key); render(page()); const user = userEvent.setup();
        const name = await screen.findByRole('textbox', { name: /^Name/ }); await user.clear(name); await user.type(name, 'Updated');
        await advanceCorrection(user); fixture.loseNextMutationResponse = true;
        await user.click(screen.getByRole('button', { name: 'Save changes' }));
        expect(await screen.findByText(/The correction outcome is unknown/)).toBeVisible();
        await user.click(screen.getByRole('button', { name: 'Load current expense' }));
        expect(await screen.findByText('Current committed · revision 2')).toBeVisible();
        await user.click(screen.getByRole('button', { name: 'Discard draft and load current' }));
        expect(screen.getByRole('textbox', { name: /^Name/ })).toHaveValue('Updated');
        expect(screen.getByRole('heading', { name: 'Select participants' })).toBeVisible();
        expect(mutations().filter(r => r.method === 'PUT')).toHaveLength(1);
        expect(replace).not.toHaveBeenCalled();
    });
    it('aborts an abandoned correction recovery before dispatching its dependent actor read', async () => {
        const result = await seed(); editRoute(result.key); const view = render(page()); const user = await advanceCorrection();
        fixture.loseNextMutationResponse = true;
        await user.click(screen.getByRole('button', { name: 'Save changes' }));
        await screen.findByText(/The correction outcome is unknown/);
        const pending = deferred<Response>();
        const recoveryFetch = vi.fn((_url: string, _init?: RequestInit) => pending.promise);
        const actorsFetch = vi.fn();
        interceptFinance = (url, init) => {
            if (url.endsWith(`/expenses/${result.key}`)) return recoveryFetch(url, init);
            if (url.endsWith('/actors')) actorsFetch(url);
            return undefined;
        };
        await user.click(screen.getByRole('button', { name: 'Load current expense' }));
        await waitFor(() => expect(recoveryFetch).toHaveBeenCalledOnce());
        const signal = recoveryFetch.mock.calls[0][1]?.signal;
        expect(signal?.aborted).toBe(false);
        balanceRoute(); view.rerender(page());
        await screen.findByRole('list', { name: 'Group balances' });
        expect(signal?.aborted).toBe(true);
        const late = await fixture.fetch(`http://localhost/api/finance/v1/groups/${GROUP}/expenses/${result.key}`);
        await act(async () => pending.resolve(late));
        expect(actorsFetch).toHaveBeenCalledOnce(); // current Balances header, not the abandoned correction
        expect(replace).not.toHaveBeenCalled();
        expect(screen.getByRole('list', { name: 'Group balances' })).toBeVisible();
        expect(screen.queryByRole('button', { name: 'Rebase my draft' })).not.toBeInTheDocument();
        expect(mutations().filter(r => r.method === 'PUT')).toHaveLength(1);
    });
    it('revalidates retained former actors against the new preceding version on rebase', async () => {
        const result = await seed(); fixture.setActor(BOB, 'inactive'); editRoute(result.key); render(page()); const user = await advanceCorrection();
        await api.correctExpense(GROUP, result.key, { name: 'Dinner', description: null, total: new Money(BigInt(1000)), participantIds: [ALICE], split: { strategy: 'equal' }, expectedRevision: result.revision });
        await user.click(screen.getByRole('button', { name: 'Save changes' })); await screen.findByText(/Another change was committed/);
        await user.click(screen.getByRole('button', { name: 'Load current expense' }));
        await user.click(await screen.findByRole('button', { name: 'Rebase my draft' }));
        await user.click(screen.getByRole('button', { name: 'Next' }));
        expect(await screen.findByText(/Select at least one eligible participant/)).toBeVisible();
        expect(within(screen.getByRole('group', { name: 'Selected participants' })).getByText('Unavailable')).toBeVisible();
        expect(mutations().filter(r => r.method === 'PUT')).toHaveLength(2);
    });
    it('rejects direct edit for a nonpayer administrator and hides all write controls on details', async () => {
        fixture.callerId = BOB; const result = await seed(); fixture.callerId = ALICE; editRoute(result.key);
        const view = render(page()); expect(await screen.findByText('Only the original payer can correct this expense.')).toBeVisible();
        expect(screen.queryByRole('textbox', { name: /^Name/ })).not.toBeInTheDocument();
        detailRoute(result.key); view.rerender(page(true)); expect(await screen.findByRole('heading', { name: 'Dinner' })).toBeVisible();
        expect(screen.queryByRole('link', { name: 'Edit' })).not.toBeInTheDocument();
        expect(screen.queryByRole('button', { name: 'Expense actions' })).not.toBeInTheDocument();
    });
    it.each(['inactive', 'closed', 'archived'] as const)('does not expose a correction form when %s', async state => {
        const result = await seed(); if (state === 'inactive') fixture.setActor(ALICE, 'inactive'); else fixture.setState(state);
        editRoute(result.key); render(page());
        expect(await screen.findByText(state === 'inactive' ? /financial actor is inactive/ : /Expenses are read-only in this financial group/)).toBeVisible();
        expect(screen.queryByRole('textbox', { name: /^Name/ })).not.toBeInTheDocument();
    });
    it('clears protected draft and committed versions after admission denial', async () => {
        const result = await seed(); editRoute(result.key); render(page()); const user = await advanceCorrection();
        fixture.denied = true; groups.respond('GET', groupPath(), json(200, roster()));
        await user.click(screen.getByRole('button', { name: 'Save changes' }));
        expect(await screen.findByRole('heading', { name: 'Financial access unavailable' })).toBeVisible();
        expect(screen.queryByRole('textbox', { name: /^Name/ })).not.toBeInTheDocument();
    });
});

describe('P4.4 expense removal', () => {
    it('cancels without writing, confirms once and reloads the ledger without resurrecting the key', async () => {
        const result = await seed(); detailRoute(result.key); const view = render(page(true)); const user = userEvent.setup();
        const dialog = await openRemoval(user); expect(within(dialog).getByText(/financial history is retained/)).toBeVisible();
        await user.click(within(dialog).getByRole('button', { name: 'Cancel' }));
        expect(mutations()).toHaveLength(1);
        const confirmed = await openRemoval(user); const button = within(confirmed).getByRole('button', { name: 'Remove expense' });
        act(() => { button.click(); button.click(); });
        await waitFor(() => expect(replace).toHaveBeenCalledOnce());
        expect(mutations().filter(r => r.method === 'DELETE')).toHaveLength(1);
        expect(mutations().at(-1)?.url).toContain('expectedRevision=0000000000000001');
        path = '/app/groups/view'; search = `id=${GROUP}`; view.rerender(page());
        expect(await screen.findByRole('heading', { name: 'No expenses yet' })).toBeVisible(); expect(screen.getByText('Expense removed.')).toBeVisible();
        expect((await api.getHistory({ groupId: GROUP })).items[0]).toMatchObject({ kind: 'delete', expense: { name: 'Dinner' } });
        detailRoute(result.key); view.rerender(page(true)); expect(await screen.findByRole('heading', { name: 'Expense not found' })).toBeVisible();
    });
    it('reloads stale removal and requires confirmation against the latest version', async () => {
        const result = await seed(); detailRoute(result.key); render(page(true)); const user = userEvent.setup();
        const dialog = await openRemoval(user); await externalCorrection(result.key, 'Revised');
        await user.click(within(dialog).getByRole('button', { name: 'Remove expense' }));
        expect(await screen.findByRole('heading', { name: 'Revised' })).toBeVisible();
        expect(screen.getByText(/Review its current version and confirm removal again/)).toBeVisible();
        expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
        expect(mutations().filter(r => r.method === 'DELETE')).toHaveLength(1);
        const second = await openRemoval(user); expect(within(second).getByText(/revision 2/)).toBeVisible();
        await user.click(within(second).getByRole('button', { name: 'Remove expense' }));
        await waitFor(() => expect(replace).toHaveBeenCalledOnce());
        expect(mutations().at(-1)?.url).toContain('expectedRevision=0000000000000002');
    });
    it('does not report success or retry automatically when a committed removal response is lost', async () => {
        const result = await seed(); detailRoute(result.key); render(page(true)); const user = userEvent.setup();
        const dialog = await openRemoval(user); fixture.loseNextMutationResponse = true;
        await user.click(within(dialog).getByRole('button', { name: 'Remove expense' }));
        expect(await screen.findByRole('heading', { name: 'Expense not found' })).toBeVisible();
        expect(screen.getByText(/removal outcome is unknown/)).toBeVisible(); expect(replace).not.toHaveBeenCalled();
        expect(mutations().filter(r => r.method === 'DELETE')).toHaveLength(1);
    });
});

it('treats a rebased unchanged draft as dirty relative to the newly accepted server version', async () => {
    const result = await seed(); editRoute(result.key); render(page()); const user = await advanceCorrection();
    await externalCorrection(result.key, 'Their change');
    await user.click(screen.getByRole('button', { name: 'Save changes' })); await screen.findByText(/Another change was committed/);
    await user.click(screen.getByRole('button', { name: 'Load current expense' })); await user.click(await screen.findByRole('button', { name: 'Rebase my draft' }));
    const confirm = vi.spyOn(window, 'confirm').mockReturnValue(false);
    await user.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(confirm).toHaveBeenCalledOnce(); expect(replace).not.toHaveBeenCalled();
});

it('fails closed after a removal payer denial even when the displayed payer is unchanged', async () => {
    const result = await seed(); detailRoute(result.key); render(page(true)); const user = userEvent.setup();
    const dialog = await openRemoval(user); fixture.callerId = BOB;
    await user.click(within(dialog).getByRole('button', { name: 'Remove expense' }));
    expect(await screen.findByText('Only the original payer can remove this expense.')).toBeVisible();
    expect(await screen.findByRole('heading', { name: 'Dinner' })).toBeVisible();
    expect(screen.queryByRole('button', { name: 'Expense actions' })).not.toBeInTheDocument();
    expect(replace).not.toHaveBeenCalled();
});

it('does not navigate on a correction response that settles after the expense route changes', async () => {
    const result = await seed(); const second = await seed('Museum'); editRoute(result.key); const view = render(page()); const user = await advanceCorrection();
    const pending = deferred<Response>(); hold = pending.promise;
    await user.click(screen.getByRole('button', { name: 'Save changes' }));
    hold = undefined; detailRoute(second.key); view.rerender(page(true));
    expect(await screen.findByRole('heading', { name: 'Museum' })).toBeVisible();
    await act(async () => pending.resolve(json(200, { groupId: GROUP, key: result.key, revision: '0000000000000003' })));
    expect(replace).not.toHaveBeenCalled(); expect(screen.getByRole('heading', { name: 'Museum' })).toBeVisible();
});

it('renders an authoritative post-correction projection without an acknowledgment watermark', async () => {
    const result = await seed(); editRoute(result.key); const view = render(page()); const user = await advanceCorrection();
    await user.click(screen.getByRole('button', { name: 'Save changes' })); await waitFor(() => expect(replace).toHaveBeenCalledOnce());
    hold = Promise.resolve(await fixture.fetch(`http://localhost/api/finance/v1/groups/${GROUP}/expenses/${result.key}?maxRevision=0000000000000001`));
    detailRoute(result.key); view.rerender(page(true));
    expect(await screen.findByRole('heading', { name: 'Dinner' })).toBeVisible();
    expect(screen.getByText('Expense corrected.')).toBeVisible();
    expect(screen.getByText('Expense version: revision 1')).toBeVisible();
    const provenance = screen.getByText('Last modified by').parentElement!;
    expect(provenance.querySelector('[data-identity-reference]')).toBeVisible();
    expect(provenance.querySelector('.mantine-Avatar-root')).toBeNull();
    expect(replace).toHaveBeenCalledOnce();
});

it('renders the authoritative ledger without a retained removal predicate', async () => {
    const result = await seed(); detailRoute(result.key); const view = render(page(true)); const user = userEvent.setup(); const dialog = await openRemoval(user);
    await user.click(within(dialog).getByRole('button', { name: 'Remove expense' })); await waitFor(() => expect(replace).toHaveBeenCalledOnce());
    const previous = await fixture.fetch(`http://localhost/api/finance/v1/groups/${GROUP}/expenses?maxRevision=0000000000000001`);
    hold = Promise.resolve(previous); path = '/app/groups/view'; search = `id=${GROUP}`; view.rerender(page());
    expect(await screen.findByRole('list', { name: 'Expenses' })).toBeVisible();
    expect(screen.getByText('Dinner')).toBeVisible();
    expect(screen.getByText('Expense removed.')).toBeVisible();
    expect(replace).toHaveBeenCalledOnce();
});

it('handles an expense removed after a successful correction as ordinary not-found', async () => {
    const result = await seed(); editRoute(result.key); const view = render(page()); const user = await advanceCorrection();
    await user.click(screen.getByRole('button', { name: 'Save changes' })); await waitFor(() => expect(replace).toHaveBeenCalledOnce());
    const current = await api.getExpense({ groupId: GROUP }, result.key);
    await api.removeExpense(GROUP, result.key, current.expense.change.revision);
    detailRoute(result.key); view.rerender(page(true));
    expect(await screen.findByRole('heading', { name: 'Expense not found' })).toBeVisible();
    expect(screen.getByText('Expense corrected.')).toBeVisible();
    expect(replace).toHaveBeenCalledOnce();
});

it('discards command feedback when navigation abandons the intended destination', async () => {
    const result = await seed(); editRoute(result.key); const view = render(page()); const user = await advanceCorrection();
    await user.click(screen.getByRole('button', { name: 'Save changes' })); await waitFor(() => expect(replace).toHaveBeenCalledOnce());
    balanceRoute(); view.rerender(page()); await screen.findByRole('list', { name: 'Group balances' });
    expect(screen.queryByText('Expense corrected.')).not.toBeInTheDocument();
    detailRoute(result.key); view.rerender(page(true)); await screen.findByRole('heading', { name: 'Dinner' });
    expect(screen.queryByText('Expense corrected.')).not.toBeInTheDocument();
});

it.each([
    ['Edit details', 'Edit details', 'Cancel'],
    ['Manage invitation links', 'Invitation links', 'Back to overview'],
])('discards command feedback when %s replaces the center view without navigation', async (action, heading, returnAction) => {
    const result = await seed(); detailRoute(result.key); const view = render(page(true)); const user = userEvent.setup(); const dialog = await openRemoval(user);
    await user.click(within(dialog).getByRole('button', { name: 'Remove expense' })); await waitFor(() => expect(replace).toHaveBeenCalledOnce());
    path = '/app/groups/view'; search = `id=${GROUP}`; view.rerender(page());
    expect(await screen.findByRole('heading', { name: 'No expenses yet' })).toBeVisible();
    expect(screen.getByText('Expense removed.')).toBeVisible();
    groups.respond('GET', `/api/groups/v1/groups/${GROUP}/invitations`, json(200, { items: [] }));
    groups.respond('GET', groupPath(), json(200, roster()));
    await user.click(screen.getByRole('button', { name: action }));
    expect(await screen.findByRole('heading', { name: heading })).toBeVisible();
    expect(screen.queryByText('Expense removed.')).not.toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: returnAction }));
    expect(await screen.findByRole('heading', { name: 'No expenses yet' })).toBeVisible();
    expect(screen.queryByText('Expense removed.')).not.toBeInTheDocument();
    expect(replace).toHaveBeenCalledOnce();
});

function balanceRoute(id = GROUP) { path = '/app/groups/view/balances'; search = `id=${id}`; }
function historyRoute(id = GROUP) { path = '/app/groups/view/history'; search = `id=${id}`; }
async function attributedExpense(payer: string, participant: string, amount: bigint, groupId = GROUP) {
    fixture.callerId = payer;
    try {
        return await api.createExpense(groupId, { name: 'Shared costs', description: null, total: new Money(amount), participantIds: [participant], split: { strategy: 'equal' } });
    } finally { fixture.callerId = ALICE; }
}
const personalBalance = () => within(screen.getByRole('region', { name: 'Your net balance' }));
const totalExpenses = () => within(screen.getByRole('region', { name: 'Total group expenses' }));
const remainingBalance = () => within(screen.getByRole('region', { name: 'Remaining to settle' }));

describe('P4.4 group balances and financial history', () => {
    it('shows net positions, remaining and total, not bilateral debts, including a former actor', async () => {
        await attributedExpense(ALICE, BOB, BigInt(5000)); await attributedExpense(CHARLIE, ALICE, BigInt(4000));
        fixture.setActor(CHARLIE, 'inactive'); balanceRoute(); const { container } = render(page());
        const list = await screen.findByRole('list', { name: 'Group balances' });
        expect(personalBalance().getByText('+€10.00')).toBeVisible();
        expect(totalExpenses().getByText('€90.00')).toBeVisible();
        expect(remainingBalance().getByText('€50.00')).toBeVisible();
        const rows = within(list).getAllByRole('listitem');
        expect(within(rows[0]).getByText('+€10.00')).toBeVisible();
        expect(within(rows[1]).getByText('-€50.00')).toBeVisible();
        expect(within(rows[2]).getByText('+€40.00')).toBeVisible();
        expect(within(rows[2]).getByText('Left')).toBeVisible();
        expect(screen.getByText('Net positions within the group, not amounts payable to particular participants.')).toBeVisible();
        expect(screen.queryByText('Suggested settlements')).not.toBeInTheDocument();
        const nav = within(screen.getByRole('navigation', { name: 'Group financial sections' }));
        expect(nav.getByRole('link', { name: 'Balances' })).toHaveAttribute('aria-current', 'page');
        expect(nav.getByRole('link', { name: 'History' })).toHaveAttribute('href', `/app/groups/view/history?id=${GROUP}`);
        expect((await axe.run(container, { rules: { 'color-contrast': { enabled: false } } })).violations).toEqual([]);
    });
    it('distinguishes all-zero balances, empty history and an absent financial caller', async () => {
        balanceRoute(); const view = render(page());
        const list = await screen.findByRole('list', { name: 'Group balances' });
        expect(personalBalance().getByText('€0.00')).toBeVisible();
        expect(within(list).getAllByText('Settled')).toHaveLength(3);
        expect(list.querySelectorAll('[aria-hidden="true"] [style*="width:"]')).toHaveLength(0);
        historyRoute(); view.rerender(page()); expect(await screen.findByRole('heading', { name: 'No financial changes yet' })).toBeVisible();
        fixture.setActor(ALICE, null); balanceRoute(); view.rerender(page());
        expect(await screen.findByText(/Your financial actor is not yet available/)).toBeVisible();
        expect(personalBalance().queryByText('€0.00')).not.toBeInTheDocument();
        expect(within(screen.getByRole('list', { name: 'Group balances' })).getAllByText('Settled')).toHaveLength(2);
    });
    it('renders exact aggregates exceeding int8 and a bounded graph without floating point amounts', async () => {
        hold = Promise.resolve(json(200, { groupId: GROUP, revision: '0000000000000002', state: 'open',
            totalExpenses: { amountMinor: '18446744073709551614' }, remaining: { amountMinor: '18446744073709551614' }, items: [
                { userId: ALICE, status: 'active', balance: { amountMinor: '18446744073709551614' } },
                { userId: BOB, status: 'active', balance: { amountMinor: '-18446744073709551614' } },
            ] }));
        balanceRoute(); render(page()); const list = await screen.findByRole('list', { name: 'Group balances' });
        const amount = '€184,467,440,737,095,516.14';
        expect(personalBalance().getByText('+' + amount)).toBeVisible();
        expect(totalExpenses().getByText(amount)).toBeVisible(); expect(remainingBalance().getByText(amount)).toBeVisible();
        expect(within(list).getByText('-' + amount)).toBeVisible();
        expect([...list.querySelectorAll<HTMLElement>('[aria-hidden="true"] [style*="width:"]')].map(el => el.style.width)).toEqual(['100%', '100%']);
    });
    it('uses the same fixture for create, correct, remove, balances and journal with history-driven historical navigation', async () => {
        creationRoute(); const view = render(page()); const user = await fillCreation();
        await user.click(screen.getByRole('button', { name: 'Next' })); await user.click(screen.getByRole('button', { name: 'Create expense' }));
        await waitFor(() => expect(replace).toHaveBeenCalledOnce());
        const key = (await api.listExpenses({ groupId: GROUP })).items[0].key;
        balanceRoute(); view.rerender(page()); await screen.findByRole('list', { name: 'Group balances' });
        expect(personalBalance().getByText('+€6.66')).toBeVisible(); expect(remainingBalance().getByText('€6.66')).toBeVisible();
        editRoute(key); view.rerender(page()); const name = await screen.findByRole('textbox', { name: /^Name/ });
        await user.clear(name); await user.type(name, 'Lunch updated');
        const total = screen.getByRole('textbox', { name: /Total amount/ }); await user.clear(total); await user.type(total, '12.00');
        await advanceCorrection(user); await user.click(screen.getByRole('button', { name: 'Save changes' }));
        await waitFor(() => expect(replace).toHaveBeenCalledTimes(2));
        balanceRoute(); view.rerender(page()); await screen.findByRole('list', { name: 'Group balances' });
        expect(personalBalance().getByText('+€8.00')).toBeVisible(); expect(remainingBalance().getByText('€8.00')).toBeVisible();
        detailRoute(key); view.rerender(page(true)); const dialog = await openRemoval(user);
        await user.click(within(dialog).getByRole('button', { name: 'Remove expense' })); await waitFor(() => expect(replace).toHaveBeenCalledTimes(3));
        balanceRoute(); view.rerender(page()); await screen.findByRole('list', { name: 'Group balances' });
        expect(personalBalance().getByText('€0.00')).toBeVisible(); expect(totalExpenses().getByText('€0.00')).toBeVisible();
        fixture.setState('closed');
        const response = await fixture.fetch(`http://localhost/api/finance/v1/groups/${GROUP}/history`);
        const wire = await response.json(); wire.items[0].createdAt = '2026-11-27T11:00:00Z';
        hold = Promise.resolve(json(200, wire)); historyRoute(); view.rerender(page());
        const journal = await screen.findByRole('list', { name: 'Financial changes' }); const rows = within(journal).getAllByRole('listitem');
        expect(rows.map(row => within(row).getByText(/^Revision /).textContent)).toEqual(['Revision 4', 'Revision 3', 'Revision 2', 'Revision 1']);
        expect(within(rows[0]).getByText('Group state changed to closed')).toBeVisible();
        expect(rows[0].querySelector('time')).toHaveAttribute('datetime', '2026-11-27T11:00:00Z');
        expect(within(rows[1]).getByText('Lunch updated')).toBeVisible(); expect(within(rows[1]).getByText('Expense removed')).toBeVisible();
        expect(within(rows[2]).getByText('Lunch updated')).toBeVisible(); expect(within(rows[2]).getByText('Expense corrected')).toBeVisible();
        expect(within(rows[3]).getByText('Lunch')).toBeVisible(); expect(within(rows[3]).getByText('Expense created')).toBeVisible();
        expect(within(journal).getAllByRole('button', { name: /History actions for revision/ })).toHaveLength(4);
        expect(screen.queryByRole('menuitem', { name: 'View group at this revision' })).not.toBeInTheDocument();
        expect(screen.queryByRole('combobox')).not.toBeInTheDocument();
        expect(within(screen.getByRole('navigation', { name: 'Group financial sections' })).getByRole('link', { name: 'History' })).toHaveAttribute('aria-current', 'page');
        expect((await axe.run(view.container, { rules: { 'color-contrast': { enabled: false } } })).violations).toEqual([]);
    });
    it('accepts a settled net projection with nonzero historical expenses', async () => {
        await attributedExpense(ALICE, BOB, BigInt(5000));
        const response = await fixture.fetch(`http://localhost/api/finance/v1/groups/${GROUP}/balances`); const wire = await response.json();
        wire.remaining = { amountMinor: '0' }; for (const item of wire.items) item.balance = { amountMinor: '0' };
        hold = Promise.resolve(json(200, wire)); balanceRoute(); render(page());
        const list = await screen.findByRole('list', { name: 'Group balances' });
        expect(personalBalance().getByText('Your net position is settled.')).toBeVisible(); expect(totalExpenses().getByText('€50.00')).toBeVisible();
        expect(remainingBalance().getByText('€0.00')).toBeVisible(); expect(within(list).getAllByText('Settled')).toHaveLength(3);
    });
    it('rejects a malformed monetary representation, then retries authoritative data', async () => {
        await attributedExpense(ALICE, BOB, BigInt(5000));
        const response = await fixture.fetch(`http://localhost/api/finance/v1/groups/${GROUP}/balances`); const wire = await response.json(); wire.items[0].balance = { amountMinor: 1 };
        hold = Promise.resolve(json(200, wire)); balanceRoute(); render(page());
        const retry = await screen.findByRole('button', { name: 'Try again' });
        expect(screen.queryByRole('list', { name: 'Group balances' })).not.toBeInTheDocument();
        hold = undefined; await userEvent.setup().click(retry);
        await screen.findByRole('list', { name: 'Group balances' }); expect(personalBalance().getByText('+€50.00')).toBeVisible();
    });
    it('discards a delayed balance from a previous group', async () => {
        await attributedExpense(ALICE, BOB, BigInt(5000));
        const other = '30000000-0000-4000-8000-000000000099'; fixture.addGroup(other); groups.respond('GET', groupPath(other), json(200, roster(other)));
        const pending = deferred<Response>(); hold = pending.promise; balanceRoute(); const view = render(page()); await screen.findByText('Loading balances…');
        hold = undefined; balanceRoute(other); view.rerender(page()); await screen.findByRole('list', { name: 'Group balances' }); expect(personalBalance().getByText('€0.00')).toBeVisible();
        const old = await fixture.fetch(`http://localhost/api/finance/v1/groups/${GROUP}/balances`); await act(async () => pending.resolve(old));
        expect(personalBalance().getByText('€0.00')).toBeVisible(); expect(screen.queryByText('+€50.00')).not.toBeInTheDocument();
    });
    it('keeps authorized organizational information when journal access is denied', async () => {
        fixture.denied = true; groups.respond('GET', groupPath(), json(200, roster())); historyRoute(); render(page());
        expect(await screen.findByRole('heading', { name: 'Financial access unavailable' })).toBeVisible();
        await waitFor(() => expect(groups.requests.filter(r => r.path === groupPath())).toHaveLength(2));
        expect(screen.getByRole('complementary', { name: 'Group information' })).toBeInTheDocument(); expect(screen.queryByRole('list', { name: 'Financial changes' })).not.toBeInTheDocument();
    });
    it('preserves a draft on same-session credential rotation but clears it on a different authenticated lifetime', async () => {
        creationRoute(); render(page()); await fillCreation();
        await act(async () => runtime.session.accept(authenticationResponse('rotated-token')));
        expect(screen.getByRole('textbox', { name: /^Name/ })).toHaveValue('Lunch');
        groups.respond('GET', groupPath(), json(200, roster()));
        await act(async () => runtime.session.accept(authenticationResponse('other-token', undefined, SESSION_TWO)));
        await waitFor(() => expect(screen.getByRole('textbox', { name: /^Name/ })).toHaveValue(''));
        expect(mutations()).toHaveLength(0);
    });
});

describe('P5 polymorphic financial history', () => {
    it('renders exact subject payloads, tombstones and ordered lifecycle transitions through the shared timeline', async () => {
        const created = await seed();
        const wire = await (await fixture.fetch(`http://localhost/api/finance/v1/groups/${GROUP}/history`)).json();
        const metadata = { actorId: BOB, createdAt: '2026-11-29T13:00:00Z' };
        wire.revision = '0000000000000004';
        wire.items = [
            { ...metadata, revision: '0000000000000004', subject: 'group', kind: 'update', newState: 'open' },
            { ...metadata, revision: '0000000000000003', subject: 'settlement', kind: 'delete', settlement: { key: created.key, senderId: CHARLIE, recipientId: ALICE, amountMinor: 725 } },
            { ...metadata, revision: '0000000000000002', subject: 'group', kind: 'update', newState: 'closed' },
            ...wire.items,
        ];
        hold = Promise.resolve(json(200, wire)); historyRoute(); render(page());
        const journal = await screen.findByRole('list', { name: 'Financial changes' });
        const rows = within(journal).getAllByRole('listitem');
        expect(rows[0]).toHaveTextContent('changed the financial group state from Closed to Open.');
        expect(within(rows[1]).getByText('Settlement removed')).toBeVisible();
        expect(within(rows[1]).getByText('€7.25')).toBeVisible();
        await waitFor(() => expect(rows[1]).toHaveTextContent('Member 00000002 removed the reported settlement from Member 00000003 to Member 00000001 (You).'));
        expect(rows[3]).toHaveTextContent('Member 00000001 (You) created an expense for “Dinner” that was paid by Member 00000001 (You).');
        const profileReads = groups.profileRequests.length;
        await userEvent.setup().hover(within(rows[1]).getByText('Member 00000003').parentElement!);
        expect(within(await screen.findByRole('tooltip')).getByText(CHARLIE)).toBeVisible();
        expect(groups.profileRequests).toHaveLength(profileReads);
        expect(within(rows[1]).queryByText('Removed from effective state at this revision.')).not.toBeInTheDocument();
        expect(rows[2]).toHaveTextContent('changed the financial group state from Open to Closed.');
        expect(within(rows[3]).getByText('Dinner')).toBeVisible();
        expect(within(rows[3]).getByText('€10.00')).toBeVisible();
    });
});

describe('P5 historical workspace', () => {
    const bound = (revision: string) => `&maxRevision=${revision.padStart(16, '0')}`;
    it('uses the journal as revision selector and preserves the bound across section and detail links', async () => {
        const first = await seed();
        await externalCorrection(first.key, 'Corrected dinner');
        historyRoute(); const view = render(page());
        const journal = await screen.findByRole('list', { name: 'Financial changes' });
        const created = within(journal).getAllByRole('listitem')[1];
        const user = userEvent.setup();
        await user.click(within(created).getByRole('button', { name: 'History actions for revision 1' }));
        const href = screen.getByRole('menuitem', { name: 'View group at this revision' }).getAttribute('href')!;
        await user.keyboard('{Escape}');
        expect(href).toBe(`/app/groups/view/history?id=${GROUP}&focusRevision=0000000000000001${bound('1')}`);
        search = href.split('?')[1]; view.rerender(page());
        const focused = await screen.findByText('Revision 1');
        expect(focused.closest('[tabindex="-1"]')).toHaveFocus();
        const banner = screen.getByText('Viewing historical data').closest<HTMLElement>('.mantine-Alert-root')!;
        expect(banner.style.backgroundColor).toBe('var(--sw-notice-surface)');
        expect(banner.querySelector('.mantine-Alert-label time')).toHaveAttribute('dateTime');
        expect(within(banner).getByText(/financial state at revision 1, when the group was open.*read-only/i)).toBeVisible();
        for (const name of ['Back to current', 'Show in history']) {
            expect(within(banner).getByRole('link', { name })).toHaveAttribute('data-variant', 'default');
        }
        expect(screen.queryByText('Corrected dinner')).not.toBeInTheDocument();
        const historyCalls = fixture.requests.filter(r => r.url.endsWith(`/history?maxRevision=0000000000000001`));
        expect(historyCalls).toHaveLength(1);
        const nav = within(screen.getByRole('navigation', { name: 'Group financial sections' }));
        expect(nav.getByRole('link', { name: 'Balances' })).toHaveAttribute('href', `/app/groups/view/balances?id=${GROUP}${bound('1')}`);
        path = '/app/groups/view'; search = `id=${GROUP}${bound('1')}`; view.rerender(page());
        const rows = await screen.findByRole('list', { name: 'Expenses' });
        expect(within(rows).getByRole('link')).toHaveAttribute('href', `/app/groups/view/expenses/detail?id=${GROUP}&expenseKey=${first.key}${bound('1')}`);
        expect(screen.queryByRole('link', { name: 'Add expense' })).not.toBeInTheDocument();
        expect(screen.queryByText('Read-only financial view')).not.toBeInTheDocument();
        detailRoute(first.key); search += bound('1'); view.rerender(page(true));
        expect(await screen.findByRole('heading', { name: 'Dinner' })).toBeVisible();
        expect(await screen.findByRole('list', { name: 'Financial changes' })).toBeVisible();
        expect(screen.queryByRole('button', { name: 'Expense actions' })).not.toBeInTheDocument();
        expect(screen.getByRole('link', { name: 'Back to expenses' })).toHaveAttribute('href', `/app/groups/view?id=${GROUP}${bound('1')}`);
        expect(screen.getByRole('link', { name: 'Back to current' })).toHaveAttribute('href', `/app/groups/view/expenses/detail?id=${GROUP}&expenseKey=${first.key}`);
        detailRoute(first.key); view.rerender(page(true));
        expect(await screen.findByRole('heading', { name: 'Corrected dinner' })).toBeVisible();
        expect(screen.queryByText('Viewing historical data')).not.toBeInTheDocument();
    });
    it('keeps entity history aligned with a detail snapshot and exposes removed identities independently', async () => {
        const first = await seed(); await seed('Museum');
        const detail = await fixture.fetch(`http://localhost/api/finance/v1/groups/${GROUP}/expenses/${first.key}?maxRevision=0000000000000002`);
        await externalCorrection(first.key, 'Corrected dinner');
        interceptFinance = url => url.endsWith(`/expenses/${first.key}`) ? Promise.resolve(detail) : undefined;
        detailRoute(first.key); const view = render(page(true));
        expect(await screen.findByRole('heading', { name: 'Dinner' })).toBeVisible();
        const list = await screen.findByRole('list', { name: 'Financial changes' });
        expect(within(list).getAllByRole('listitem')).toHaveLength(1);
        expect(fixture.requests.some(r => r.url.endsWith(`/expenses/${first.key}/history?maxRevision=0000000000000002`))).toBe(true);
        interceptFinance = undefined;
        const latest = await api.getExpense({ groupId: GROUP }, first.key);
        await api.removeExpense(GROUP, first.key, latest.expense.change.revision);
        historyRoute(); search += `&expenseKey=${first.key}`; view.rerender(page());
        const removedHistory = await screen.findByRole('list', { name: 'Financial changes' });
        expect(within(removedHistory).getByText('Expense removed')).toBeVisible();
        expect(within(removedHistory).getAllByRole('listitem')).toHaveLength(3);
        expect(within(removedHistory).queryByText('Museum')).not.toBeInTheDocument();
        search += bound('0'); view.rerender(page());
        expect(await screen.findByRole('heading', { name: 'Expense not found' })).toBeVisible();
    });
    it.each(['', '1', 'FFFFFFFFFFFFFFFF', '8000000000000000', '0000000000000000&maxRevision=0000000000000000'])('rejects malformed or repeated bounds without a financial read (%s)', async value => {
        search += `&maxRevision=${value}`; render(page());
        expect(await screen.findByRole('heading', { name: 'Invalid financial revision' })).toBeVisible();
        expect(fixture.requests).toHaveLength(0);
    });
    it('treats explicit head and revision zero as historical, including direct command routes', async () => {
        const first = await seed();
        creationRoute(); search += bound('1'); const view = render(page());
        expect(await screen.findByText('Viewing historical data')).toBeVisible();
        expect(screen.queryByRole('textbox', { name: /^Name/ })).not.toBeInTheDocument();
        expect(fixture.requests.filter(r => r.url.includes('/actors'))).toHaveLength(0);
        editRoute(first.key); search += bound('1'); view.rerender(page());
        expect(screen.queryByRole('button', { name: 'Save changes' })).not.toBeInTheDocument();
        historyRoute(); search += bound('0') + '&focusRevision=0000000000000000'; view.rerender(page());
        const initial = await screen.findByRole('link', { name: 'Initial financial state' });
        await waitFor(() => expect(initial).toHaveFocus());
        expect(initial).toHaveAttribute('href', `/app/groups/view/history?id=${GROUP}&focusRevision=0000000000000000${bound('0')}`);
        expect(screen.queryByRole('link', { name: 'View group at initial revision' })).not.toBeInTheDocument();
        expect(screen.queryByText('Revision date unavailable.')).not.toBeInTheDocument();
        expect(fixture.requests.filter(r => r.method !== 'GET')).toHaveLength(1); // only the seeded expense
    });
    it('does not expose current state for a future revision and leaves the bound visible', async () => {
        search += bound('2'); render(page());
        expect(await screen.findByRole('heading', { name: 'Invalid financial revision' })).toBeVisible();
        expect(screen.getByText('Viewing historical data')).toBeVisible();
        expect(screen.queryByRole('link', { name: 'Add expense' })).not.toBeInTheDocument();
        expect(fixture.requests.every(r => r.url.includes('maxRevision=0000000000000002'))).toBe(true);
    });
    it('clears protected detail if the associated history read is denied', async () => {
        const first = await seed();
        groups.respond('GET', groupPath(), json(200, roster()));
        interceptFinance = url => url.includes('/history') ? Promise.resolve(problem(404, 'group_not_found')) : undefined;
        detailRoute(first.key); render(page(true));
        expect(await screen.findByRole('heading', { name: 'Financial access unavailable' })).toBeVisible();
        expect(screen.queryByRole('heading', { name: 'Dinner' })).not.toBeInTheDocument();
        expect(screen.getByRole('complementary', { name: 'Group information' })).toBeVisible();
    });
});

it('rejects conflicting history selectors and duplicate detail identities before dispatch', async () => {
    historyRoute(); search += `&expenseKey=${ALICE}&settlementKey=${BOB}&maxRevision=0000000000000000`;
    const view = render(page()); expect(await screen.findByText('Invalid history selection')).toBeVisible();
    expect(fixture.requests).toHaveLength(0);
    detailRoute(ALICE); search += `&expenseKey=${BOB}`; view.rerender(page(true));
    expect(await screen.findByRole('heading', { name: 'Expense not found' })).toBeVisible();
    expect(fixture.requests).toHaveLength(0);
});

it('suppresses an earlier bounded response and shares metadata across a same-bound history focus change', async () => {
    const first = await seed(); await externalCorrection(first.key, 'Corrected dinner');
    const initial = await fixture.fetch(`http://localhost/api/finance/v1/groups/${GROUP}/expenses?maxRevision=0000000000000001`);
    const pending = deferred<Response>();
    interceptFinance = url => url.endsWith('/expenses?maxRevision=0000000000000001') ? pending.promise : undefined;
    search += '&maxRevision=0000000000000001'; const view = render(page());
    expect(await screen.findByText('Viewing historical data')).toBeVisible();
    search = `id=${GROUP}&maxRevision=0000000000000002`; view.rerender(page());
    expect(await screen.findByText('Corrected dinner')).toBeVisible();
    await act(async () => pending.resolve(initial));
    expect(screen.getByText('Corrected dinner')).toBeVisible();
    expect(screen.queryByText('Dinner')).not.toBeInTheDocument();
    historyRoute(); search += '&maxRevision=0000000000000002'; view.rerender(page());
    const list = await screen.findByRole('list', { name: 'Financial changes' });
    const calls = fixture.requests.filter(r => r.url.endsWith('/history?maxRevision=0000000000000002')).length;
    search += '&focusRevision=0000000000000002'; view.rerender(page());
    expect(within(list).getByText('Revision 2').closest('[tabindex="-1"]')).toHaveFocus();
    await userEvent.setup().click(screen.getByRole('link', { name: 'Show in history' }));
    expect(within(list).getByText('Revision 2').closest('[tabindex="-1"]')).toHaveFocus();
    expect(fixture.requests.filter(r => r.url.endsWith('/history?maxRevision=0000000000000002'))).toHaveLength(calls);
});

describe('P5 financial lifecycle', () => {
    async function confirmTransition(user: ReturnType<typeof userEvent.setup>, name: string) {
        await user.click(await screen.findByRole('button', { name: 'Financial lifecycle actions' }));
        await user.click(await screen.findByRole('menuitem', { name }));
        return screen.findByRole('dialog', { name: `${name}?` });
    }
    it('closes, reopens and archives an empty group, refreshing the active projection', async () => {
        render(page()); const user = userEvent.setup();
        let dialog = await confirmTransition(user, 'Close financial group');
        expect(dialog).toHaveTextContent('Expected financial revision: 0');
        await user.click(within(dialog).getByRole('button', { name: 'Close financial group' }));
        expect(await screen.findByText('Financial group closed.')).toBeVisible();
        await waitFor(() => expect(screen.queryByRole('link', { name: 'Add expense' })).not.toBeInTheDocument());
        dialog = await confirmTransition(user, 'Reopen financial group');
        await user.click(within(dialog).getByRole('button', { name: 'Reopen financial group' }));
        expect(await screen.findByText('Financial group reopened.')).toBeVisible();
        expect(await screen.findByRole('link', { name: 'Add expense' })).toBeVisible();
        dialog = await confirmTransition(user, 'Archive financial group');
        expect(dialog).toHaveTextContent('Archiving is permanent.');
        expect(dialog).toHaveTextContent('Observed remaining to settle: €0.00');
        await user.click(within(dialog).getByRole('button', { name: 'Archive financial group' }));
        expect(await screen.findByText('Financial group archived.')).toBeVisible();
        expect(await screen.findByText('Archived', { exact: true })).toBeVisible();
        expect(screen.queryByRole('button', { name: 'Financial lifecycle actions' })).not.toBeInTheDocument();
        expect(fixture.requests.filter(r => r.url.endsWith('/transitions')).map(r => r.body)).toEqual([
            { newState: 'closed', expectedRevision: '0000000000000000' },
            { newState: 'open', expectedRevision: '0000000000000001' },
            { newState: 'archived', expectedRevision: '0000000000000002' },
        ]);
    });
    it.each(['inactive', null] as const)('does not offer lifecycle actions for actor %s', async status => {
        fixture.setActor(ALICE, status); render(page());
        expect(await screen.findByText('Open', { exact: true })).toBeVisible();
        expect(screen.queryByRole('button', { name: 'Financial lifecycle actions' })).not.toBeInTheDocument();
    });
    it('does not offer lifecycle actions to a nonadministrator', async () => {
        groups = scriptedClient(true, true); groups.respond('GET', groupPath(), json(200, roster(GROUP, 'member')));
        render(page()); expect(await screen.findByText('Open', { exact: true })).toBeVisible();
        expect(screen.queryByRole('button', { name: 'Financial lifecycle actions' })).not.toBeInTheDocument();
    });
    it('does not offer lifecycle actions in historical mode at the explicit head', async () => {
        search += '&maxRevision=0000000000000000'; render(page());
        expect(await screen.findByText(/viewing the initial financial state \(revision 0\)/i)).toBeVisible();
        expect(screen.queryByRole('button', { name: 'Financial lifecycle actions' })).not.toBeInTheDocument();
        expect(fixture.requests.filter(r => r.url.endsWith('/actors'))).toHaveLength(0);
    });
    it('uses the reviewed head, reports a conflict and never automatically resubmits', async () => {
        render(page()); const user = userEvent.setup(); const dialog = await confirmTransition(user, 'Close financial group');
        await seed(); await user.click(within(dialog).getByRole('button', { name: 'Close financial group' }));
        expect(await screen.findByText(/financial group changed. Review/)).toBeVisible();
        expect(await screen.findByRole('link', { name: /Dinner/ })).toBeVisible();
        expect(fixture.requests.filter(r => r.url.endsWith('/transitions'))).toHaveLength(1);
        expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    });
    it('shows an unsettled archive rejection with a link to balances', async () => {
        await api.createExpense(GROUP, { name: 'Outstanding', description: null, total: new Money(BigInt(1000)), participantIds: [BOB], split: { strategy: 'equal' } });
        fixture.setActor(BOB, 'inactive'); render(page()); const user = userEvent.setup(); const dialog = await confirmTransition(user, 'Archive financial group');
        expect(dialog).toHaveTextContent('Observed remaining to settle: €10.00');
        await user.click(within(dialog).getByRole('button', { name: 'Archive financial group' }));
        expect(await screen.findByText(/cannot be archived while balances remain unsettled/)).toBeVisible();
        expect(screen.getByRole('link', { name: 'View balances' })).toHaveAttribute('href', `/app/groups/view/balances?id=${GROUP}`);
    });
    it('distinguishes fresh authority unavailability from permission denial', async () => {
        fixture.authorityUnavailable = true; render(page()); const user = userEvent.setup(); const dialog = await confirmTransition(user, 'Archive financial group');
        await user.click(within(dialog).getByRole('button', { name: 'Archive financial group' }));
        expect(await screen.findByText(/Current administrator authority could not be verified/)).toBeVisible();
        expect(await screen.findByRole('button', { name: 'Financial lifecycle actions' })).toBeVisible();
    });
    it('reconciles an uncertain committed transition without replay', async () => {
        fixture.loseNextMutationResponse = true; render(page()); const user = userEvent.setup(); const dialog = await confirmTransition(user, 'Close financial group');
        await user.click(within(dialog).getByRole('button', { name: 'Close financial group' }));
        expect(await screen.findByText(/transition outcome is unknown/)).toBeVisible();
        expect(await screen.findByText('Closed', { exact: true })).toBeVisible();
        expect(fixture.requests.filter(r => r.url.endsWith('/transitions'))).toHaveLength(1);
    });
    it('treats a malformed successful acknowledgment as uncertain and never replays', async () => {
        render(page()); const user = userEvent.setup(); const dialog = await confirmTransition(user, 'Close financial group');
        const post = vi.fn(async () => json(200, { groupId: GROUP, state: 'closed', revision: '0000000000000002' }));
        interceptFinance = (url, init) => url.endsWith('/transitions') && init?.method === 'POST' ? post() : undefined;
        await user.click(within(dialog).getByRole('button', { name: 'Close financial group' }));
        expect(await screen.findByText(/transition outcome is unknown/)).toBeVisible();
        expect(await screen.findByText('Open', { exact: true })).toBeVisible();
        expect(post).toHaveBeenCalledOnce();
    });
    it('suppresses transition controls after a terminal authorization rejection', async () => {
        fixture.administrator = false; groups.respond('GET', groupPath(), json(200, roster())); render(page());
        const user = userEvent.setup(); const dialog = await confirmTransition(user, 'Close financial group');
        await user.click(within(dialog).getByRole('button', { name: 'Close financial group' }));
        expect(await screen.findByText('You no longer have permission for this transition.')).toBeVisible();
        await waitFor(() => expect(groups.requests.filter(r => r.path === groupPath())).toHaveLength(2));
        expect(screen.queryByRole('button', { name: 'Financial lifecycle actions' })).not.toBeInTheDocument();
        expect(fixture.requests.filter(r => r.url.endsWith('/transitions'))).toHaveLength(1);
    });
    it('cancels confirmation without a mutation and restores focus', async () => {
        render(page()); const user = userEvent.setup(); const dialog = await confirmTransition(user, 'Archive financial group');
        await user.click(within(dialog).getByRole('button', { name: 'Cancel' }));
        expect(fixture.requests.filter(r => r.url.endsWith('/transitions'))).toHaveLength(0);
        expect(await screen.findByRole('button', { name: 'Financial lifecycle actions' })).toHaveFocus();
    });
});

function settlementRoute(suffix = '', key?: string) {
    path = `/app/groups/view/settlements${suffix}`;
    search = `id=${GROUP}${key ? `&settlementKey=${key}` : ''}`;
}
async function seedTransfer() { return api.createSettlement(GROUP, { senderId: BOB, recipientId: ALICE, amount: new Money(BigInt(500)) }); }

describe('P5.4 Settlement workspace', () => {
    it('records a transfer from a former member in a closed group and renders provenance and entity history', async () => {
        fixture.setState('closed'); fixture.setActor(BOB, 'inactive');
        settlementRoute('/new'); const view = render(page()); const user = userEvent.setup();
        await user.click(await screen.findByRole('radio', { name: 'I received money' }));
        await user.click(screen.getByRole('combobox', { name: 'Sender' }));
        await user.click(await screen.findByRole('option', { name: /#00000002/ }));
        await user.type(screen.getByRole('textbox', { name: 'Amount (€)' }), '1,005.00');
        await user.click(screen.getByRole('button', { name: 'Record settlement' }));
        await waitFor(() => expect(replace).toHaveBeenCalledOnce());
        expect(mutations()[0].body).toEqual({ senderId: BOB, recipientId: ALICE, amountMinor: 100500 });
        const key = (await api.listSettlements({ groupId: GROUP })).items[0].key;
        settlementRoute('/detail', key); view.rerender(page());
        expect(await screen.findByRole('heading', { name: '€1,005.00' })).toBeVisible();
        for (const label of ['Reported by', 'Last modified by']) {
            const provenance = (await screen.findByText(label)).parentElement!;
            expect(provenance.querySelector('[data-identity-reference]')).toBeVisible();
            expect(provenance.querySelector('.mantine-Avatar-root')).toBeNull();
        }
        expect(screen.getByText('Settlement recorded.')).toBeVisible();
        expect(screen.getByText('Settlement recorded', { exact: true })).toBeVisible();
        expect(screen.getByRole('button', { name: 'Settlement actions' })).toBeVisible();
    });
    it('corrects only the amount and requires explicit reconciliation after a concurrent correction', async () => {
        const created = await seedTransfer(); settlementRoute('/edit', created.key); render(page()); const user = userEvent.setup();
        const input = await screen.findByRole('textbox', { name: 'Amount (€)' });
        expect(screen.queryByRole('combobox', { name: 'Sender' })).not.toBeInTheDocument();
        await user.clear(input); await user.type(input, '7.00');
        await api.correctSettlement(GROUP, created.key, { amount: new Money(BigInt(600)), expectedRevision: created.revision });
        await user.click(screen.getByRole('button', { name: 'Save correction' }));
        expect(await screen.findByText('Settlement version conflict')).toBeVisible();
        await user.click(screen.getByRole('button', { name: 'Refresh current financial state' }));
        await user.click(await screen.findByRole('button', { name: 'Rebase my draft' }));
        expect(input).toHaveValue('7.00');
        await user.click(screen.getByRole('button', { name: 'Save correction' }));
        await waitFor(() => expect(replace).toHaveBeenCalledOnce());
        expect(mutations().at(-1)?.body).toEqual({ amountMinor: 700, expectedRevision: '0000000000000002' });
    });
    it('removes a transfer with confirmation and retains its standalone history', async () => {
        const created = await seedTransfer(); settlementRoute('/detail', created.key); const view = render(page()); const user = userEvent.setup();
        await user.click(await screen.findByRole('button', { name: 'Settlement actions' }));
        await user.click(screen.getByRole('menuitem', { name: 'Remove settlement' }));
        await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Remove settlement' }));
        await waitFor(() => expect(replace).toHaveBeenCalledOnce());
        expect(mutations().at(-1)?.method).toBe('DELETE');
        settlementRoute(); view.rerender(page());
        expect(await screen.findByRole('heading', { name: 'No settlements yet' })).toBeVisible();
        historyRoute(); search += `&settlementKey=${created.key}`; view.rerender(page());
        expect(await screen.findByText('Settlement removed', { exact: true })).toBeVisible();
        expect(screen.getByText('Settlement recorded', { exact: true })).toBeVisible();
    });
    it('preserves bounded ledger links and prevents direct historical mutation forms', async () => {
        const created = await seedTransfer(); settlementRoute(); search += "&maxRevision=0000000000000001"; const view = render(page());
        const rows = await screen.findByRole('list', { name: 'Settlements' });
        expect(within(rows).getByRole('link')).toHaveAttribute('href', `/app/groups/view/settlements/detail?id=${GROUP}&settlementKey=${created.key}${"&maxRevision=0000000000000001"}`);
        expect(screen.queryByRole('link', { name: 'Add settlement' })).not.toBeInTheDocument();
        expect(screen.queryByText('Read-only financial view')).not.toBeInTheDocument();
        settlementRoute('/edit', created.key); search += "&maxRevision=0000000000000001"; view.rerender(page());
        expect(screen.queryByRole('textbox', { name: 'Amount (€)' })).not.toBeInTheDocument();
        expect(screen.getByText('Viewing historical data')).toBeVisible();
        expect(screen.queryByText('Read-only financial view')).not.toBeInTheDocument();
    });
    it('does not grant administrators a write privilege on somebody else’s transfer', async () => {
        fixture.callerId = BOB;
        const created = await api.createSettlement(GROUP, { senderId: BOB, recipientId: CHARLIE, amount: new Money(BigInt(1)) });
        fixture.callerId = ALICE;
        settlementRoute('/detail', created.key); const view = render(page());
        expect(await screen.findByRole('heading', { name: '€0.01' })).toBeVisible();
        expect(screen.queryByRole('button', { name: 'Settlement actions' })).not.toBeInTheDocument();
        settlementRoute('/edit', created.key); view.rerender(page());
        expect(await screen.findByText('Only a party to the transfer can correct this settlement.')).toBeVisible();
        expect(screen.queryByRole('textbox', { name: 'Amount (€)' })).not.toBeInTheDocument();
    });
});

describe('P5.4 Settlement boundaries and recovery', () => {
    it('makes settlement sender and recipient previews independent of the detail link', async () => {
        const created = await seedTransfer(); settlementRoute(); const { container } = render(page());
        const list = await screen.findByRole('list', { name: 'Settlements' });
        const link = within(list).getByRole('link');
        expect(link).toHaveAttribute('href', `/app/groups/view/settlements/detail?id=${GROUP}&settlementKey=${created.key}`);
        const sender = (await within(list).findByText('Member 00000002')).parentElement!;
        expect(sender.closest('a')).toBeNull();
        const user = userEvent.setup();
        await act(async () => { link.focus(); });
        await user.tab();
        expect(sender).toHaveFocus();
        expect(within(await screen.findByRole('tooltip')).getByText(BOB)).toBeVisible();
        await user.keyboard('{Escape}');
        await waitFor(() => expect(screen.queryByRole('tooltip')).not.toBeInTheDocument());
        expect(push).not.toHaveBeenCalled(); expect(replace).not.toHaveBeenCalled();
        expect((await axe.run(container, { rules: { 'color-contrast': { enabled: false } } })).violations).toEqual([]);
    });
    it('filters effective settlement rows by resolved names and exposes balance navigation', async () => {
        await seedTransfer(); await api.createSettlement(GROUP, { senderId: ALICE, recipientId: CHARLIE, amount: new Money(BigInt(700)) });
        settlementRoute(); const view = render(page()); const user = userEvent.setup();
        const ledger = await screen.findByRole('list', { name: 'Settlements' });
        await waitFor(() => expect(within(ledger).getByRole('link', { name: /Member 00000002/ })).toBeVisible());
        await user.type(screen.getByRole('textbox', { name: 'Search settlements' }), 'mEMBER 00000002');
        expect(within(ledger).getAllByRole('link')).toHaveLength(1);
        expect(within(ledger).getByRole('link')).toHaveTextContent('€5.00');
        balanceRoute(); view.rerender(page());
        expect(await screen.findByRole('link', { name: 'View settlements' })).toHaveAttribute('href', `/app/groups/view/settlements?id=${GROUP}`);
        expect(screen.getByRole('link', { name: 'Add settlement' })).toHaveAttribute('href', `/app/groups/view/settlements/new?id=${GROUP}`);
    });
    it('does not resubmit a lost creation acknowledgment until the current ledger is explicitly reviewed', async () => {
        settlementRoute('/new'); render(page()); const user = userEvent.setup();
        const amount = await screen.findByRole('textbox', { name: 'Amount (€)' });
        await user.type(amount, '9.00');
        const picker = screen.getByRole('combobox', { name: 'Recipient' });
        await user.click(picker); await user.click(await screen.findByRole('option', { name: /#00000002/ }));
        await user.click(picker); await user.keyboard('{Enter}{Escape}');
        expect(mutations()).toHaveLength(0);
        fixture.loseNextMutationResponse = true;
        await user.click(screen.getByRole('button', { name: 'Record settlement' }));
        expect(await screen.findByText('Settlement outcome unknown')).toBeVisible();
        expect(screen.getByRole('button', { name: 'Record settlement' })).toBeDisabled();
        await user.click(screen.getByRole('button', { name: 'Refresh current financial state' }));
        expect(await screen.findByRole('list', { name: 'Settlements' })).toHaveTextContent('€9.00');
        expect(mutations()).toHaveLength(1);
        await user.click(screen.getByRole('button', { name: 'I reviewed the ledger' }));
        expect(amount).toHaveValue('9.00');
        expect(screen.getByRole('button', { name: 'Record settlement' })).toBeEnabled();
        expect(mutations()).toHaveLength(1);
    });
    it('keeps the form unavailable in an archived group and validates a positive bounded amount before writing', async () => {
        settlementRoute('/new'); const view = render(page()); const user = userEvent.setup();
        await user.click(await screen.findByRole('button', { name: 'Record settlement' }));
        expect(screen.getByText(/Enter a positive amount up to/)).toBeVisible();
        expect(mutations()).toHaveLength(0);
        settlementRoute(); view.rerender(page());
        await screen.findByRole('heading', { name: 'No settlements yet' });
        fixture.setState('archived'); settlementRoute('/new'); view.rerender(page());
        expect(await screen.findByText('This financial group is archived and read-only.')).toBeVisible();
        expect(screen.queryByRole('textbox', { name: 'Amount (€)' })).not.toBeInTheDocument();
    });
});


describe('P5.4 acceptance navigation refinements', () => {
    it.each([
        ['open', '/app/groups/view'], ['closed', '/app/groups/view/balances'], ['archived', '/app/groups/view/history'],
    ] as const)('opens a %s group at its default section without overriding explicit tabs', async (state, destination) => {
        fixture.setState(state); search += '&entry=1'; const view = render(page());
        await waitFor(() => expect(replace).toHaveBeenCalledWith(`${destination}?id=${GROUP}`));
        expect(fixture.requests.filter(r => r.url.endsWith('/expenses'))).toHaveLength(0);
        // Explicit selection of Expenses must not redirect even for a Closed/Archived group.
        replace.mockClear(); search = `id=${GROUP}`; view.rerender(page());
        const nav = await screen.findByRole('navigation', { name: 'Group financial sections' });
        expect(within(nav).getAllByRole('link').map(link => link.textContent)).toEqual(['Expenses', 'Balances', 'Settlements', 'History']);
        expect(within(nav).getByRole('link', { name: 'Expenses' })).toHaveAttribute('aria-current', 'page');
        await screen.findByRole('heading', { name: 'No expenses yet' });
        expect(replace).not.toHaveBeenCalled();
    });
    it('falls back to the explicit Expense route if lifecycle discovery fails', async () => {
        search += '&entry=1'; interceptFinance = url => url.endsWith('/actors') ? Promise.resolve(problem(503, 'unavailable')) : undefined;
        render(page()); await waitFor(() => expect(replace).toHaveBeenCalledWith(`/app/groups/view?id=${GROUP}`));
        expect(fixture.requests.filter(r => r.url.endsWith('/expenses'))).toHaveLength(0);
    });
    it('selects live detail or removed-entity history using the latest change within the journal bound', async () => {
        const expense = await seed(); const settlement = await seedTransfer();
        await api.removeSettlement(GROUP, settlement.key, settlement.revision);
        historyRoute(); const view = render(page()); const user = userEvent.setup();
        await user.click(await screen.findByRole('button', { name: 'History actions for revision 2' }));
        expect(screen.getByRole('menuitem', { name: 'Show settlement history' })).toHaveAttribute('href', `/app/groups/view/history?id=${GROUP}&settlementKey=${settlement.key}`);
        expect(screen.queryByRole('menuitem', { name: 'View settlement details' })).not.toBeInTheDocument();
        await user.keyboard('{Escape}');
        await user.click(screen.getByRole('button', { name: 'History actions for revision 1' }));
        expect(screen.getByRole('menuitem', { name: 'View expense details' })).toHaveAttribute('href', `/app/groups/view/expenses/detail?id=${GROUP}&expenseKey=${expense.key}`);
        await user.keyboard('{Escape}');
        search += '&maxRevision=0000000000000002'; view.rerender(page());
        await user.click(await screen.findByRole('button', { name: 'History actions for revision 2' }));
        expect(screen.getByRole('menuitem', { name: 'View settlement details' })).toHaveAttribute('href', `/app/groups/view/settlements/detail?id=${GROUP}&settlementKey=${settlement.key}&maxRevision=0000000000000002`);
        expect(screen.queryByRole('menuitem', { name: 'Show settlement history' })).not.toBeInTheDocument();
    });
});

describe('Current financial interaction reservation', () => {
    async function openDetail(subject: 'expense' | 'settlement') {
        const result = subject === 'expense' ? await seed() : await seedTransfer();
        if (subject === 'expense') detailRoute(result.key); else settlementRoute('/detail', result.key);
        render(page(subject === 'expense'));
        const actions = await screen.findByRole('button', { name: subject === 'expense' ? 'Expense actions' : 'Settlement actions' });
        const lifecycle = await screen.findByRole('button', { name: 'Financial lifecycle actions' });
        return { result, actions, lifecycle };
    }
    it.each(['expense', 'settlement'] as const)('excludes %s removal throughout lifecycle preparation and confirmation', async subject => {
        const { actions, lifecycle } = await openDetail(subject);
        const user = userEvent.setup(); const pending = deferred<Response>();
        const prepare = vi.fn(() => pending.promise);
        interceptFinance = url => url.endsWith('/balances') ? prepare() : undefined;
        await user.click(lifecycle); await user.click(screen.getByRole('menuitem', { name: 'Archive financial group' }));
        expect(prepare).toHaveBeenCalledOnce(); expect(actions).toBeDisabled();
        await user.click(actions); expect(screen.queryByRole('menuitem', { name: `Remove ${subject}` })).not.toBeInTheDocument();
        const balance = await fixture.fetch(`http://localhost/api/finance/v1/groups/${GROUP}/balances`);
        await act(async () => pending.resolve(balance));
        const dialog = await screen.findByRole('dialog', { name: 'Archive financial group?' });
        expect(actions).toBeDisabled(); expect(screen.getAllByRole('dialog')).toHaveLength(1);
        await user.click(within(dialog).getByRole('button', { name: 'Cancel' }));
        expect(actions).toBeEnabled(); expect(mutations()).toHaveLength(1); // seed only
        // Failed preparation also reconciles without an incompatible removal.
        const failed = deferred<Response>(); interceptFinance = url => url.endsWith('/balances') ? failed.promise : undefined;
        await user.click(lifecycle); await user.click(screen.getByRole('menuitem', { name: 'Archive financial group' }));
        expect(actions).toBeDisabled();
        await act(async () => failed.resolve(problem(503, 'finance_authority_unavailable')));
        expect(await screen.findByText('Could not load the current financial state for confirmation.')).toBeVisible();
        await waitFor(() => expect(screen.getByRole('button', { name: subject === 'expense' ? 'Expense actions' : 'Settlement actions' })).toBeEnabled());
        expect(mutations()).toHaveLength(1);
    });
    it.each(['expense', 'settlement'] as const)('excludes lifecycle preparation while %s removal and recovery are active', async subject => {
        const { result, actions, lifecycle } = await openDetail(subject);
        const user = userEvent.setup(); const pending = deferred<Response>(); const recovery = deferred<Response>();
        const deletion = vi.fn(() => pending.promise); const reload = vi.fn(() => recovery.promise);
        interceptFinance = (url, init) => new URL(url, "http://localhost").pathname.endsWith(`/${subject}s/${result.key}`) ? init?.method === 'DELETE' ? deletion() : reload() : undefined;
        await user.click(actions); await user.click(screen.getByRole('menuitem', { name: `Remove ${subject}` }));
        expect(lifecycle).toBeDisabled();
        const dialog = screen.getByRole('dialog', { name: `Remove ${subject}?` });
        await user.click(within(dialog).getByRole('button', { name: `Remove ${subject}` }));
        expect(deletion).toHaveBeenCalledOnce(); expect(lifecycle).toBeDisabled();
        await user.click(lifecycle); expect(screen.queryByRole('menuitem', { name: 'Archive financial group' })).not.toBeInTheDocument();
        await act(async () => pending.resolve(problem(409, `finance_${subject}_version_conflict`)));
        await waitFor(() => expect(reload).toHaveBeenCalledOnce());
        expect(lifecycle).toBeDisabled();
        const detail = await fixture.fetch(`http://localhost/api/finance/v1/groups/${GROUP}/${subject}s/${result.key}`);
        await act(async () => recovery.resolve(detail));
        await waitFor(() => expect(lifecycle).toBeEnabled());
        expect(await screen.findByText(new RegExp(`The ${subject} changed`))).toBeVisible();
        expect(deletion).toHaveBeenCalledOnce(); expect(replace).not.toHaveBeenCalled();
    });
    it.each(['expense', 'settlement'] as const)('blocks lifecycle refresh until a committed %s removal finishes', async subject => {
        const result = subject === 'expense' ? await seed() : await seedTransfer();
        if (subject === 'expense') detailRoute(result.key); else settlementRoute('/detail', result.key);
        const header = vi.fn(async () => problem(503, 'finance_authority_unavailable'));
        interceptFinance = url => url.endsWith('/actors') ? header() : undefined;
        render(page(subject === 'expense')); const user = userEvent.setup();
        const refresh = await screen.findByRole('button', { name: 'Refresh lifecycle' });
        const response = deferred<Response>();
        const remove = vi.fn(async (url: string, init?: RequestInit) => {
            const committed = await fixture.fetch(url, init);
            expect(committed.status).toBe(200);
            return response.promise.then(() => committed);
        });
        interceptFinance = (url, init) => init?.method === 'DELETE' ? remove(url, init) : url.endsWith('/actors') ? header() : undefined;
        await user.click(await screen.findByRole('button', { name: subject === 'expense' ? 'Expense actions' : 'Settlement actions' }));
        await user.click(screen.getByRole('menuitem', { name: `Remove ${subject}` }));
        expect(refresh).toBeDisabled();
        await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: `Remove ${subject}` }));
        expect(remove).toHaveBeenCalledOnce(); await user.click(refresh);
        expect(header).toHaveBeenCalledOnce(); expect(replace).not.toHaveBeenCalled();
        await act(async () => response.resolve(new Response()));
        await waitFor(() => expect(replace).toHaveBeenCalledOnce());
        expect(mutations().filter(request => request.method === 'DELETE')).toHaveLength(1);
    });

});


describe('Consequential financial identities', () => {
    const first = '0193a5ed-7e1f-7c2a-9b3d-0000a8d291cf';
    const second = '0193a635-7e1f-7c2a-9b3d-0000a8d291cf';
    const firstSuffix = '#d7e1f7c2a9b3d0000a8d291cf';
    const secondSuffix = '#57e1f7c2a9b3d0000a8d291cf';
    function collidingActors() {
        expect(userAvatarColor(first)).toBe(userAvatarColor(second));
        fixture.setActor(BOB, null); fixture.setActor(CHARLIE, null);
        fixture.setActor(first, 'active'); fixture.setActor(second, 'active');
        groups = scriptedClient(true, true);
        const initial = roster(); groups.respond('GET', groupPath(), json(200, { ...initial, members: initial.members.map((member, index) => ({ ...member, userId: [ALICE, first, second][index] })) }));
        // Default profile fixture labels both colliding users identically.
    }
    function expectVisibleIdentifier(element: HTMLElement, suffix: string) {
        const identifier = within(element).getByText(suffix);
        expect(identifier).toBeVisible(); expect(identifier.parentElement).not.toHaveClass('mantine-VisuallyHidden-root');
    }
    it('visibly distinguishes colliding participants in pills, options, fixed allocation inputs and review', async () => {
        collidingActors(); creationRoute(); render(page()); const user = userEvent.setup();
        await user.type(await screen.findByRole('textbox', { name: /^Name/ }), 'Collision test');
        await user.type(screen.getByRole('textbox', { name: /Total amount/ }), '10.00');
        const pills = await screen.findByRole('group', { name: 'Selected participants' });
        expectVisibleIdentifier(pills, firstSuffix); expectVisibleIdentifier(pills, secondSuffix);
        await user.click(within(pills).getByRole('button', { name: new RegExp(`Remove .*${firstSuffix}`) }));
        await user.click(screen.getByRole('combobox', { name: 'Participants (2 selected)' }));
        const option = await screen.findByRole('option', { name: new RegExp(firstSuffix) });
        expectVisibleIdentifier(option, firstSuffix); await user.click(option);
        await user.click(screen.getByRole('button', { name: 'Next' }));
        const preview = screen.getByRole('list', { name: 'Allocation preview' });
        expectVisibleIdentifier(preview, firstSuffix); expectVisibleIdentifier(preview, secondSuffix);
        await chooseFixed(user);
        const firstShare = screen.getByRole('textbox', { name: new RegExp(`Share for .*${firstSuffix}`) });
        const secondShare = screen.getByRole('textbox', { name: new RegExp(`Share for .*${secondSuffix}`) });
        expectVisibleIdentifier(firstShare.closest('.mantine-Group-root')!, firstSuffix);
        expectVisibleIdentifier(secondShare.closest('.mantine-Group-root')!, secondSuffix);
        await user.type(firstShare, '7.00'); await user.type(secondShare, '3.00');
        await user.type(screen.getByRole('textbox', { name: /Share for .*#00000001/ }), '0');
        await user.click(screen.getByRole('button', { name: 'Next' }));
        const review = screen.getByRole('list', { name: 'Allocation preview' });
        expectVisibleIdentifier(review, firstSuffix); expectVisibleIdentifier(review, secondSuffix);
        await user.click(screen.getByRole('button', { name: 'Create expense' }));
        await waitFor(() => expect(replace).toHaveBeenCalledOnce());
        expect(mutations()[0].body).toMatchObject({ allocations: expect.arrayContaining([{ participantId: first, amountMinor: 700 }, { participantId: second, amountMinor: 300 }]) });
    });
    it('visibly distinguishes colliding Settlement counterparties and submits the selected UUID', async () => {
        collidingActors(); settlementRoute('/new'); render(page()); const user = userEvent.setup();
        await user.click(await screen.findByRole('combobox', { name: 'Recipient' }));
        const firstOption = await screen.findByRole('option', { name: new RegExp(firstSuffix) });
        const secondOption = screen.getByRole('option', { name: new RegExp(secondSuffix) });
        expectVisibleIdentifier(firstOption, firstSuffix); expectVisibleIdentifier(secondOption, secondSuffix);
        await user.click(secondOption);
        await user.type(screen.getByRole('textbox', { name: 'Amount (€)' }), '3.00');
        await user.click(screen.getByRole('button', { name: 'Record settlement' }));
        await waitFor(() => expect(replace).toHaveBeenCalledOnce());
        expect(mutations()[0].body).toEqual({ senderId: ALICE, recipientId: second, amountMinor: 300 });
    });
});

describe('P5.4 review recovery', () => {
    async function lostCorrection() {
        const created = await seedTransfer(); settlementRoute('/edit', created.key);
        const view = render(page()); const user = userEvent.setup();
        const input = await screen.findByRole('textbox', { name: 'Amount (€)' });
        await user.clear(input); await user.type(input, '7.00');
        fixture.loseNextMutationResponse = true;
        await user.click(screen.getByRole('button', { name: 'Save correction' }));
        expect(await screen.findByText('Settlement outcome unknown')).toBeVisible();
        return { created, view, user, input };
    }
    it('retains explicit return to current after historical journal admission denial', async () => {
        await seed(); historyRoute(); search += '&maxRevision=0000000000000001&focusRevision=0000000000000001';
        groups.respond('GET', groupPath(), json(200, roster())); fixture.denied = true;
        const view = render(page());
        expect(await screen.findByRole('heading', { name: 'Financial access unavailable' })).toBeVisible();
        await waitFor(() => expect(groups.requests.filter(r => r.path === groupPath())).toHaveLength(2));
        expect(screen.getByRole('complementary', { name: 'Group information' })).toBeInTheDocument();
        expect(screen.queryByText('Viewing historical data')).not.toBeInTheDocument();
        expect(screen.queryByRole('list', { name: 'Financial changes' })).not.toBeInTheDocument();
        const href = screen.getByRole('link', { name: 'Back to current' }).getAttribute('href')!;
        expect(href).toBe(`/app/groups/view/history?id=${GROUP}`);
        expect(fixture.requests.filter(r => r.method === 'GET').every(r => r.url.includes('maxRevision=0000000000000001'))).toBe(true);
        fixture.denied = false; const destination = new URL(href, 'http://localhost'); path = destination.pathname; search = destination.search.slice(1);
        view.rerender(page()); expect(await screen.findByRole('list', { name: 'Financial changes' })).toBeVisible();
        expect(fixture.requests.some(r => r.method === 'GET' && r.url.endsWith('/history'))).toBe(true);
    });
    it.each([false, true])('requires explicit review of a lost committed Settlement correction (discard: %s)', async discard => {
        const { created, user, input } = await lostCorrection();
        const committed = await api.getSettlement({ groupId: GROUP }, created.key);
        expect(committed.settlement.amount.toInput()).toBe('7.00');
        await api.correctSettlement(GROUP, created.key, { amount: new Money(BigInt(800)), expectedRevision: committed.settlement.change.revision });
        expect(screen.getByRole('button', { name: 'Save correction' })).toBeDisabled();
        await user.click(screen.getByRole('button', { name: 'Refresh current financial state' }));
        expect(await screen.findByText(/Original amount: €5\.00 \(revision 1\)\. Current amount: €8\.00 \(revision 3\)/)).toBeVisible();
        expect(mutations().filter(r => r.method === 'PUT')).toHaveLength(2);
        expect(replace).not.toHaveBeenCalled(); expect(screen.queryByText('Settlement corrected.')).not.toBeInTheDocument();
        await user.click(screen.getByRole('button', { name: discard ? 'Discard draft' : 'Rebase my draft' }));
        expect(input).toHaveValue(discard ? '8.00' : '7.00');
        expect(mutations().filter(r => r.method === 'PUT')).toHaveLength(2);
        if (!discard) {
            await user.click(screen.getByRole('button', { name: 'Save correction' }));
            await waitFor(() => expect(replace).toHaveBeenCalledOnce());
            expect(mutations().at(-1)?.body).toEqual({ amountMinor: 700, expectedRevision: '0000000000000003' });
        }
    });
    it('retains removed Settlement history after losing a committed removal acknowledgment', async () => {
        const created = await seedTransfer(); settlementRoute('/detail', created.key); const view = render(page()); const user = userEvent.setup();
        await user.click(await screen.findByRole('button', { name: 'Settlement actions' }));
        await user.click(screen.getByRole('menuitem', { name: 'Remove settlement' })); fixture.loseNextMutationResponse = true;
        await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Remove settlement' }));
        expect(await screen.findByRole('heading', { name: 'Settlement not found' })).toBeVisible();
        expect(screen.getByText(/removal outcome is unknown/)).toBeVisible(); expect(replace).not.toHaveBeenCalled();
        expect(mutations().filter(r => r.method === 'DELETE')).toHaveLength(1);
        const href = screen.getByRole('link', { name: 'View settlement history' }).getAttribute('href')!;
        expect(href).toBe(`/app/groups/view/history?id=${GROUP}&settlementKey=${created.key}`);
        const destination = new URL(href, 'http://localhost'); path = destination.pathname; search = destination.search.slice(1); view.rerender(page());
        expect(await screen.findByText('Settlement removed', { exact: true })).toBeVisible();
        expect(screen.getByText('Settlement recorded', { exact: true })).toBeVisible();
    });
    it('disposes the protected Settlement draft and its navigation guard on recovery denial', async () => {
        const { user } = await lostCorrection();
        groups.respond('GET', groupPath(), json(200, roster()));
        interceptFinance = url => url.endsWith('/actors') ? Promise.resolve(problem(404, 'group_not_found')) : undefined;
        await user.click(screen.getByRole('button', { name: 'Refresh current financial state' }));
        expect(await screen.findByRole('heading', { name: 'Financial access unavailable' })).toBeVisible();
        expect(screen.queryByRole('textbox', { name: 'Amount (€)' })).not.toBeInTheDocument();
        expect(screen.queryByText('Settlement outcome unknown')).not.toBeInTheDocument();
        await waitFor(() => expect(groups.requests.filter(r => r.path === groupPath())).toHaveLength(2));
        expect(screen.getByRole('complementary', { name: 'Group information' })).toBeInTheDocument();
        expect(mutations().filter(r => r.method === 'PUT')).toHaveLength(1);
        const confirm = vi.spyOn(window, 'confirm').mockReturnValue(false);
        await user.click(screen.getByRole('button', { name: 'Edit details' }));
        expect(confirm).not.toHaveBeenCalled();
        expect(screen.getByRole('heading', { name: 'Edit details' })).toBeVisible();
    });
    it('aborts an abandoned Settlement correction recovery before its dependent actor read', async () => {
        const { created, user, view } = await lostCorrection(); const pending = deferred<Response>();
        const recoveryFetch = vi.fn<(url: string, init?: RequestInit) => Promise<Response>>(() => pending.promise); const actorsFetch = vi.fn();
        interceptFinance = (url, init) => {
            if (url.endsWith(`/settlements/${created.key}`)) return recoveryFetch(url, init);
            if (url.endsWith('/actors')) actorsFetch(url);
            return undefined;
        };
        await user.click(screen.getByRole('button', { name: 'Refresh current financial state' }));
        await waitFor(() => expect(recoveryFetch).toHaveBeenCalledOnce());
        const signal = recoveryFetch.mock.calls[0][1]?.signal; expect(signal?.aborted).toBe(false);
        balanceRoute(); view.rerender(page()); await screen.findByRole('list', { name: 'Group balances' });
        expect(signal?.aborted).toBe(true);
        const late = await fixture.fetch(`http://localhost/api/finance/v1/groups/${GROUP}/settlements/${created.key}`);
        await act(async () => pending.resolve(late));
        expect(actorsFetch).toHaveBeenCalledOnce(); expect(replace).not.toHaveBeenCalled();
        expect(screen.queryByRole('button', { name: 'Rebase my draft' })).not.toBeInTheDocument();
        expect(mutations().filter(r => r.method === 'PUT')).toHaveLength(1);
    });
    it('rejects duplicate actor identities in an uncertain-create recovery ledger', async () => {
        settlementRoute('/new'); render(<ContractErrorBoundary>{page()}</ContractErrorBoundary>, { onCaughtError: () => {} }); const user = userEvent.setup();
        await user.type(await screen.findByRole('textbox', { name: 'Amount (€)' }), '9.00');
        await user.click(screen.getByRole('combobox', { name: 'Recipient' })); await user.click(await screen.findByRole('option', { name: /#00000002/ }));
        fixture.loseNextMutationResponse = true; await user.click(screen.getByRole('button', { name: 'Record settlement' }));
        await screen.findByText('Settlement outcome unknown');
        const wire = await (await fixture.fetch(`http://localhost/api/finance/v1/groups/${GROUP}/settlements`)).json();
        wire.actors.push({ ...wire.actors[0], status: 'inactive' });
        interceptFinance = url => url.endsWith('/settlements') ? Promise.resolve(json(200, wire)) : undefined;
        await user.click(screen.getByRole('button', { name: 'Refresh current financial state' }));
        expect(await screen.findByText('Settlement ledger actors: expected unique identities')).toBeVisible();
        expect(mutations()).toHaveLength(1); expect(replace).not.toHaveBeenCalled();
    });
});
