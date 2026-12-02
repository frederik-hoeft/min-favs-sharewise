'use client';
import { Alert, Anchor, Button, Group, Stack, Text } from '@mantine/core';
import Link from 'next/link';
import { ArrowLeftIcon, ClockCounterClockwiseIcon } from '@phosphor-icons/react';
import { useRouter } from 'next/navigation';
import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from 'react';
import { useFinanceApi } from '@/app/use-finance-api';
import { FinancialRevision } from '@/core/finance/identifiers';
import type { JournalView } from '@/core/finance/models';
import { classifyFinanceProblem, type FinanceProblem } from '@/core/finance/finance-problems';
import { useResource, type Resource } from '@/lib/hooks/use-resource';
import { financeRoutes, financeSection, financeSectionHref, groupViewHref, historyHref, parseEntityHistory } from '@/lib/navigation/group-routes';
import { FinancialReadContextProvider, useFinancialReadContext } from './finance-context';
import { FinanceSectionNavigation } from './FinanceSectionNavigation';
import { FinanceFailure, FinanceLoading } from './FinanceResourceState';
import { useFinanceResource } from './use-finance-resource';
import { FinancialTimestamp } from './FinancialTimestamp';
import { focusJournalRevision } from './JournalTimeline';
import { FinancialLifecycle } from './FinancialLifecycle';
import { FinancialInteractionProvider } from './financial-interaction';

const HistoricalJournalContext = createContext<Resource<JournalView, FinanceProblem> | null>(null);
export function useHistoricalJournal() { return useContext(HistoricalJournalContext); }

export function FinancialWorkspace({ groupId, pathname, query, maxRevision, children }: {
    groupId: string; pathname: string; query: string; maxRevision: FinancialRevision | undefined | null; children: ReactNode;
}) {
    // Memoize the parsed coordinate by canonical token, not unrelated focus/query changes.
    const token = maxRevision?.value;
    const readContext = useMemo(() => ({ groupId, maxRevision: token === undefined ? undefined : FinancialRevision.parse(token) }), [groupId, token]);
    if (maxRevision === null) return <Stack><FinanceFailure problem={{ kind: 'finance_invalid_revision' }} onRetry={() => {}} /><Anchor component={Link} href={groupViewHref(groupId)}>Back to current</Anchor></Stack>;
    if (pathname === financeRoutes.history && parseEntityHistory(new URLSearchParams(query)) === null) return <Stack><Alert role="alert" title="Invalid history selection">Select only one valid financial entity.</Alert><Anchor component={Link} href={historyHref(groupId, maxRevision)}>Back to financial history</Anchor></Stack>;
    const mutation = pathname === financeRoutes.create || pathname === financeRoutes.edit || pathname === financeRoutes.settlementCreate || pathname === financeRoutes.settlementEdit;
    const selection = parseEntityHistory(new URLSearchParams(query));
    const validDetail = (pathname !== financeRoutes.detail || selection?.subject === 'expense') && (pathname !== financeRoutes.settlementDetail || selection?.subject === 'settlement');
    const section = financeSection(pathname);
    const content = maxRevision !== undefined && mutation
        ? <Stack><Anchor component={Link} href={financeSectionHref(section, groupId, maxRevision)}>Back to {section}</Anchor></Stack> : children;
    const entering = maxRevision === undefined && pathname === financeRoutes.expenses && new URLSearchParams(query).get('entry') === '1';
    return <FinancialReadContextProvider.Provider value={readContext}>
        <FinancialInteractionProvider key={`${groupId}:${token ?? "current"}`}>{entering ? <GroupEntry /> : maxRevision === undefined ? <CurrentWorkspace key="current" route={`${pathname}?${query}`} pathname={pathname} showLifecycle={!mutation && validDetail}>{content}</CurrentWorkspace> : <HistoricalWorkspace key={token} pathname={pathname} query={query}>{content}</HistoricalWorkspace>}</FinancialInteractionProvider>
    </FinancialReadContextProvider.Provider>;
}

