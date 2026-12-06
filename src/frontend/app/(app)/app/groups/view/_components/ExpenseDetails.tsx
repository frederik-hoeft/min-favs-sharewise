'use client';
import { writeEligibility } from '@/core/finance/financial-capabilities';
import { Alert, Anchor, Card, Divider, Group, Stack, Text, Title } from '@mantine/core';
import { ArrowLeftIcon } from '@phosphor-icons/react';
import Link from 'next/link';
import { useSearchParams } from 'next/navigation';
import { useCallback, useMemo, useState } from 'react';
import { useGroupAdmissionRevalidation, useGroupDraftGuard } from '../../_components/group-workspace-context';
import { useFinanceApi } from '@/app/use-finance-api';
import type { ExpenseDetail } from '@/core/finance/models';
import { sumAllocations } from '@/core/finance/splitting';
import { isFinanceEligibilityProblem, type FinanceProblem } from '@/core/finance/finance-problems';
import { ExpenseActions } from './ExpenseActions';
import { FinanceAllocationList } from './FinanceAllocationList';
import { groupViewHref, historyHref, parseEntityHistory } from '@/lib/navigation/group-routes';
import { FinanceIdentity, FinanceIdentityReference, useFinanceIdentities } from './FinanceIdentity';
import { useFinanceCaller, useFinancialReadContext } from './finance-context';
import { FinanceFailure, FinanceLoading, WriteEligibilityNotice } from './FinanceResourceState';
import { useFinanceResource } from './use-finance-resource';
import styles from './finance.module.scss';
import { FinancialTimestamp } from './FinancialTimestamp';
import { JournalTimeline } from './JournalTimeline';
import { useFinancialInteraction, type FinancialInteraction } from './financial-interaction';

