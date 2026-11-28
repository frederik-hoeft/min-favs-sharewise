'use client';
import { Anchor, Card, Divider, Group, Stack, Text, Title } from '@mantine/core';
import { ArrowLeftIcon, ClockCounterClockwiseIcon } from '@phosphor-icons/react';
import Link from 'next/link';
import { useSearchParams } from 'next/navigation';
import { useCallback } from 'react';
import { useFinanceApi } from '@/app/use-finance-api';
import { isCanonicalUuid } from '@/core/finance/identifiers';
import type { ExpenseDetail } from '@/core/finance/models';
import { groupViewHref } from '@/lib/navigation/group-routes';
import { FinanceIdentity, useFinanceIdentities } from './FinanceIdentity';
import { useFinanceCaller, useFinancialReadContext } from './finance-context';
import { FinanceFailure, FinanceLoading, WriteEligibilityNotice, writeEligibility } from './FinanceResourceState';
import { useFinanceResource } from './use-finance-resource';
import styles from './finance.module.scss';

export function ExpenseDetails() {
    const key = useSearchParams().get('expenseKey');
    const context = useFinancialReadContext();
    return <Stack gap="md">
        <Anchor component={Link} href={groupViewHref(context.groupId)} size="sm"><Group gap="xs" wrap="nowrap"><ArrowLeftIcon aria-hidden />Back to expenses</Group></Anchor>
        {isCanonicalUuid(key) ? <DetailResource key={key} expenseKey={key} /> : <FinanceFailure problem={{ kind: 'finance_expense_not_found' }} onRetry={() => {}} />}
    </Stack>;
}
function DetailResource({ expenseKey }: { expenseKey: string }) {
    const context = useFinancialReadContext();
    const api = useFinanceApi();
    const load = useCallback((signal: AbortSignal) => api.getExpense(context, expenseKey, signal), [api, context, expenseKey]);
    const resource = useFinanceResource(load);
    if (resource.state.status === 'loading') return <FinanceLoading label="Loading expense…" />;
    if (resource.state.status === 'failed') return <FinanceFailure problem={resource.state.problem} onRetry={() => void resource.reload()} />;
    return <DetailContent data={resource.state.data} reload={() => void resource.reload()} />;
}
function DetailContent({ data, reload }: { data: ExpenseDetail; reload: () => void }) {
    const { expense, actors } = data;
    const context = useFinancialReadContext();
    const caller = useFinanceCaller();
    const identities = useFinanceIdentities(actors.map(actor => actor.userId), caller);
    const status = new Map(actors.map(actor => [actor.userId, actor.status]));
    return <Stack gap="md">
        <WriteEligibilityNotice eligibility={writeEligibility(context, data.state, actors, caller)} onRetry={reload} />
        <Card padding="lg"><Stack gap="md">
            <Title order={2} className={styles.wrap}>{expense.name}</Title>
            <Title order={3} size="h2" className={styles.amount}>{expense.total.toString()}</Title>
            {expense.description && <Text className={styles.description}>{expense.description}</Text>}
            <Divider />
            <Group justify="space-between" align="flex-start" wrap="wrap">
                <Stack gap="xs" className={styles.identity}><Text c="dimmed" size="sm">Paid by</Text><FinanceIdentity userId={expense.payerId} identities={identities} status={status.get(expense.payerId)} wrapName /></Stack>
                <Stack gap="xs"><Text c="dimmed" size="sm">Split strategy</Text><Text fw={600}>{expense.splitStrategy === 'equal' ? 'Equal split' : 'Fixed amounts'}</Text></Stack>
            </Group>
            <Divider />
            <Title order={3} size="h4">Allocations</Title>
            <Stack component="ul" aria-label="Allocations" gap="md" p={0} m={0} style={{ listStyle: 'none' }}>
                {expense.allocations.map(a => <Group component="li" key={a.participantId} justify="space-between" wrap="wrap" gap="xs">
                    <div className={styles.identity}><FinanceIdentity userId={a.participantId} identities={identities} status={status.get(a.participantId)} wrapName /></div>
                    <Text fw={600} className={styles.amount}>{a.amount.toString()}</Text>
                </Group>)}
            </Stack><Divider />
            <Group justify="space-between" wrap="wrap"><Text fw={600}>Total allocated</Text><Text fw={700} className={styles.amount}>{expense.total.toString()}</Text></Group>
            <Text size="sm" c="dimmed">Expense version: revision {expense.revision.toString()}</Text>
        </Stack></Card>
        <Card padding="md"><Group wrap="nowrap" align="flex-start"><ClockCounterClockwiseIcon size={24} aria-hidden /><Stack gap={2}>
            <Text fw={600}>Expense history</Text><Text size="sm" c="dimmed">Expense-specific history will be available in a later update.</Text>
        </Stack></Group></Card>
    </Stack>;
}
