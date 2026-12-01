'use client';
import { Anchor, Menu, Stack, Text } from '@mantine/core';
import Link from 'next/link';
import { useSearchParams } from 'next/navigation';
import { useEffect } from 'react';
import { FinancialRevision } from '@/core/finance/identifiers';
import type { JournalEntry, JournalView } from '@/core/finance/models';
import { expenseDetailHref, historyHref, settlementDetailHref } from '@/lib/navigation/group-routes';
import { useFinancialReadContext } from './finance-context';
import { FinancialTimeline } from './FinancialTimeline';

const initial = FinancialRevision.parse('0000000000000000');
export function focusJournalRevision(revision: string): boolean {
    if (!/^[0-7][0-9a-f]{15}$/.test(revision)) return false;
    const target = document.getElementById(`journal-revision-${revision}`);
    if (!target) return false;
    target.focus();
    return true;
}
export function JournalTimeline({ data, entity = false }: { data: JournalView; entity?: boolean }) {
    const context = useFinancialReadContext();
    const focus = useSearchParams().get('focusRevision');
    // A standalone focus hint does not select or alter the requested financial projection.
    useEffect(() => {
        if (!entity && focus) focusJournalRevision(focus);
    }, [data, entity, focus]);
    // The complete journal prefix is ordered newest-first. Use the latest change per
    // logical identity, not the operation on the individual card, to choose the action.
    const latest = new Map<string, JournalEntry['kind']>();
    const entityKey = (entry: JournalEntry) => entry.subject === 'expense' ? `expense:${entry.expense.key}` : entry.subject === 'settlement' ? `settlement:${entry.settlement.key}` : undefined;
    if (!entity) for (const entry of data.items) {
        const key = entityKey(entry);
        if (key !== undefined && !latest.has(key)) latest.set(key, entry.kind);
    }
    function entityAction(entry: JournalEntry) {
        if (entity || entry.subject === 'group') return null;
        const key = entry.subject === 'expense' ? entry.expense.key : entry.settlement.key;
        const removed = latest.get(`${entry.subject}:${key}`) === 'delete';
        const href = removed ? historyHref(context.groupId, context.maxRevision, { subject: entry.subject, key })
            : entry.subject === 'expense' ? expenseDetailHref(context.groupId, key, context.maxRevision) : settlementDetailHref(context.groupId, key, context.maxRevision);
        return <Menu.Item component={Link} href={href}>{removed ? `Show ${entry.subject} history` : `View ${entry.subject} details`}</Menu.Item>;
    }
    return <Stack gap="sm"><FinancialTimeline data={data} identify={!entity} actions={entry => <>
        <Menu.Item component={Link} href={historyHref(context.groupId, entry.revision, undefined, entry.revision)}>View group at this revision</Menu.Item>
        {entityAction(entry)}
    </>} />
        {!entity && <Stack id={`journal-revision-${initial.value}`} tabIndex={-1} gap="xs"><Text fw={600}>Initial financial state · Revision 0</Text><Anchor component={Link} size="sm" href={historyHref(context.groupId, initial, undefined, initial)}>View group at initial revision</Anchor></Stack>}
    </Stack>;
}
