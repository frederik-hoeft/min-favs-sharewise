'use client';
import { Alert, Button, Card, Group, Loader, Stack, Text, Title } from '@mantine/core';
import type { FinanceProblem } from '@/core/finance/finance-problems';
import type { WriteEligibility } from '@/core/finance/financial-capabilities';

export function FinanceLoading({ label }: { label: string }) {
    return <Group role="status" gap="sm"><Loader size="sm" aria-hidden /><Text c="dimmed">{label}</Text></Group>;
}

export function FinanceFailure({ problem, onRetry }: { problem: FinanceProblem; onRetry: () => void }) {
    const kind = problem.kind;
    const content = kind === 'denied' ? { title: 'Financial access unavailable', text: 'The requested financial information does not exist or you do not have access to it.', retry: false }
        : kind === 'finance_expense_not_found' ? { title: 'Expense not found', text: 'This expense is no longer available.', retry: false }
        : kind === 'finance_settlement_not_found' ? { title: 'Settlement not found', text: 'This settlement is no longer available.', retry: false }
        : kind === 'finance_group_not_ready' ? { title: 'Finances are being prepared', text: 'The financial workspace is not ready yet.', retry: true }
        : kind === 'finance_invalid_revision' ? { title: 'Invalid financial revision', text: 'The requested financial state is unavailable.', retry: false }
        : { title: 'Financial information unavailable', text: 'ShareWise could not load this financial information. Try again.', retry: true };
    return <Card role="alert" padding="lg"><Stack align="flex-start" gap="sm">
        <Title order={3} size="h4">{content.title}</Title><Text c="dimmed">{content.text}</Text>
        {content.retry && <Button variant="default" onClick={onRetry}>Try again</Button>}
    </Stack></Card>;
}

export function WriteEligibilityNotice({ eligibility, onRetry }: { eligibility: WriteEligibility; onRetry: () => void }) {
    // The shared historical workspace banner already explains the read-only policy.
    if (eligibility === 'eligible' || eligibility === 'historical') return null;
    const message = { not_open: 'Expenses are read-only in this financial group.', archived: 'This financial group is archived and read-only.',
        not_replicated: 'Your financial actor is not ready yet. You can view financial records, but cannot add or change them.',
        inactive: 'Your financial actor is inactive. Financial changes are unavailable.' }[eligibility];
    return <Alert variant="light" title="Read-only financial view"><Stack gap="xs" align="flex-start"><Text size="sm">{message}</Text>
        {eligibility === 'not_replicated' && <Button size="xs" variant="subtle" onClick={onRetry}>Refresh financial state</Button>}
    </Stack></Alert>;
}
