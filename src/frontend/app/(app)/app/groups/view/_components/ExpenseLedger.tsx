'use client';
import { Alert, Button, Card, Group, Stack, Text, TextInput, Title } from '@mantine/core';
import { MagnifyingGlassIcon, CaretRightIcon, PlusIcon } from '@phosphor-icons/react';
import Link from 'next/link';
import { useCallback, useEffect, useState } from 'react';
import { useFinancialAcknowledgment } from '../../_components/group-workspace-context';
import { useFinanceApi } from '@/app/use-finance-api';
import { expenseCreateHref, expenseDetailHref } from '@/lib/navigation/group-routes';
import type { ExpenseList } from '@/core/finance/models';
import { FinanceIdentity, useFinanceIdentities } from './FinanceIdentity';
import { useFinanceCaller, useFinancialReadContext } from './finance-context';
import { FinanceFailure, FinanceLoading, writeEligibility, WriteEligibilityNotice } from './FinanceResourceState';
import { useFinanceResource } from './use-finance-resource';
import styles from './finance.module.scss';

export function ExpenseLedger() {
    const context = useFinancialReadContext();
    const api = useFinanceApi();
    const load = useCallback((signal: AbortSignal) => api.listExpenses(context, signal), [api, context]);
    const resource = useFinanceResource(load);
    const { acknowledgment, publish } = useFinancialAcknowledgment();
    const [notice] = useState(() => acknowledgment?.operation === 'missing' || acknowledgment?.operation === 'removed' ? acknowledgment : null);
    useEffect(() => { if (notice) publish(null); }, [notice, publish]);
    const inconsistent = notice && resource.state.status === 'ready' && (resource.state.data.revision.compareTo(notice.revision) < 0 || resource.state.data.items.some(item => item.key === notice.key));
    return <Stack gap="md">
        <Title order={2} size="h3">Expenses</Title>
        {notice && <Alert role="status" variant="light">{notice.operation === 'missing' ? 'The expense was committed but is no longer available.' : 'Expense removed.'}</Alert>}
        {resource.state.status === 'loading' ? <FinanceLoading label="Loading expenses…" />
            : resource.state.status === 'failed' ? <FinanceFailure problem={resource.state.problem} onRetry={() => void resource.reload()} />
            : inconsistent ? <Stack><Alert role="alert">The loaded ledger does not reflect the committed financial change.</Alert><FinanceFailure problem={{ kind: 'unavailable' }} onRetry={() => void resource.reload()} /></Stack>
            : <LedgerContent data={resource.state.data} reload={() => void resource.reload()} />}
    </Stack>;
}

function LedgerContent({ data, reload }: { data: ExpenseList; reload: () => void }) {
    const context = useFinancialReadContext();
    const caller = useFinanceCaller();
    const identities = useFinanceIdentities(data.actors.map(actor => actor.userId), caller);
    const status = new Map(data.actors.map(actor => [actor.userId, actor.status]));
    const eligibility = writeEligibility(context, data.state, data.actors, caller);
    const [search, setSearch] = useState('');
    const query = search.trim().toLocaleLowerCase();
    const items = data.items.filter(item => `${item.name}\n${item.description ?? ''}`.toLocaleLowerCase().includes(query));
    return <Stack gap="md">
        <WriteEligibilityNotice eligibility={eligibility} onRetry={reload} />
        {eligibility === 'eligible' && <Group justify="flex-end"><Button component={Link} href={expenseCreateHref(context.groupId)} leftSection={<PlusIcon aria-hidden />}>Add expense</Button></Group>}
        {data.items.length > 0 && <TextInput label="Search expenses" placeholder="Name or description" leftSection={<MagnifyingGlassIcon aria-hidden />} value={search} onChange={event => setSearch(event.currentTarget.value)} />}
        {data.items.length === 0 ? <Card padding="lg"><Title order={3} size="h4">No expenses yet</Title><Text c="dimmed" size="sm">Expenses recorded for this group will appear here.</Text></Card>
            : items.length === 0 ? <Text c="dimmed" role="status">No expenses match your search.</Text>
            : <Stack component="ul" aria-label="Expenses" gap="xs" p={0} m={0} style={{ listStyle: 'none' }}>
                {items.map(item => <li key={item.key}><Card component={Link} href={expenseDetailHref(context.groupId, item.key)} className={styles.record} padding="md">
                    <Stack gap="xs"><Group justify="space-between" align="flex-start" wrap="wrap" gap="xs">
                        <Text fw={600} className={styles.wrap}>{item.name}</Text>
                        <Group wrap="nowrap" gap="xs"><Text fw={700} className={styles.amount}>{item.total.toString()}</Text><CaretRightIcon aria-hidden /></Group>
                    </Group><Group justify="space-between" align="center" gap="xs" wrap="wrap">
                        <Group className={styles.identity} wrap="nowrap" gap="xs"><Text c="dimmed" size="xs">Paid by</Text><FinanceIdentity userId={item.payerId} identities={identities} status={status.get(item.payerId)} /></Group>
                        <Text size="xs" c="dimmed">{item.participantCount} {item.participantCount === 1 ? 'participant' : 'participants'}</Text>
                    </Group></Stack>
                </Card></li>)}
            </Stack>}
        {identities.unavailable && <Text c="dimmed" size="xs">Some names are unavailable. Financial amounts are unaffected.</Text>}
    </Stack>;
}
