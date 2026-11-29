'use client';
import { assertUniqueBy } from '@/lib/collections';
import { Alert, Button, Card, Group, Paper, Stack, Text, TextInput, Title, VisuallyHidden } from '@mantine/core';
import { MagnifyingGlassIcon, CaretRightIcon, PlusIcon } from '@phosphor-icons/react';
import Link from 'next/link';
import { useCallback, useEffect, useState } from 'react';
import { useFinancialAcknowledgment } from '../../_components/group-workspace-context';
import { useFinanceApi } from '@/app/use-finance-api';
import { expenseCreateHref, expenseDetailHref } from '@/lib/navigation/group-routes';
import type { ExpenseList } from '@/core/finance/models';
import { useFinanceIdentities } from './FinanceIdentity';
import { useFinanceCaller, useFinancialReadContext } from './finance-context';
import { FinanceFailure, FinanceLoading, writeEligibility, WriteEligibilityNotice } from './FinanceResourceState';
import { useFinanceResource } from './use-finance-resource';
import { CompactUserIdentity } from '@/components/participants/CompactUserIdentity';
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
        {resource.state.status === 'loading' ? <><VisuallyHidden component="h2">Expenses</VisuallyHidden><FinanceLoading label="Loading expenses…" /></>
            : resource.state.status === 'failed' ? <><VisuallyHidden component="h2">Expenses</VisuallyHidden><FinanceFailure problem={resource.state.problem} onRetry={() => void resource.reload()} /></>
            : inconsistent ? <Stack><VisuallyHidden component="h2">Expenses</VisuallyHidden><Alert role="alert">The loaded ledger does not reflect the committed financial change.</Alert><FinanceFailure problem={{ kind: 'unavailable' }} onRetry={() => void resource.reload()} /></Stack>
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
    assertUniqueBy(data.items, item => item.key, 'Expense ledger');
    const query = search.trim().toLocaleLowerCase();
    const items = data.items.filter(item => `${item.name}\n${item.description ?? ''}`.toLocaleLowerCase().includes(query));
    return <Stack gap="md">
        <VisuallyHidden component="h2">Expenses</VisuallyHidden>
        <WriteEligibilityNotice eligibility={eligibility} onRetry={reload} />
        <Group align="center" wrap="wrap" justify="flex-end">{data.items.length > 0 && <TextInput flex="1 1 14rem" aria-label="Search expenses" placeholder="Search expenses by name or note" leftSection={<MagnifyingGlassIcon aria-hidden />} value={search} onChange={event => setSearch(event.currentTarget.value)} />}
        {eligibility === 'eligible' && <Button component={Link} href={expenseCreateHref(context.groupId)} leftSection={<PlusIcon aria-hidden />}>Add expense</Button>}</Group>
        {data.items.length === 0 ? <Card padding="lg"><Title order={3} size="h4">No expenses yet</Title><Text c="dimmed" size="sm">Expenses recorded for this group will appear here.</Text></Card>
            : items.length === 0 ? <Text c="dimmed" role="status">No expenses match your search.</Text>
            : <Paper withBorder radius="md" className={`${listStyles.results} ${styles.ledger}`}>
                <div className={`${listStyles.header} ${styles.ledgerHeader}`} aria-hidden="true"><span>Expense</span><span className={styles.ledgerAmount}>Amount</span></div>
                <ul role="list" aria-label="Expenses" className={listStyles.list}>
                    {items.map(item => <li key={item.key}><Link href={expenseDetailHref(context.groupId, item.key)} className={`${listStyles.row} ${styles.ledgerRow}`}>
                        <Text fw={600} className={`${styles.wrap} ${styles.ledgerName}`}>{item.name}</Text>
                        <Text fw={700} className={`${styles.amount} ${styles.ledgerAmount}`}>{item.total.toString()}</Text>
                        <div className={styles.ledgerMetadata}>
                            <Text component="span" size="xs" className={styles.ledgerPayerLabel}>Paid by</Text>
                            <CompactUserIdentity userId={item.payerId} profile={identities.values.get(item.payerId)} secondaryId={identities.secondaryIds.get(item.payerId)} own={item.payerId === caller} status={status.get(item.payerId) === 'inactive' ? 'Left' : undefined} />
                            <Text component="span" size="xs" c="dimmed"><span aria-hidden="true">· </span>{item.participantCount} {item.participantCount === 1 ? 'participant' : 'participants'}</Text>
                        </div>
                        <CaretRightIcon aria-hidden className={`${listStyles.chevron} ${styles.ledgerChevron}`} />
                    </Link></li>)}
                </ul>
            </Paper>}
        {identities.unavailable && <Text c="dimmed" size="xs">Some names are unavailable. Financial amounts are unaffected.</Text>}
    </Stack>;
}
