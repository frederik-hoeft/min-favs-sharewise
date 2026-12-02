'use client';
import { Button, Card, Group, Paper, Stack, Text, TextInput, Title, VisuallyHidden } from '@mantine/core';
import { ArrowRightIcon, CaretRightIcon, MagnifyingGlassIcon, PlusIcon } from '@phosphor-icons/react';
import Link from 'next/link';
import { useCallback, useState, type ReactNode } from 'react';
import { useFinanceApi } from '@/app/use-finance-api';
import { assertUniqueBy } from '@/lib/collections';
import { writeEligibility } from '@/core/finance/financial-capabilities';
import type { SettlementList } from '@/core/finance/models';
import { settlementCreateHref, settlementDetailHref } from '@/lib/navigation/group-routes';
import { CompactUserIdentity } from '@/components/participants/CompactUserIdentity';
import { userDisplayLabel } from '@/components/participants/user-presentation';
import listStyles from '@/components/LinkedRecordList.module.scss';
import styles from './finance.module.scss';
import { useFinanceIdentities } from './FinanceIdentity';
import { useFinancialReadContext, useFinanceCaller } from './finance-context';
import { FinanceFailure, FinanceLoading, WriteEligibilityNotice } from './FinanceResourceState';
import { FinancialTimestamp } from './FinancialTimestamp';
import { useFinanceResource } from './use-finance-resource';

export function SettlementLedger() {
    const context = useFinancialReadContext();
    const api = useFinanceApi();
    const load = useCallback((signal: AbortSignal) => api.listSettlements(context, signal), [api, context]);
    const resource = useFinanceResource(load);
    if (resource.state.status !== 'ready') return <Stack><VisuallyHidden component="h2">Settlements</VisuallyHidden>{resource.state.status === 'loading' ? <FinanceLoading label="Loading settlements…" /> : <FinanceFailure problem={resource.state.problem} onRetry={() => void resource.reload()} />}</Stack>;
    return <SettlementLedgerContent data={resource.state.data} reload={() => void resource.reload()} />;
}
function SettlementLedgerContent({ data, reload }: { data: SettlementList; reload: () => void }) {
    const caller = useFinanceCaller();
    const context = useFinancialReadContext();
    const eligibility = writeEligibility(context, data.state, data.actors, caller, 'settlement');
    return <Stack gap="md"><VisuallyHidden component="h2">Settlements</VisuallyHidden><WriteEligibilityNotice eligibility={eligibility} onRetry={reload} />
        <SettlementRecords data={data} searchable action={eligibility === 'eligible' ? <Button component={Link} href={settlementCreateHref(context.groupId)} leftSection={<PlusIcon aria-hidden />}>Add settlement</Button> : undefined} />
    </Stack>;
}
/** Also used to inspect the authoritative ledger after an uncertain creation. */
export function SettlementRecords({ data, searchable = false, action }: { data: SettlementList; searchable?: boolean; action?: ReactNode }) {
    const context = useFinancialReadContext();
    const caller = useFinanceCaller();
    const identities = useFinanceIdentities(data.actors.map(actor => actor.userId), caller);
    const status = new Map(data.actors.map(actor => [actor.userId, actor.status]));
    const [search, setSearch] = useState('');
    assertUniqueBy(data.items, item => item.key, 'Settlement ledger');
    const query = search.trim().toLocaleLowerCase();
    const items = data.items.filter(item => [item.senderId, item.recipientId, item.change.actorId].some(id => userDisplayLabel(identities.values.get(id)).toLocaleLowerCase().includes(query)));
    function identity(id: string) { return <CompactUserIdentity userId={id} profile={identities.values.get(id)} own={id === caller} status={status.get(id) === 'inactive' ? 'Left' : undefined} />; }
    return <Stack gap="md">
        {((searchable && data.items.length > 0) || action) && <Group align="center" wrap="wrap" justify="flex-end">{searchable && data.items.length > 0 && <TextInput flex="1 1 14rem" aria-label="Search settlements" placeholder="Search by participant name" leftSection={<MagnifyingGlassIcon aria-hidden />} value={search} onChange={event => setSearch(event.currentTarget.value)} />}{action}</Group>}
        {data.items.length === 0 ? <Card padding="lg"><Title order={3} size="h4">No settlements yet</Title><Text c="dimmed" size="sm">Reported transfers will appear here.</Text></Card>
            : items.length === 0 ? <Text role="status" c="dimmed">No settlements match your search.</Text>
            : <Paper withBorder radius="md" className={`${listStyles.results} ${styles.ledger}`}><div aria-hidden="true" className={`${listStyles.header} ${styles.ledgerHeader}`}><span>Transfer</span><span className={styles.ledgerAmount}>Amount</span></div>
                <ul role="list" aria-label="Settlements" className={listStyles.list}>{items.map(item => <li key={item.key}><Link href={settlementDetailHref(context.groupId, item.key, context.maxRevision)} className={`${listStyles.row} ${styles.ledgerRow}`}>
                    <Group gap="xs" wrap="wrap" className={styles.ledgerName}><VisuallyHidden>Sender</VisuallyHidden>{identity(item.senderId)}<ArrowRightIcon aria-hidden /><VisuallyHidden>Recipient</VisuallyHidden>{identity(item.recipientId)}</Group>
                    <Text fw={700} className={`${styles.amount} ${styles.ledgerAmount}`}>{item.amount.toString()}</Text>
                    <div className={styles.ledgerMetadata}><Text size="xs" component="span">Last changed by</Text>{identity(item.change.actorId)}<Text size="xs" component="span">· Last modified</Text><FinancialTimestamp value={item.change.createdAt} /></div>
                    <CaretRightIcon aria-hidden className={`${listStyles.chevron} ${styles.ledgerChevron}`} />
                </Link></li>)}</ul></Paper>}
        {identities.unavailable && <Text c="dimmed" size="xs">Some names are unavailable. Financial amounts are unaffected.</Text>}
    </Stack>;
}
