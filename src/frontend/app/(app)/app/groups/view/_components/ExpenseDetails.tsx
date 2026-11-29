'use client';
import { Alert, Anchor, Card, Divider, Group, Stack, Text, Title } from '@mantine/core';
import { ArrowLeftIcon, ClockCounterClockwiseIcon } from '@phosphor-icons/react';
import Link from 'next/link';
import { useRouter, useSearchParams } from 'next/navigation';
import { useCallback, useEffect, useRef, useState } from 'react';
import { useFinancialAcknowledgment, useGroupAdmissionRevalidation } from '../../_components/group-workspace-context';
import { useFinanceApi } from '@/app/use-finance-api';
import { isCanonicalUuid } from '@/core/finance/identifiers';
import type { ExpenseDetail } from '@/core/finance/models';
import { Money } from '@/core/finance/money';
import { isFinanceEligibilityProblem, type FinanceProblem } from '@/core/finance/finance-problems';
import { ExpenseActions } from './ExpenseActions';
import { FinanceAllocationList } from './FinanceAllocationList';
import { groupViewHref } from '@/lib/navigation/group-routes';
import { FinanceIdentity, useFinanceIdentities } from './FinanceIdentity';
import { useFinanceCaller, useFinancialReadContext } from './finance-context';
import { FinanceFailure, FinanceLoading, WriteEligibilityNotice, writeEligibility } from './FinanceResourceState';
import { useFinanceResource } from './use-finance-resource';
import styles from './finance.module.scss';

export function ExpenseDetails() {
    const key = useSearchParams().get('expenseKey');
    const context = useFinancialReadContext();
    return <Stack gap="md">
        <Anchor component={Link} href={groupViewHref(context.groupId)} size="sm"><Group gap="xs" wrap="nowrap"><ArrowLeftIcon aria-hidden />Back to expenses</Group></Anchor>
        {isCanonicalUuid(key) ? <DetailResource key={key} expenseKey={key} /> : <FinanceFailure problem={{ kind: 'finance_expense_not_found' }} onRetry={() => {}} />}
    </Stack>;
}
function DetailResource({ expenseKey }: { expenseKey: string }) {
    const context = useFinancialReadContext();
    const api = useFinanceApi();
    const load = useCallback((signal: AbortSignal) => api.getExpense(context, expenseKey, signal), [api, context, expenseKey]);
    const resource = useFinanceResource(load);
    const router = useRouter();
    const { acknowledgment, publish } = useFinancialAcknowledgment();
    const [committed] = useState(() => acknowledgment?.key === expenseKey && (acknowledgment.operation === 'created' || acknowledgment.operation === 'corrected') ? acknowledgment : null);
    useEffect(() => { if (committed) publish(null); }, [committed, publish]);
    const redirected = useRef(false);
    const revalidate = useGroupAdmissionRevalidation();
    const [denied, setDenied] = useState(false);
    const [removalNotice, setRemovalNotice] = useState<string>();
    const [payerDenied, setPayerDenied] = useState(false);
    function removalFailure(problem: FinanceProblem) {
        if (problem.kind === 'denied') { setDenied(true); revalidate(); return; }
        if (problem.kind === 'finance_payer_required') setPayerDenied(true);
        setRemovalNotice(problem.kind === 'finance_expense_version_conflict' ? 'The expense changed. Review its current version and confirm removal again if appropriate.'
            : problem.kind === 'finance_expense_not_found' ? 'The expense is no longer available.'
            : problem.kind === 'finance_payer_required' ? 'Only the original payer can remove this expense.'
            : isFinanceEligibilityProblem(problem) ? 'Financial eligibility changed. Current state has been requested.'
            : 'The removal outcome is unknown. Current state has been requested; review it before confirming another removal.');
        void resource.reload();
    }
    const disappeared = committed && resource.state.status === 'failed' && resource.state.problem.kind === 'finance_expense_not_found';
    useEffect(() => { if (disappeared && !redirected.current) { redirected.current = true; publish({ ...committed, operation: 'missing' }); router.replace(groupViewHref(context.groupId)); } }, [disappeared, committed, publish, router, context.groupId]);
    if (denied) return <FinanceFailure problem={{ kind: 'denied' }} onRetry={() => {}} />;
    if (disappeared) return <FinanceLoading label="Returning to expenses…" />;
    if (resource.state.status === 'loading') return <FinanceLoading label="Loading expense…" />;
    if (resource.state.status === 'failed') return <Stack>{resource.state.problem.kind !== 'denied' && removalNotice && <Alert role="alert">{removalNotice}</Alert>}<FinanceFailure problem={resource.state.problem} onRetry={() => void resource.reload()} /></Stack>;
    if (committed && resource.state.data.expense.revision.compareTo(committed.revision) < 0) return <Stack><Alert role="alert">The write was committed, but the loaded expense is older than its acknowledged version.</Alert><FinanceFailure problem={{ kind: 'unavailable' }} onRetry={() => void resource.reload()} /></Stack>;
    return <Stack gap="sm">{removalNotice && <Alert role="alert">{removalNotice}</Alert>}{committed && <Alert variant="light" role="status">Expense {committed.operation}.{resource.state.data.expense.revision.compareTo(committed.revision) > 0 ? ' It has changed since your write; the latest committed version is shown.' : ''}</Alert>}<DetailContent data={resource.state.data} reload={() => void resource.reload()} onRemovalFailure={removalFailure} payerDenied={payerDenied} /></Stack>;
}
function DetailContent({ data, reload, onRemovalFailure, payerDenied }: { data: ExpenseDetail; reload: () => void; onRemovalFailure: (problem: FinanceProblem) => void; payerDenied: boolean }) {
    const { expense, actors } = data;
    const context = useFinancialReadContext();
    const caller = useFinanceCaller();
    const identities = useFinanceIdentities(actors.map(actor => actor.userId), caller);
    const status = new Map(actors.map(actor => [actor.userId, actor.status]));
    const eligibility = writeEligibility(context, data.state, actors, caller);
    const allocated = expense.allocations.reduce((sum, allocation) => sum.add(allocation.amount), new Money(BigInt(0), expense.total.currency));
    return <Stack gap="md">
        <WriteEligibilityNotice eligibility={eligibility} onRetry={reload} />
        <Card padding="lg"><Stack gap="md">
            <Group justify="space-between" align="flex-start" wrap="wrap"><Title order={2} className={styles.wrap}>{expense.name}</Title>{!payerDenied && eligibility === 'eligible' && caller === expense.payerId && <ExpenseActions data={data} onFailure={onRemovalFailure} />}</Group>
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
            <Text size="sm" c="dimmed">Expense version: revision {expense.revision.toString()}</Text>
        </Stack></Card>
        <Card padding="md"><Group wrap="nowrap" align="flex-start"><ClockCounterClockwiseIcon size={24} aria-hidden /><Stack gap={2}>
            <Text fw={600}>Expense history</Text><Text size="sm" c="dimmed">Expense-specific history will be available in a later update.</Text>
        </Stack></Group></Card>
    </Stack>;
}
