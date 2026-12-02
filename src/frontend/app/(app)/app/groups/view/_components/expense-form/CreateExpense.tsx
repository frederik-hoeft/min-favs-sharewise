'use client';
import { writeEligibility } from '@/core/finance/financial-capabilities';
import { assertUniqueBy } from '@/lib/collections';
import { Alert, Button, Card, Group, Stack, Text, Title } from '@mantine/core';
import { useRouter } from 'next/navigation';
import { useCallback, useState } from 'react';
import { useFinanceApi } from '@/app/use-finance-api';
import { classifyFinanceProblem, isFinanceEligibilityProblem } from '@/core/finance/finance-problems';
import type { ActorList, ExpenseInput, ExpenseList } from '@/core/finance/models';
import { groupViewHref } from '@/lib/navigation/group-routes';
import { useGroupAdmissionRevalidation } from '../../../_components/group-workspace-context';
import { useFinanceCaller, useFinancialReadContext } from '../finance-context';
import { FinanceFailure, FinanceLoading, WriteEligibilityNotice } from '../FinanceResourceState';
import { useFinanceResource } from '../use-finance-resource';
import { ExpenseForm } from './ExpenseForm';
import { useFinancialEntityWrite } from '../use-financial-entity-write';
import { newDraft, serverDraftErrors, type DraftErrors, type ExpenseDraft } from './expense-draft';
import styles from '../finance.module.scss';

export function CreateExpense() {
    const context = useFinancialReadContext();
    const api = useFinanceApi();
    const load = useCallback((signal: AbortSignal) => api.listActors(context.groupId, signal), [api, context.groupId]);
    const resource = useFinanceResource(load);
    const caller = useFinanceCaller();
    if (resource.state.status === 'loading') return <FinanceLoading label="Loading financial actors…" />;
    if (resource.state.status === 'failed') return <FinanceFailure problem={resource.state.problem} onRetry={() => void resource.reload()} />;
    const actors = resource.state.data;
    const eligibility = writeEligibility(context, actors.state, actors.items, caller);
    if (eligibility !== 'eligible' || !caller) return <Stack><Title order={2}>New expense</Title><WriteEligibilityNotice eligibility={eligibility} onRetry={() => void resource.reload()} /></Stack>;
    return <CreateExpenseOwner initialActors={actors} payer={caller} />;
}

type Recovery = { kind: 'eligibility' | 'unknown'; message: string; ledger?: ExpenseList };
function CreateExpenseOwner({ initialActors, payer }: { initialActors: ActorList; payer: string }) {
    const context = useFinancialReadContext();
    const api = useFinanceApi();
    const router = useRouter();
    const revalidate = useGroupAdmissionRevalidation();
    const [initial] = useState(() => newDraft(initialActors.items));
    const [actors, setActors] = useState(initialActors);
    const [errors, setErrors] = useState<DraftErrors>();
    const [recovery, setRecovery] = useState<Recovery>();
    const [denied, setDenied] = useState(false);
    const write = useFinancialEntityWrite('expense');
    const { completed, navigating, operation } = write;
    const eligibility = writeEligibility(context, actors.state, actors.items, payer);
    function terminalDenial() { setDenied(true); setRecovery(undefined); revalidate(); }
    function reload(kind: Recovery['kind']) {
        write.startRecoveryRead(async signal => {
            const actors = await api.listActors(context.groupId, signal);
            signal.throwIfAborted();
            const ledger = kind === 'unknown' ? await api.listExpenses(context, signal) : undefined;
            return { actors, ledger };
        }, outcome => {
            if (outcome.status === 'fulfilled') {
                setActors(outcome.value.actors);
                setRecovery(kind === 'unknown' ? { kind, ledger: outcome.value.ledger, message: 'The current ledger has been reloaded. A matching expense does not prove which request created it.' } : undefined);
            } else {
                const problem = classifyFinanceProblem(outcome.error);
                if (problem.kind === 'denied') terminalDenial();
                else setRecovery({ kind, message: 'Current financial state could not be loaded. Try refreshing before making another change.' });
            }
        });
    }
    function submit(input: ExpenseInput, draft: ExpenseDraft) {
        if (completed.current || recovery || eligibility !== 'eligible') return;
        operation.start('submit', () => api.createExpense(context.groupId, input), outcome => {
            if (outcome.status === 'fulfilled') {
                write.commit(outcome.value, 'created');
                return;
            }
            const problem = classifyFinanceProblem(outcome.error);
            if (problem.kind === 'denied') terminalDenial();
            else if (problem.kind === 'invalid') setErrors(serverDraftErrors(problem.error, draft));
            else if (isFinanceEligibilityProblem(problem)) {
                setRecovery({ kind: 'eligibility', message: 'Financial eligibility changed. Refresh current actors before continuing.' });
            } else {
                setRecovery({ kind: 'unknown', message: 'The outcome of this expense creation is unknown. Refresh the ledger before deciding whether to submit again.' });
            }
        });
    }
    if (denied) return <FinanceFailure problem={{ kind: 'denied' }} onRetry={() => {}} />;
    if (recovery?.ledger) assertUniqueBy(recovery.ledger.items, item => item.key, 'Recovery ledger');
    const recoveryPanel = <Stack gap="sm">
        <WriteEligibilityNotice eligibility={eligibility} onRetry={() => reload(recovery?.kind ?? 'eligibility')} />
        {recovery && <Alert role="alert" title={recovery.kind === 'unknown' ? 'Creation outcome unknown' : 'Financial eligibility changed'} variant="light"><Stack gap="sm" align="flex-start">
            <Text size="sm">{recovery.message}</Text>
            {!recovery.ledger ? <Button type="button" variant="default" loading={operation.pending === 'reload'} onClick={() => reload(recovery.kind)}>Refresh {recovery.kind === 'unknown' ? 'ledger' : 'financial actors'}</Button> : <>
                <Card padding="sm" w="100%"><Stack gap="xs"><Text fw={600}>Current expenses · revision {recovery.ledger.revision.toDecimalString()}</Text>
                    {recovery.ledger.items.length === 0 ? <Text size="sm">No expenses recorded.</Text> : recovery.ledger.items.map(item => <Group key={item.key} justify="space-between" wrap="wrap"><Text size="sm" className={styles.wrap}>{item.name}</Text><Text size="sm" fw={600}>{item.total.toString()}</Text></Group>)}</Stack></Card>
                <Button type="button" variant="outline" disabled={eligibility !== 'eligible'} onClick={() => { if (window.confirm('The previous request may have committed. Continue editing and allow a new expense submission?')) setRecovery(undefined); }}>Continue editing after review</Button>
            </>}
        </Stack></Alert>}
    </Stack>;
    return <ExpenseForm title="New expense" submitLabel="Create expense" initial={initial} actors={actors.items} payer={payer}
        busy={operation.pending !== null || navigating} submitting={operation.pending === 'submit'} blocked={!!recovery || eligibility !== 'eligible'} recovery={recoveryPanel} serverErrors={errors}
        onDraftChange={() => setErrors(undefined)} onSubmit={submit} onCancel={() => router.replace(groupViewHref(context.groupId))} />;
}
