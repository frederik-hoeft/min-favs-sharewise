'use client';
import { assertUniqueBy } from '@/lib/collections';
import { Card, Group, Stack, Text, Timeline, Title } from '@mantine/core';
import { ClockCounterClockwiseIcon, PencilSimpleIcon, PlusCircleIcon, TrashIcon } from '@phosphor-icons/react';
import type { ReactNode } from 'react';
import type { EntityChangeKind, FinancialState, JournalEntry, JournalView } from '@/core/finance/models';
import { useFinanceIdentities, type FinanceIdentities } from './FinanceIdentity';
import { CompactUserIdentity } from '@/components/participants/CompactUserIdentity';
import { useFinanceCaller } from './finance-context';
import { FinancialTimestamp } from './FinancialTimestamp';
import styles from './finance.module.scss';

type PresentationContext = { identities: FinanceIdentities; previousState?: FinancialState };
type EntryPresentation = { operation: string; content: ReactNode };
type RendererRegistry = { [S in JournalEntry['subject']]: (entry: Extract<JournalEntry, { subject: S }>, context: PresentationContext) => EntryPresentation };
const operationLabels = { create: 'created', update: 'corrected', delete: 'removed' } satisfies Record<EntityChangeKind, string>;
const operationIcons = { create: PlusCircleIcon, update: PencilSimpleIcon, delete: TrashIcon };
function identity(id: string, context: PresentationContext) {
    const { identities } = context;
    return <CompactUserIdentity userId={id} profile={identities.values.get(id)} secondaryId={identities.secondaryIds.get(id)} own={id === identities.callerId} />;
}
const renderers = {
    expense: (entry, context) => ({ operation: `Expense ${operationLabels[entry.kind]}`, content: <Stack gap={4}>
        <Group justify="space-between" wrap="wrap"><Text size="sm" className={styles.wrap}>{entry.expense.name}</Text><Text fw={600}>{entry.expense.total.toString()}</Text></Group>
        <Group gap="xs"><Text size="xs" c="dimmed">Paid by</Text>{identity(entry.expense.payerId, context)}</Group>
    </Stack> }),
    settlement: (entry, context) => ({ operation: `Settlement ${entry.kind === 'create' ? 'recorded' : operationLabels[entry.kind]}`, content: <Stack gap={4}>
        <Group gap="xs" wrap="wrap"><Text size="xs" c="dimmed">Sender</Text>{identity(entry.settlement.senderId, context)}</Group>
        <Group gap="xs" wrap="wrap"><Text size="xs" c="dimmed">Recipient</Text>{identity(entry.settlement.recipientId, context)}<Text fw={600}>{entry.settlement.amount.toString()}</Text></Group>
    </Stack> }),
    group: (entry, context) => ({ operation: `Group state changed to ${entry.newState}`, content: <Text size="sm">{context.previousState ? `${context.previousState} → ${entry.newState}` : entry.newState}</Text> }),
} satisfies RendererRegistry;

// Keep the discriminator and its narrowed payload correlated; adding a subject requires a renderer and dispatch case.
function present(entry: JournalEntry, context: PresentationContext): EntryPresentation {
    switch (entry.subject) {
        case 'expense': return renderers.expense(entry, context);
        case 'settlement': return renderers.settlement(entry, context);
        case 'group': return renderers.group(entry, context);
    }
}
function actorIds(entry: JournalEntry): string[] {
    switch (entry.subject) {
        case 'expense': return [entry.actorId, entry.expense.payerId];
        case 'settlement': return [entry.actorId, entry.settlement.senderId, entry.settlement.recipientId];
        case 'group': return [entry.actorId];
    }
}

/** Presentation-only journal; callers own the route-scoped resource and navigation actions. */
export function FinancialTimeline({ data, actions, identify = false }: { data: JournalView; actions?: (entry: JournalEntry) => ReactNode; identify?: boolean }) {
    const caller = useFinanceCaller();
    const identities = useFinanceIdentities([...new Set(data.items.flatMap(actorIds))], caller);
    assertUniqueBy(data.items, item => item.revision.toString(), 'Financial history');
    const previousStates = new Map<string, FinancialState>();
    let previousState: FinancialState = 'open';
    for (const entry of [...data.items].reverse()) {
        if (entry.subject === 'group') {
            previousStates.set(entry.revision.toString(), previousState);
            previousState = entry.newState;
        }
    }
    return <Stack gap="md">
        <Text size="sm" c="dimmed">Committed financial changes · Financial revision {data.revision.toDecimalString()}</Text>
        {data.items.length === 0 ? <Card padding="lg"><Title order={3} size="h4">No financial changes yet</Title><Text c="dimmed" size="sm">Committed financial changes will appear here.</Text></Card> : <Timeline role="list" aria-label="Financial changes" bulletSize={32} lineWidth={2}>
            {data.items.map(entry => {
                const context = { identities, previousState: previousStates.get(entry.revision.toString()) };
                const { operation, content } = present(entry, context);
                const Icon = entry.subject === 'group' ? ClockCounterClockwiseIcon : operationIcons[entry.kind];
                return <Timeline.Item key={entry.revision.toString()} role="listitem" bullet={<Icon size={16} aria-hidden />}><Card padding="md" id={identify ? `journal-revision-${entry.revision.value}` : undefined} tabIndex={identify ? -1 : undefined}>
                    <Stack gap="xs" className={styles.historyEntry}>
                        <Group justify="space-between" wrap="wrap" align="flex-start" gap="xs"><Text fw={650} className={styles.wrap}>{operation}</Text><Text size="xs" c="dimmed" className={styles.amount}>Revision {entry.revision.toDecimalString()}</Text></Group>
                        {content}
                        {entry.kind === 'delete' && <Text size="xs" c="dimmed">Removed from effective state at this revision.</Text>}
                        <Group justify="space-between" align="center" gap="xs" wrap="wrap">{identity(entry.actorId, context)}<FinancialTimestamp value={entry.createdAt} /></Group>
                        {actions?.(entry)}
                    </Stack>
                </Card></Timeline.Item>;
            })}
        </Timeline>}
        {identities.unavailable && <Text c="dimmed" size="xs">Some names are unavailable. Financial history is unaffected.</Text>}
    </Stack>;
}
