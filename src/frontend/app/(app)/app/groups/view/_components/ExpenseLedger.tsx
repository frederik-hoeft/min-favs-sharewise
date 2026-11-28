'use client';
import { Alert, Button, Card, Group, Paper, Stack, Text, TextInput, Title } from '@mantine/core';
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
import listStyles from '@/components/LinkedRecordList.module.scss';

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
        {notice && <Alert role="status" variant="light">{notice.operation === 'missing' ? 'The expense was committed but is no longer available.' : 'Expense removed.'}</Alert>}
        {resource.state.status === 'loading' ? <><Title order={2} size="h3">Expenses</Title><FinanceLoading label="Loading expenses…" /></>
            : resource.state.status === 'failed' ? <><Title order={2} size="h3">Expenses</Title><FinanceFailure problem={resource.state.problem} onRetry={() => void resource.reload()} /></>
            : inconsistent ? <Stack><Title order={2} size="h3">Expenses</Title><Alert role="alert">The loaded ledger does not reflect the committed financial change.</Alert><FinanceFailure problem={{ kind: 'unavailable' }} onRetry={() => void resource.reload()} /></Stack>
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
        <Group justify="space-between" align="center"><Title order={2} size="h3">Expenses</Title>
        {eligibility === 'eligible' && <Button component={Link} href={expenseCreateHref(context.groupId)} leftSection={<PlusIcon aria-hidden />}>Add expense</Button>}</Group>
        <WriteEligibilityNotice eligibility={eligibility} onRetry={reload} />
        {data.items.length > 0 && <TextInput aria-label="Search expenses" placeholder="Search expenses by name or note" leftSection={<MagnifyingGlassIcon aria-hidden />} value={search} onChange={event => setSearch(event.currentTarget.value)} />}
        {data.items.length === 0 ? <Card padding="lg"><Title order={3} size="h4">No expenses yet</Title><Text c="dimmed" size="sm">Expenses recorded for this group will appear here.</Text></Card>
            : items.length === 0 ? <Text c="dimmed" role="status">No expenses match your search.</Text>
            : <Paper withBorder className={`${listStyles.results} ${styles.ledger}`}>
                <div className={`${listStyles.header} ${styles.ledgerHeader}`} aria-hidden="true"><span>Expense name</span><span className={styles.ledgerPayerHeading}>Paid by</span><span className={styles.ledgerAmount}>Amount</span></div>
                <ul role="list" aria-label="Expenses" className={listStyles.list}>
                    {items.map(item => <li key={item.key}><Link href={expenseDetailHref(context.groupId, item.key)} className={`${listStyles.row} ${styles.ledgerRow}`}>
                        <Stack gap={2} className={styles.ledgerName}><Text fw={600} className={styles.wrap}>{item.name}</Text><Text size="xs" c="dimmed">{item.participantCount} {item.participantCount === 1 ? 'participant' : 'participants'}</Text></Stack>
                        <div className={styles.ledgerPayer}><Text component="span" size="xs" c="dimmed" className={styles.ledgerPayerLabel}>Paid by</Text><FinanceIdentity userId={item.payerId} identities={identities} status={status.get(item.payerId)} /></div>
                        <Text fw={700} className={`${styles.amount} ${styles.ledgerAmount}`}>{item.total.toString()}</Text><CaretRightIcon aria-hidden className={`${listStyles.chevron} ${styles.ledgerChevron}`} />
                    </Link></li>)}
                </ul>
            </Paper>}
        {identities.unavailable && <Text c="dimmed" size="xs">Some names are unavailable. Financial amounts are unaffected.</Text>}
    </Stack>;
}
