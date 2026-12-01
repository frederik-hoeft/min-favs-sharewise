'use client';
import { Anchor, Group, Stack, Text } from '@mantine/core';
import Link from 'next/link';
import { useSearchParams } from 'next/navigation';
import { useEffect } from 'react';
import { FinancialRevision } from '@/core/finance/identifiers';
import type { JournalView } from '@/core/finance/models';
import { historyHref } from '@/lib/navigation/group-routes';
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
    return <Stack gap="sm"><FinancialTimeline data={data} identify={!entity} actions={entry => <Group gap="sm" wrap="wrap">
        <Anchor component={Link} size="sm" href={historyHref(context.groupId, entry.revision, undefined, entry.revision)}>View group at this revision</Anchor>
        {!entity && entry.subject === 'settlement' && <Anchor component={Link} size="sm" href={historyHref(context.groupId, context.maxRevision, { subject: 'settlement', key: entry.settlement.key })}>Show settlement history</Anchor>}
        {!entity && entry.subject === 'expense' && <Anchor component={Link} size="sm" href={historyHref(context.groupId, context.maxRevision, { subject: 'expense', key: entry.expense.key })}>Show expense history</Anchor>}
    </Group>} />
        {!entity && <Stack id={`journal-revision-${initial.value}`} tabIndex={-1} gap="xs"><Text fw={600}>Initial financial state · Revision 0</Text><Anchor component={Link} size="sm" href={historyHref(context.groupId, initial, undefined, initial)}>View group at initial revision</Anchor></Stack>}
    </Stack>;
}
