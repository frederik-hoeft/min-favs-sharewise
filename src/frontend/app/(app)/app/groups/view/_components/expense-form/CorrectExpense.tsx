'use client';
import { writeEligibility } from '@/core/finance/financial-capabilities';
import { Alert, Anchor, Button, Card, Group, Stack, Text, Title } from '@mantine/core';
import Link from 'next/link';
import { useRouter, useSearchParams } from 'next/navigation';
import { useCallback, useState } from 'react';
import { useFinanceApi } from '@/app/use-finance-api';
import { classifyFinanceProblem, isFinanceEligibilityProblem } from '@/core/finance/finance-problems';
import type { ActorList, ExpenseDetail, ExpenseInput } from '@/core/finance/models';
import { expenseDetailHref, groupViewHref, parseEntityHistory } from '@/lib/navigation/group-routes';
import { useGroupAdmissionRevalidation } from '../../../_components/group-workspace-context';
import { useFinanceCaller, useFinancialReadContext } from '../finance-context';
import { FinanceFailure, FinanceLoading, WriteEligibilityNotice } from '../FinanceResourceState';
import { FinanceIdentity, useFinanceIdentities } from '../FinanceIdentity';
import { useFinanceResource } from '../use-finance-resource';
import { ExpenseForm } from './ExpenseForm';
import { FinanceAllocationList } from '../FinanceAllocationList';
import { expenseDraft, serverDraftErrors, type DraftErrors, type ExpenseDraft } from './expense-draft';
import { useFinancialEntityWrite } from '../use-financial-entity-write';
import styles from '../finance.module.scss';

interface CorrectionSource { detail: ExpenseDetail; actors: ActorList }
function useCorrectionLoader(expenseKey: string) {
    const api = useFinanceApi();
    const context = useFinancialReadContext();
    return useCallback(async (signal: AbortSignal): Promise<CorrectionSource> => {
        const detail = await api.getExpense(context, expenseKey, signal);
        signal.throwIfAborted();
        const actors = await api.listActors(context.groupId, signal);
        return { detail, actors };
    }, [api, context, expenseKey]);
}
function useCorrectionEligibility(source: CorrectionSource) {
    const context = useFinancialReadContext();
    const caller = useFinanceCaller();
    return writeEligibility(context, source.detail.state === 'open' ? source.actors.state : source.detail.state, source.actors.items, caller);
}
export function CorrectExpense() {
    const selection = parseEntityHistory(useSearchParams());
    const key = selection?.subject === 'expense' ? selection.key : undefined;
    return key ? <CorrectionResource key={key} expenseKey={key} /> : <FinanceFailure problem={{ kind: 'finance_expense_not_found' }} onRetry={() => {}} />;
}
function CorrectionResource({ expenseKey }: { expenseKey: string }) {
    const context = useFinancialReadContext();
    const load = useCorrectionLoader(expenseKey);
    const resource = useFinanceResource(load);
    if (resource.state.status === 'loading') return <FinanceLoading label="Loading expense for correction…" />;
    if (resource.state.status === 'failed') return <Stack>
        <FinanceFailure problem={resource.state.problem} onRetry={() => void resource.reload()} />
        {resource.state.problem.kind === 'denied' || resource.state.problem.kind === 'finance_expense_not_found'
            ? <Anchor component={Link} href={groupViewHref(context.groupId)}>Back to expenses</Anchor>
            : <Anchor component={Link} href={expenseDetailHref(context.groupId, expenseKey)}>Back to expense</Anchor>}
    </Stack>;
    return <CorrectionAdmission source={resource.state.data} reload={() => void resource.reload()} />;
}
function CorrectionAdmission({ source, reload }: { source: CorrectionSource; reload: () => void }) {
    const context = useFinancialReadContext();
    const caller = useFinanceCaller();
    const eligibility = useCorrectionEligibility(source);
    const href = expenseDetailHref(context.groupId, source.detail.expense.key);
    if (caller !== source.detail.expense.payerId || eligibility !== 'eligible') return <Stack>
        <Title order={2}>Correct expense</Title>
        {caller !== source.detail.expense.payerId ? <Alert role="alert">Only the original payer can correct this expense.</Alert> : <WriteEligibilityNotice eligibility={eligibility} onRetry={reload} />}
        <Anchor component={Link} href={href}>Back to expense</Anchor>
    </Stack>;
    return <CorrectionOwner source={source} />;
}