/** Resolve the default only for explicit workspace entry, not tab links or deep links. */
function GroupEntry() {
    const { groupId } = useFinancialReadContext();
    const api = useFinanceApi();
    const { replace } = useRouter();
    const load = useCallback((signal: AbortSignal) => api.listActors(groupId, signal), [api, groupId]);
    // This is a navigation hint. The destination view owns admission and errors.
    const resource = useResource(load, classifyFinanceProblem);
    const state = resource.state;
    const destination = state.status === 'loading' ? undefined : financeSectionHref(state.status === 'ready' && state.data.state === 'closed' ? 'balances' : state.status === 'ready' && state.data.state === 'archived' ? 'history' : 'expenses', groupId);
    useEffect(() => { if (destination) replace(destination); }, [destination, replace]);
    return <FinanceLoading label="Opening financial workspace…" />;
}

function CurrentWorkspace({ route, pathname, showLifecycle, children }: { route: string; pathname: string; showLifecycle: boolean; children: ReactNode }) {
    const [generation, setGeneration] = useState(0);
    const { groupId } = useFinancialReadContext();
    return <Stack gap="md">
        {showLifecycle ? <FinancialLifecycle key={route} pathname={pathname} onReconcile={() => setGeneration(value => value + 1)} /> : <FinanceSectionNavigation groupId={groupId} pathname={pathname} />}
        <Stack key={generation} gap="md">{children}</Stack>
    </Stack>;
}

function HistoricalWorkspace({ pathname, query, children }: { pathname: string; query: string; children: ReactNode }) {
    const context = useFinancialReadContext();
    const api = useFinanceApi();
    const load = useCallback((signal: AbortSignal) => api.getHistory(context, signal), [api, context]);
    const journal = useFinanceResource(load);
    const revision = context.maxRevision;
    if (revision === undefined) throw new Error('Historical workspace requires an explicit bound');
    const currentQuery = new URLSearchParams(query);
    const alreadyFocusedJournal = pathname === financeRoutes.history && parseEntityHistory(currentQuery) === undefined && currentQuery.get('focusRevision') === revision.value;
    currentQuery.delete('maxRevision'); currentQuery.delete('focusRevision'); currentQuery.delete('entry');
    const current = `${pathname}?${currentQuery.toString()}`;
    if (journal.state.status === 'failed' && journal.state.problem.kind === 'denied') return <Stack gap="sm"><FinanceFailure problem={journal.state.problem} onRetry={() => {}} /><Group justify="flex-end"><Button component={Link} href={current} variant="default" size="sm" leftSection={<ArrowLeftIcon aria-hidden />}>Back to current</Button></Group></Stack>;
    const data = journal.state.status === 'ready' ? journal.state.data : undefined;
    const entry = data?.items.find(item => item.revision.value === revision.value);
    const initial = revision.value === '0000000000000000';
    const title = <Group component="span" justify="space-between" gap="xs" wrap="wrap">
        <span>Viewing historical data</span>
        {!initial && (entry ? <span style={{ fontWeight: 400 }}><FinancialTimestamp value={entry.createdAt} /></span> : <Text component="span" size="xs" c="dimmed" fw={400}>{journal.state.status === 'loading' ? 'Loading revision date…' : 'Revision date unavailable.'}</Text>)}
    </Group>;
    return <HistoricalJournalContext.Provider value={journal}><Stack gap="md">
        <Alert variant="light" title={title} role="status" styles={{ label: { width: '100%', whiteSpace: 'normal' } }}><Stack gap="sm">
            <Text size="sm">You are viewing {initial ? 'the initial financial state (revision 0)' : `the group’s financial state at revision ${revision.toDecimalString()}`}{data ? `, when the group was ${data.state}` : ''}. Financial records are read-only.</Text>
            <Group justify="flex-end" gap="xs" wrap="wrap"><Button component={Link} href={current} variant="default" size="sm" leftSection={<ArrowLeftIcon aria-hidden />}>Back to current</Button><Button component={Link} href={historyHref(context.groupId, revision, undefined, revision)} variant="default" size="sm" leftSection={<ClockCounterClockwiseIcon aria-hidden />} onClick={event => {
                if (alreadyFocusedJournal && event.button === 0 && !event.ctrlKey && !event.metaKey && !event.shiftKey && !event.altKey && focusJournalRevision(revision.value)) event.preventDefault();
            }}>Show in history</Button>
                {journal.state.status === 'failed' && <Button type="button" variant="default" size="sm" onClick={() => void journal.reload()}>Retry revision information</Button>}
            </Group>
        </Stack></Alert>
        <FinanceSectionNavigation groupId={context.groupId} pathname={pathname} />
        {children}
    </Stack></HistoricalJournalContext.Provider>;
}
