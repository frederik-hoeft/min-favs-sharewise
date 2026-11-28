import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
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
import NewExpensePage from '@/app/(app)/app/groups/view/expenses/new/page';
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
    return <TestProviders><IdentityProvider runtime={runtime}><RequireAuthentication><GroupViewLayout>{path.endsWith('/expenses/new') ? <NewExpensePage /> : detail ? <DetailPage /> : <ExpensesPage />}</GroupViewLayout></RequireAuthentication></IdentityProvider></TestProviders>;
}
function detailRoute(key: string) { path = '/app/groups/view/expenses/detail'; search = `id=${GROUP}&expenseKey=${key}`; }
async function seed(name = 'Dinner', description: string | null = 'Restaurant') {
    return api.createExpense(GROUP, { name, description, total: new Money(BigInt(1000)), participantIds: [ALICE, BOB], split: { strategy: 'fixed', allocations: [{ participantId: ALICE, amount: new Money(BigInt(1000)) }, { participantId: BOB, amount: new Money(BigInt(0)) }] } });
}
beforeEach(() => {
    // jsdom has no layout engine; real geometry is reserved for browser acceptance.
    vi.stubGlobal('ResizeObserver', class { observe() {} unobserve() {} disconnect() {} });
    fixture = new FinanceFixture(); groups = scriptedClient(true); api = new FinanceApi(createApiClient([], fixture.fetch));
    groups.respond('GET', groupPath(), json(200, roster()));
    path = '/app/groups/view'; search = `id=${GROUP}`; hold = undefined; push.mockReset(); replace.mockReset();
    runtime = createIdentityRuntime({ fetchImpl: (input, init) => String(input).includes('/api/finance/') ? hold ?? fixture.fetch(input, init) : groups.fetchImpl(input, init) });
    runtime.session.accept(authenticationResponse('finance-access-token'));
    vi.spyOn(window, 'matchMedia').mockImplementation(query => ({ matches: query.includes('min-width'), media: query, onchange: null, addListener() {}, removeListener() {}, addEventListener() {}, removeEventListener() {}, dispatchEvent: () => false }));
});
afterEach(() => { runtime.dispose(); vi.restoreAllMocks(); vi.unstubAllGlobals(); });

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
        expect(mutations()[0].body).toEqual({ name: 'Lunch', description: null, totalAmountMinor: '1000', participantIds: [ALICE, BOB, CHARLIE], splitStrategy: 'equal' });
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
        const picker = screen.getByRole('combobox', { name: 'Participants' });
        await user.click(picker); await user.keyboard('{Enter}{Escape}');
        expect(mutations()).toHaveLength(0);
        // Selection via Enter may toggle an option; restore all explicitly.
        await user.click(screen.getByRole('button', { name: 'Select all' }));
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
        await user.click(screen.getByRole('button', { name: 'Select all' }));
        await user.click(screen.getByRole('button', { name: 'Next' }));
        expect(screen.getAllByRole('textbox', { name: /Share for/ }).map(el => (el as HTMLInputElement).value)).toEqual(['6.00', '4.00', '']);
        expect(mutations()).toHaveLength(0);
    });
    it('retains the draft and focuses the exact field after server validation', async () => {
        creationRoute(); render(page()); const user = await fillCreation();
        await user.click(screen.getByRole('button', { name: 'Next' }));
        hold = Promise.resolve(problem(400, 'validation_failed', { fieldErrors: [{ field: 'name', code: 'invalid', message: 'Name rejected.' }] }));
        await user.click(screen.getByRole('button', { name: 'Create expense' }));
        const name = await screen.findByRole('textbox', { name: /^Name/ });
        await waitFor(() => expect(name).toHaveAccessibleDescription('Name rejected.'));
        expect(name).toHaveValue('Lunch'); expect(name).toHaveFocus();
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
    it('submits fixed shares beyond the JavaScript safe integer range, retaining explicit zero', async () => {
        creationRoute(); render(page()); const user = await fillCreation('90071992547409.93'); await chooseFixed(user);
        const [first, second, third] = screen.getAllByRole('textbox', { name: /Share for/ });
        await user.type(first, '90071992547409.93'); await user.type(second, '0'); await user.type(third, '0');
        await user.click(screen.getByRole('button', { name: 'Next' }));
        const allocationList = screen.getByRole('list', { name: 'Allocation preview' });
        expect(within(allocationList).getByText('€90,071,992,547,409.93')).toBeVisible();
        expect(within(allocationList).getAllByText('€0.00')).toHaveLength(2);
        await user.click(screen.getByRole('button', { name: 'Create expense' }));
        await waitFor(() => expect(replace).toHaveBeenCalledOnce());
        expect(mutations()[0].body).toMatchObject({ totalAmountMinor: '9007199254740993', splitStrategy: 'fixed', allocations: [
            { participantId: ALICE, amountMinor: '9007199254740993' }, { participantId: BOB, amountMinor: '0' }, { participantId: CHARLIE, amountMinor: '0' },
        ] });
    });
    it('distinguishes duplicate names by actor identifier in the native participant control', async () => {
        const duplicateProfiles = () => json(200, { profiles: [ALICE, BOB, CHARLIE].map(userId => ({ userId, displayName: 'Alex' })) });
        groups.respond('POST', '/api/iam/v1/profiles/lookup', duplicateProfiles, duplicateProfiles);
        creationRoute(); const { container } = render(page());
        const picker = await screen.findByRole('combobox', { name: 'Participants' });
        await waitFor(() => expect(screen.getAllByRole('button', { name: /Remove .*Alex/ })).toHaveLength(3));
        const user = userEvent.setup(); await user.click(picker); await user.type(picker, '00000002');
        const option = await screen.findByRole('option', { name: /Alex.*#00000002/ });
        expect(option).toBeVisible(); expect(screen.getAllByRole('option')).toHaveLength(1);
        await user.keyboard('{Escape}');
        expect((await axe.run(container, { rules: { 'color-contrast': { enabled: false } } })).violations).toEqual([]);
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
