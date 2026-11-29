'use client';
import { assertUniqueBy } from '@/lib/collections';
import { Card, Group, Stack, Text, Timeline, Title, VisuallyHidden } from '@mantine/core';
import { ClockCounterClockwiseIcon, PencilSimpleIcon, PlusCircleIcon, TrashIcon } from '@phosphor-icons/react';
import { useCallback } from 'react';
import { useFinanceApi } from '@/app/use-finance-api';
import type { JournalEntry, JournalView } from '@/core/finance/models';
import { useFinanceIdentities } from './FinanceIdentity';
import { CompactUserIdentity } from '@/components/participants/CompactUserIdentity';
import { useFinanceCaller, useFinancialReadContext } from './finance-context';
import { FinanceFailure, FinanceLoading } from './FinanceResourceState';
import { useFinanceResource } from './use-finance-resource';
import styles from './finance.module.scss';

const timestampFormat = new Intl.DateTimeFormat('en-US', { year: 'numeric', month: 'short', day: 'numeric', hour: 'numeric', minute: '2-digit', timeZoneName: 'short' });
function entryPresentation(entry: JournalEntry) {
    if (entry.subject === 'group') return { title: 'Financial group', operation: `Group state changed to ${entry.newState}`, Icon: ClockCounterClockwiseIcon };
    switch (entry.kind) {
        case 'create': return { title: entry.expenseName, operation: 'Expense created', Icon: PlusCircleIcon };
        case 'update': return { title: entry.expenseName, operation: 'Expense corrected', Icon: PencilSimpleIcon };
        case 'delete': return { title: entry.expenseName, operation: 'Expense removed', Icon: TrashIcon };
    }
}
export function FinancialHistory() {
    const context = useFinancialReadContext();
    const api = useFinanceApi();
    const load = useCallback((signal: AbortSignal) => api.getHistory(context, signal), [api, context]);
    const resource = useFinanceResource(load);
    return <Stack gap="md"><VisuallyHidden component="h2">History</VisuallyHidden>
        {resource.state.status === 'loading' ? <FinanceLoading label="Loading financial history…" /> : resource.state.status === 'failed' ? <FinanceFailure problem={resource.state.problem} onRetry={() => void resource.reload()} /> : <HistoryContent data={resource.state.data} />}
    </Stack>;
}
function HistoryContent({ data }: { data: JournalView }) {
    const caller = useFinanceCaller();
    const identities = useFinanceIdentities(data.items.map(item => item.actorId), caller);
    assertUniqueBy(data.items, item => item.revision.toString(), 'Financial history');
    return <Stack gap="md">
        <Text size="sm" c="dimmed">Committed financial changes · Financial revision {data.revision.toDecimalString()}</Text>
        {data.items.length === 0 ? <Card padding="lg"><Title order={3} size="h4">No financial changes yet</Title><Text c="dimmed" size="sm">Committed financial changes will appear here.</Text></Card> : <Timeline role="list" aria-label="Financial changes" bulletSize={32} lineWidth={2}>
            {data.items.map(entry => {
                const { title, operation, Icon } = entryPresentation(entry);
                return <Timeline.Item key={entry.revision.toString()} role="listitem" bullet={<Icon size={16} aria-hidden />}><Card padding="md">
                    <Stack gap="xs" className={styles.historyEntry}>
                        <Group justify="space-between" wrap="wrap" align="flex-start" gap="xs"><Text fw={650} className={styles.wrap}>{operation}</Text><Text size="xs" c="dimmed" className={styles.amount}>Revision {entry.revision.toDecimalString()}</Text></Group>
                        <Text size="sm" className={styles.wrap}>{title}</Text>
                        <Group justify="space-between" align="center" gap="xs" wrap="wrap"><CompactUserIdentity userId={entry.actorId} profile={identities.values.get(entry.actorId)} secondaryId={identities.secondaryIds.get(entry.actorId)} own={entry.actorId === caller} /><Text component="time" dateTime={entry.createdAt} size="xs" c="dimmed">{timestampFormat.format(new Date(entry.createdAt))}</Text></Group>
                    </Stack>
                </Card></Timeline.Item>;
            })}
        </Timeline>}
        {identities.unavailable && <Text c="dimmed" size="xs">Some names are unavailable. Financial history is unaffected.</Text>}
    </Stack>;
}
