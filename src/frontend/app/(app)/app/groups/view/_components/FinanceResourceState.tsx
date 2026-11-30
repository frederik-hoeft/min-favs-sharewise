'use client';
import { assertUniqueBy } from '@/lib/collections';
import { Alert, Button, Card, Group, Loader, Stack, Text, Title } from '@mantine/core';
import type { FinanceProblem } from '@/core/finance/finance-problems';
import type { ActorRef, FinancialReadContext, FinancialState } from '@/core/finance/models';

export function FinanceLoading({ label }: { label: string }) {
    return <Group role="status" gap="sm"><Loader size="sm" aria-hidden /><Text c="dimmed">{label}</Text></Group>;
}

export function FinanceFailure({ problem, onRetry }: { problem: FinanceProblem; onRetry: () => void }) {
    const kind = problem.kind;
    const content = kind === 'denied' ? { title: 'Financial access unavailable', text: 'The requested financial information does not exist or you do not have access to it.', retry: false }
        : kind === 'finance_expense_not_found' ? { title: 'Expense not found', text: 'This expense is no longer available.', retry: false }
        : kind === 'finance_group_not_ready' ? { title: 'Finances are being prepared', text: 'The financial workspace is not ready yet.', retry: true }
        : kind === 'finance_invalid_revision' ? { title: 'Invalid financial revision', text: 'The requested financial state is unavailable.', retry: false }
        : { title: 'Financial information unavailable', text: 'ShareWise could not load this financial information. Try again.', retry: true };
    return <Card role="alert" padding="lg"><Stack align="flex-start" gap="sm">
        <Title order={3} size="h4">{content.title}</Title><Text c="dimmed">{content.text}</Text>
        {content.retry && <Button variant="light" onClick={onRetry}>Try again</Button>}
    </Stack></Card>;
}

export type WriteEligibility = 'eligible' | 'historical' | 'not_open' | 'not_replicated' | 'inactive';
export function writeEligibility(context: FinancialReadContext, state: FinancialState, actors: readonly ActorRef[], callerId?: string): WriteEligibility {
    assertUniqueBy(actors, actor => actor.userId, 'Financial actor eligibility');
    if (context.maxRevision !== undefined) return 'historical';
    if (state !== 'open') return 'not_open';
    const caller = actors.find(actor => actor.userId === callerId);
    return !caller ? 'not_replicated' : caller.status === 'inactive' ? 'inactive' : 'eligible';
}
export function WriteEligibilityNotice({ eligibility, onRetry }: { eligibility: WriteEligibility; onRetry: () => void }) {
    if (eligibility === 'eligible') return null;
    const message = { historical: 'Historical financial state is read-only.', not_open: 'This financial group is read-only.',
        not_replicated: 'Your financial actor is not ready yet. You can view expenses, but cannot add or change them.',
        inactive: 'Your financial actor is inactive. Financial changes are unavailable.' }[eligibility];
    return <Alert variant="light" title="Read-only financial view"><Stack gap="xs" align="flex-start"><Text size="sm">{message}</Text>
        {eligibility === 'not_replicated' && <Button size="xs" variant="subtle" onClick={onRetry}>Refresh financial state</Button>}
    </Stack></Alert>;
}