export function ExpenseDetails() {
    const selection = parseEntityHistory(useSearchParams());
    const key = selection?.subject === 'expense' ? selection.key : undefined;
    const context = useFinancialReadContext();
    return <Stack gap="md">
        <Anchor component={Link} href={groupViewHref(context.groupId, context.maxRevision)} size="sm"><Group gap="xs" wrap="nowrap"><ArrowLeftIcon aria-hidden />Back to expenses</Group></Anchor>
        {key ? <DetailResource key={key} expenseKey={key} /> : <FinanceFailure problem={{ kind: 'finance_expense_not_found' }} onRetry={() => {}} />}
    </Stack>;
}
function DetailResource({ expenseKey }: { expenseKey: string }) {
    const context = useFinancialReadContext();
    const api = useFinanceApi();
    const load = useCallback((signal: AbortSignal) => api.getExpense(context, expenseKey, signal), [api, context, expenseKey]);
    const resource = useFinanceResource(load);
    const revalidate = useGroupAdmissionRevalidation();
    const interaction = useFinancialInteraction();
    useGroupDraftGuard(false, interaction.held);
    const [denied, setDenied] = useState(false);
    const [removalNotice, setRemovalNotice] = useState<string>();
    const [payerDenied, setPayerDenied] = useState(false);
    async function removalFailure(problem: FinanceProblem) {
        if (problem.kind === 'denied') { setDenied(true); revalidate(); return; }
        if (problem.kind === 'finance_payer_required') setPayerDenied(true);
        setRemovalNotice(problem.kind === 'finance_expense_version_conflict' ? 'The expense changed. Review its current version and confirm removal again if appropriate.'
            : problem.kind === 'finance_expense_not_found' ? 'The expense is no longer available.'
            : problem.kind === 'finance_payer_required' ? 'Only the original payer can remove this expense.'
            : isFinanceEligibilityProblem(problem) ? 'Financial eligibility changed. Current state has been requested.'
            : 'The removal outcome is unknown. Current state has been requested; review it before confirming another removal.');
        await resource.reload();
    }
    if (denied) return <FinanceFailure problem={{ kind: 'denied' }} onRetry={() => {}} />;
    if (resource.state.status === 'loading') return <FinanceLoading label="Loading expense…" />;
    if (resource.state.status === 'failed') return <Stack>{resource.state.problem.kind !== 'denied' && removalNotice && <Alert role="alert">{removalNotice}</Alert>}<FinanceFailure problem={resource.state.problem} onRetry={() => void resource.reload()} />{resource.state.problem.kind === 'finance_expense_not_found' && <Anchor component={Link} href={historyHref(context.groupId, context.maxRevision, { subject: 'expense', key: expenseKey })}>View expense history</Anchor>}</Stack>;
    return <Stack gap="sm">{removalNotice && <Alert role="alert">{removalNotice}</Alert>}<DetailContent data={resource.state.data} reload={() => void resource.reload()} interaction={interaction} onRemovalFailure={removalFailure} payerDenied={payerDenied} /></Stack>;
}
function DetailContent({ data, reload, interaction, onRemovalFailure, payerDenied }: { data: ExpenseDetail; reload: () => void; interaction: FinancialInteraction; onRemovalFailure: (problem: FinanceProblem) => Promise<void>; payerDenied: boolean }) {
    const { expense, actors } = data;
    const context = useFinancialReadContext();
    const caller = useFinanceCaller();
    const identities = useFinanceIdentities(actors.map(actor => actor.userId), caller);
    const status = new Map(actors.map(actor => [actor.userId, actor.status]));
    const eligibility = writeEligibility(context, data.state, actors, caller);
    const allocated = sumAllocations(expense.allocations, expense.total.currency);
    const api = useFinanceApi();
    const historyContext = useMemo(() => ({ groupId: data.groupId, maxRevision: data.revision }), [data.groupId, data.revision]);
    const loadHistory = useCallback((signal: AbortSignal) => api.getExpenseHistory(historyContext, expense.key, signal), [api, historyContext, expense.key]);
    const history = useFinanceResource(loadHistory);
    if (history.state.status === 'failed' && history.state.problem.kind === 'denied') return <FinanceFailure problem={history.state.problem} onRetry={() => {}} />;
    return <Stack gap="md">
        <WriteEligibilityNotice eligibility={eligibility} onRetry={reload} />
        <Card padding="lg"><Stack gap="md">
            <Group justify="space-between" align="flex-start" wrap="wrap"><Title order={2} className={styles.wrap}>{expense.name}</Title>{!payerDenied && eligibility === 'eligible' && caller === expense.payerId && <ExpenseActions interaction={interaction} data={data} onFailure={onRemovalFailure} />}</Group>
            <Title order={3} size="h2" className={styles.amount}>{expense.total.toString()}</Title>
            {expense.description && <Text className={styles.description}>{expense.description}</Text>}
            <Divider />
            <Group justify="space-between" align="flex-start" wrap="wrap">
                <Stack gap="xs" className={styles.identity}><Text c="dimmed" size="sm">Paid by</Text><FinanceIdentity userId={expense.payerId} identities={identities} status={status.get(expense.payerId)} wrapName /></Stack>
                <Stack gap="xs"><Text c="dimmed" size="sm">Split strategy</Text><Text fw={600}>{expense.splitStrategy === 'equal' ? 'Equal split' : 'Fixed amounts'}</Text></Stack>
            </Group>
            <Divider />
            <Title order={3} size="h4">Allocations</Title>
            <FinanceAllocationList label="Allocations" allocations={expense.allocations} actors={actors} identities={identities} /><Divider />
            <Group justify="space-between" wrap="wrap"><Text fw={600}>Total allocated</Text><Text fw={700} className={styles.amount}>{allocated.toString()}</Text></Group>
            <Text component="div" size="sm"><Text component="span" inherit c="dimmed">Last modified by</Text>{' '}<FinanceIdentityReference userId={expense.change.actorId} identities={identities} status={status.get(expense.change.actorId)} /></Text>
            <Group justify="space-between" wrap="wrap"><Text size="sm" c="dimmed">Expense version: revision {expense.change.revision.toDecimalString()}</Text><FinancialTimestamp value={expense.change.createdAt} /></Group>
        </Stack></Card>
        <Stack gap="sm"><Title order={3} size="h4">Expense history</Title>
            {history.state.status === 'loading' ? <FinanceLoading label="Loading expense history…" /> : history.state.status === 'failed' ? <FinanceFailure problem={history.state.problem} onRetry={() => void history.reload()} /> : <JournalTimeline data={history.state.data} entity />}
        </Stack>
    </Stack>;
}
