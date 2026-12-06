'use client';
import { Anchor, Stack, VisuallyHidden } from '@mantine/core';
import Link from 'next/link';
import { useSearchParams } from 'next/navigation';
import { useCallback } from 'react';
import { useFinanceApi } from '@/app/use-finance-api';
import { useFinancialReadContext } from './finance-context';
import { FinanceFailure, FinanceLoading } from './FinanceResourceState';
import { useFinanceResource } from './use-finance-resource';
import { JournalTimeline } from './JournalTimeline';
import { useHistoricalJournal } from './FinancialWorkspace';
import { historyHref, parseEntityHistory } from '@/lib/navigation/group-routes';
import type { EntityHistorySelection, JournalView } from '@/core/finance/models';
import type { Resource } from '@/lib/hooks/use-resource';
import type { FinanceProblem } from '@/core/finance/finance-problems';

export function FinancialHistory() {
    const query = useSearchParams();
    const selection = parseEntityHistory(query);
    const shared = useHistoricalJournal();
    const context = useFinancialReadContext();
    return <Stack gap="md"><VisuallyHidden component="h2">History</VisuallyHidden>
        {selection === null ? <FinanceFailure problem={{ kind: 'finance_invalid_revision' }} onRetry={() => {}} /> : selection ? <>
            <Anchor component={Link} size="sm" href={historyHref(context.groupId, context.maxRevision)}>Back to financial history</Anchor>
            <HistoryResource selection={selection} />
        </> : shared ? <HistoryContent resource={shared} /> : <HistoryResource />}
    </Stack>;
}
function HistoryResource({ selection }: { selection?: EntityHistorySelection }) {
    const context = useFinancialReadContext();
    const api = useFinanceApi();
    const subject = selection?.subject, key = selection?.key;
    const load = useCallback((signal: AbortSignal) => subject === 'expense' && key ? api.getExpenseHistory(context, key, signal) : subject === 'settlement' && key ? api.getSettlementHistory(context, key, signal) : api.getHistory(context, signal), [api, context, subject, key]);
    return <HistoryContent resource={useFinanceResource(load)} entity={selection !== undefined} />;
}
function HistoryContent({ resource, entity = false }: { resource: Resource<JournalView, FinanceProblem>; entity?: boolean }) {
    return resource.state.status === 'loading' ? <FinanceLoading label="Loading financial history…" /> : resource.state.status === 'failed' ? <FinanceFailure problem={resource.state.problem} onRetry={() => void resource.reload()} /> : <JournalTimeline data={resource.state.data} entity={entity} />;
}
