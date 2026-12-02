'use client';
import { assertUniqueBy } from '@/lib/collections';
import { ActionIcon, Card, Group, Menu, Stack, Text, Timeline, Title } from '@mantine/core';
import { ClockCounterClockwiseIcon, DotsThreeIcon, PencilSimpleIcon, PlusCircleIcon, TrashIcon } from '@phosphor-icons/react';
import type { ReactNode } from 'react';
import type { EntityChangeKind, FinancialState, JournalEntry, JournalView } from '@/core/finance/models';
import { useFinanceIdentities, type FinanceIdentities } from './FinanceIdentity';
import { CompactUserIdentity } from '@/components/participants/CompactUserIdentity';
import { UserIdentityReference } from '@/components/participants/UserIdentityReference';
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
function reference(id: string, context: PresentationContext) {
    const { identities } = context;
    return <UserIdentityReference userId={id} profile={identities.values.get(id)} own={id === identities.callerId} />;
}

/** Keep prose naturally wrapping and amounts independently right-aligned. */
function HistoryNarrative({ children, amount }: { children: ReactNode; amount?: string }) {
    return <Group justify="space-between" align="baseline" wrap="wrap" gap="xs">
        <Text component="div" size="sm" className={styles.historyNarrative}>{children}</Text>
        {amount !== undefined && <Text fw={600} className={styles.historyAmount}>{amount}</Text>}
    </Group>;
}
const expenseVerbs = { create: 'created an expense for', update: 'corrected the expense', delete: 'removed the expense' } satisfies Record<EntityChangeKind, string>;
const settlementVerbs = { create: 'recorded a settlement payment', update: 'corrected the reported settlement', delete: 'removed the reported settlement' } satisfies Record<EntityChangeKind, string>;
const stateLabels = { open: 'Open', closed: 'Closed', archived: 'Archived' } satisfies Record<FinancialState, string>;
const renderers = {
    expense: (entry, context) => ({ operation: `Expense ${operationLabels[entry.kind]}`, content: <HistoryNarrative amount={entry.expense.total.toString()}>
        {reference(entry.actorId, context)} {expenseVerbs[entry.kind]} “<bdi>{entry.expense.name}</bdi>” {entry.kind === 'create' ? 'that was paid by' : 'paid by'} {reference(entry.expense.payerId, context)}.
    </HistoryNarrative> }),
    settlement: (entry, context) => ({ operation: `Settlement ${entry.kind === 'create' ? 'recorded' : operationLabels[entry.kind]}`, content: <HistoryNarrative amount={entry.settlement.amount.toString()}>
        {reference(entry.actorId, context)} {settlementVerbs[entry.kind]} from {reference(entry.settlement.senderId, context)} to {reference(entry.settlement.recipientId, context)}.
    </HistoryNarrative> }),
    group: (entry, context) => ({ operation: `Group state changed to ${entry.newState}`, content: <HistoryNarrative>
        {reference(entry.actorId, context)} changed the financial group state {context.previousState ? `from ${stateLabels[context.previousState]} to` : 'to'} {stateLabels[entry.newState]}.
    </HistoryNarrative> }),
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
                return <Timeline.Item key={entry.revision.toString()} role="listitem" bullet={<Icon size={16} aria-hidden />}><Card padding="md" radius="lg" id={identify ? `journal-revision-${entry.revision.value}` : undefined} tabIndex={identify ? -1 : undefined}>
                    <Stack gap="xs" className={styles.historyEntry}>
                        <Group justify="space-between" wrap="nowrap" align="flex-start" gap="xs"><Text fw={650} className={styles.wrap}>{operation}</Text><Group gap={4} wrap="nowrap" className={styles.historyControls}><Text size="xs" c="dimmed" className={styles.amount}>Revision {entry.revision.toDecimalString()}</Text>
                            {actions && <Menu position="bottom-end" width={220}><Menu.Target><ActionIcon variant="subtle" color="gray" size="sm" aria-label={`History actions for revision ${entry.revision.toDecimalString()}`}><DotsThreeIcon size={20} weight="bold" aria-hidden /></ActionIcon></Menu.Target><Menu.Dropdown>{actions(entry)}</Menu.Dropdown></Menu>}
                        </Group></Group>
                        {content}
                        <Group justify="space-between" align="center" gap="xs" wrap="wrap">{identity(entry.actorId, context)}<FinancialTimestamp value={entry.createdAt} /></Group>
                    </Stack>
                </Card></Timeline.Item>;
            })}
        </Timeline>}
        {identities.unavailable && <Text c="dimmed" size="xs">Some names are unavailable. Financial history is unaffected.</Text>}
    </Stack>;
}
