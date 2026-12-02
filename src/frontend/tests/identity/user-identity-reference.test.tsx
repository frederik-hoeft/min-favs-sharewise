import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { UserIdentityReference } from '@/components/participants/UserIdentityReference';
import { CompactUserIdentity } from '@/components/participants/CompactUserIdentity';
import { TestProviders } from '../support/TestProviders';

const one = '0193a5c4-7e1f-7c2a-9b3d-0000a8d291cf';
const two = '8193a5c4-7e1f-7c2a-9b3d-0000a8d291cf';
const profile = { status: 'resolved', displayName: 'Alex' } as const;

describe('Inline identity reference', () => {
    it('uses the shared preview in compact identities without a visible ID', async () => {
        render(<TestProviders><div><CompactUserIdentity userId={two} profile={profile} secondaryId='#8193a5c47e1f7c2a9b3d0000a8d291cf' own /></div></TestProviders>);
        const target = screen.getByText('Alex').parentElement!;
        const hidden = screen.getByText('#8193a5c47e1f7c2a9b3d0000a8d291cf').parentElement!;
        expect(hidden).toHaveClass('mantine-VisuallyHidden-root');
        expect(target).not.toContainElement(hidden);
        await userEvent.setup().tab();
        expect(target).toHaveFocus();
        expect(within(await screen.findByRole('tooltip')).getByText(two)).toBeVisible();
    });
    it('reveals the exact identity for duplicate names by keyboard and dismisses without trapping focus', async () => {
        render(<TestProviders><div><UserIdentityReference userId={one} profile={profile} own /> to <UserIdentityReference userId={two} profile={profile} /></div></TestProviders>);
        const [first, second] = screen.getAllByText('Alex').map(name => name.parentElement!);
        const user = userEvent.setup();
        await user.tab();
        expect(first).toHaveFocus();
        let tooltip = await screen.findByRole('tooltip');
        expect(first).toHaveAttribute('aria-describedby', tooltip.id);
        expect(within(tooltip).getByText(one)).toBeVisible();
        expect(within(tooltip).getByText('(You)')).toBeVisible();
        expect(within(tooltip).queryByText(two)).not.toBeInTheDocument();
        await user.keyboard('{Escape}');
        await waitFor(() => expect(screen.queryByRole('tooltip')).not.toBeInTheDocument());
        expect(first).toHaveFocus();
        await user.tab();
        expect(second).toHaveFocus();
        tooltip = await screen.findByRole('tooltip');
        expect(second).toHaveAttribute('aria-describedby', tooltip.id);
        expect(within(tooltip).getByText(two)).toBeVisible();
        expect(within(tooltip).queryByText(one)).not.toBeInTheDocument();
    });

    it('opens on pointer hover and dismisses on outside press without requiring a profile route', async () => {
        const name = 'Charlie Alexander Montgomery with a long display name';
        render(<TestProviders><div><UserIdentityReference userId={one} profile={{ status: 'unavailable', displayName: name }} /></div><button>Outside</button></TestProviders>);
        const target = screen.getByText(name).parentElement!;
        expect(target.tagName).toBe('SPAN');
        const user = userEvent.setup();
        await user.hover(target);
        const tooltip = await screen.findByRole('tooltip');
        expect(within(tooltip).getByText(name)).toBeVisible();
        expect(within(tooltip).getByText(one)).toBeVisible();
        expect(within(tooltip).getByText('Name may be outdated')).toBeVisible();
        await user.click(screen.getByRole('button', { name: 'Outside' }));
        await waitFor(() => expect(screen.queryByRole('tooltip')).not.toBeInTheDocument());
    });

    it('reveals descriptive identity on a touch tap', async () => {
        render(<TestProviders><div><UserIdentityReference userId={one} profile={profile} /></div><button>Outside</button></TestProviders>);
        const target = screen.getByText('Alex').parentElement!;
        const user = userEvent.setup();
        await user.pointer([{ keys: '[TouchA]', target }, { keys: '[/TouchA]', target }]);
        const tooltip = await screen.findByRole('tooltip');
        expect(within(tooltip).getByText(one)).toBeVisible();
        const outside = screen.getByRole('button', { name: 'Outside' });
        await user.pointer([{ keys: '[TouchA]', target: outside }, { keys: '[/TouchA]', target: outside }]);
        await waitFor(() => expect(screen.queryByRole('tooltip')).not.toBeInTheDocument());
    });

    it('keeps missing names inspectable and dismisses on unmount', async () => {
        const { unmount } = render(<TestProviders><UserIdentityReference userId={one} profile={{ status: 'missing' }} /></TestProviders>);
        const user = userEvent.setup();
        await user.tab();
        const tooltip = await screen.findByRole('tooltip');
        expect(within(tooltip).getByText('Unknown user')).toBeVisible();
        expect(within(tooltip).getByText(one)).toBeVisible();
        unmount();
        expect(screen.queryByRole('tooltip')).not.toBeInTheDocument();
    });
});