type Recovery = { kind: 'conflict' | 'unknown' | 'eligibility' | 'missing' | 'payer'; message: string; latest?: CorrectionSource };
function CorrectionOwner({ source }: { source: CorrectionSource }) {
    const context = useFinancialReadContext();
    const api = useFinanceApi();
    const router = useRouter();
    const revalidate = useGroupAdmissionRevalidation();
    const [current, setCurrent] = useState(source);
    const [initial, setInitial] = useState(() => expenseDraft(source.detail));
    const [formKey, setFormKey] = useState(0);
    const [reconcileEpoch, setReconcileEpoch] = useState(0);
    const [errors, setErrors] = useState<DraftErrors>();
    const [recovery, setRecovery] = useState<Recovery>();
    const [denied, setDenied] = useState(false);
    const write = useFinancialEntityWrite('expense');
    const load = useCorrectionLoader(source.detail.expense.key);
    const eligibility = useCorrectionEligibility(current);
    const payer = current.detail.expense.payerId;
    const caller = useFinanceCaller();
    const href = expenseDetailHref(context.groupId, source.detail.expense.key);
    function terminalDenial() { setDenied(true); setRecovery(undefined); revalidate(); }
    function reload(kind: Recovery['kind']) {
        write.startRecoveryRead(load, outcome => {
            if (outcome.status === 'rejected') {
                const problem = classifyFinanceProblem(outcome.error);
                if (problem.kind === 'denied') terminalDenial();
                else if (problem.kind === 'finance_expense_not_found') setRecovery({ kind: 'missing', message: kind === 'unknown' ? 'The correction outcome remains unknown; this expense no longer exists in the current ledger.' : 'This expense no longer exists in the current ledger. The draft cannot be submitted.' });
                else setRecovery({ kind, message: 'Current financial state could not be loaded. Refresh before continuing.' });
                return;
            }
            const latest = outcome.value;
            if (kind === 'payer' || latest.detail.expense.payerId !== caller) { setCurrent(latest); setRecovery({ kind: 'payer', message: 'Only the original payer may correct this expense.' }); return; }
            if (kind === 'unknown' || kind === 'conflict' || latest.detail.expense.change.revision.toString() !== current.detail.expense.change.revision.toString()) {
                setRecovery({ kind: kind === 'unknown' ? 'unknown' : 'conflict', message: 'Review the current committed version before deciding how to continue. Your draft has not been replaced.', latest });
            } else { setCurrent(latest); setRecovery(undefined); }
        });
    }
    function submit(input: ExpenseInput, draft: ExpenseDraft) {
        if (write.completed.current || recovery || eligibility !== 'eligible' || caller !== payer) return;
        write.operation.start('submit', () => api.correctExpense(context.groupId, current.detail.expense.key, { ...input, expectedRevision: current.detail.expense.change.revision }), outcome => {
            if (outcome.status === 'fulfilled') { write.commit(outcome.value, 'corrected'); return; }
            const problem = classifyFinanceProblem(outcome.error);
            if (problem.kind === 'denied') terminalDenial();
            else if (problem.kind === 'invalid') setErrors(serverDraftErrors(problem.error, draft));
            else if (problem.kind === 'finance_expense_version_conflict') setRecovery({ kind: 'conflict', message: 'Another change was committed to this expense. Reload the current version before reconciling your draft.' });
            else if (problem.kind === 'finance_expense_not_found') setRecovery({ kind: 'missing', message: 'This expense is no longer available. Your draft cannot be submitted.' });
            else if (problem.kind === 'finance_payer_required') { setRecovery({ kind: 'payer', message: 'Only the original payer may correct this expense.' }); reload('payer'); }
            else if (isFinanceEligibilityProblem(problem)) setRecovery({ kind: 'eligibility', message: 'Financial eligibility changed. Refresh the expense and current actors.' });
            else setRecovery({ kind: 'unknown', message: 'The correction outcome is unknown. Reload the expense before deciding whether to submit again.' });
        });
    }
    function accept(latest: CorrectionSource, discard: boolean) {
        setCurrent(latest); setRecovery(undefined); setErrors(undefined); setInitial(expenseDraft(latest.detail));
        if (discard) { setFormKey(key => key + 1); }
        else setReconcileEpoch(epoch => epoch + 1);
    }
    if (denied) return <FinanceFailure problem={{ kind: 'denied' }} onRetry={() => {}} />;
    const busy = write.operation.pending !== null || write.navigating;
    const latest = recovery?.latest;
    const recoveryPanel = <Stack gap="sm">
        <WriteEligibilityNotice eligibility={eligibility} onRetry={() => reload(recovery?.kind ?? 'eligibility')} />
        {recovery && <Alert role="alert" title={{ conflict: 'Expense version conflict', unknown: 'Correction outcome unknown', eligibility: 'Financial eligibility changed', missing: 'Expense unavailable', payer: 'Correction unavailable' }[recovery.kind]} variant="light"><Stack align="stretch" gap="sm">
            <Text size="sm">{recovery.message}</Text>
            {latest ? <>
                <VersionComparison original={current.detail} latest={latest.detail} />
                <Group gap="xs"><Button type="button" variant="outline" disabled={busy} onClick={() => accept(latest, false)}>Rebase my draft</Button><Button type="button" variant="default" disabled={busy} onClick={() => accept(latest, true)}>Discard draft and load current</Button></Group>
            </> : recovery.kind === 'missing' || recovery.kind === 'payer' ? <Anchor component={Link} href={groupViewHref(context.groupId)}>Return to expenses</Anchor> : <Button type="button" variant="default" loading={write.operation.pending === 'reload'} onClick={() => reload(recovery.kind)}>Load current expense</Button>}
        </Stack></Alert>}
    </Stack>;
    return <ExpenseForm key={formKey} title="Correct expense" submitLabel="Save changes" initial={initial} actors={current.actors.items} payer={payer} preceding={current.detail} reconcileEpoch={reconcileEpoch}
        busy={busy} submitting={write.operation.pending === 'submit'} blocked={!!recovery || eligibility !== 'eligible' || caller !== payer} recovery={recoveryPanel} serverErrors={errors}
        onDraftChange={() => setErrors(undefined)} onSubmit={submit} onCancel={() => router.replace(href)} />;
}
function VersionComparison({ original, latest }: { original: ExpenseDetail; latest: ExpenseDetail }) {
    const caller = useFinanceCaller();
    const identities = useFinanceIdentities([...original.actors, ...latest.actors].map(a => a.userId), caller);
    return <Stack gap="xs" aria-label="Committed expense versions">{[original, latest].map((data, i) => <Card key={i} padding="sm"><Stack gap="xs">
        <Text fw={600}>{i === 0 ? 'Originally loaded' : 'Current committed'} · revision {data.expense.change.revision.toDecimalString()}</Text>
        <Text className={styles.wrap}>{data.expense.name}</Text>
        {data.expense.description && <Text size="sm" className={styles.description}>{data.expense.description}</Text>}
        <Group justify="space-between"><FinanceIdentity userId={data.expense.payerId} identities={identities} distinguish /><Text fw={600} className={styles.amount}>{data.expense.total.toString()}</Text></Group>
        <Text size="sm">{data.expense.splitStrategy === 'equal' ? 'Equal split' : 'Fixed amounts'}</Text>
        <FinanceAllocationList distinguish label="Committed allocations" allocations={data.expense.allocations} actors={data.actors} identities={identities} />
    </Stack></Card>)}</Stack>;
}
