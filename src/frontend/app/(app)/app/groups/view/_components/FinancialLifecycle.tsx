'use client';
import { Alert, Anchor, Badge, Button, Group, Menu, Stack, Text, VisuallyHidden } from '@mantine/core';
import { CaretDownIcon } from '@phosphor-icons/react';
import Link from 'next/link';
import { useCallback, useEffect, useRef, useState } from 'react';
import { useFinanceApi } from '@/app/use-finance-api';
import { availableTransitions, writeEligibility } from '@/core/finance/financial-capabilities';
import { classifyFinanceProblem, type FinanceProblem } from '@/core/finance/finance-problems';
import type { ActorList, BalanceView, FinancialState, Snapshot } from '@/core/finance/models';
import type { Money } from '@/core/finance/money';
import { ConfirmationDialog } from '@/components/feedback/ConfirmationDialog';
import { useResource } from '@/lib/hooks/use-resource';
import { useExclusiveOperation } from '@/lib/hooks/use-exclusive-operation';
import { financeSectionHref } from '@/lib/navigation/group-routes';
import { useGroupAdmissionRevalidation, useGroupDraftGuard, useGroupWorkspace } from '../../_components/group-workspace-context';
import { useFinanceCaller, useFinancialReadContext } from './finance-context';
import { FinanceSectionNavigation } from './FinanceSectionNavigation';
import styles from './finance.module.scss';
import { useFinancialInteraction } from './financial-interaction';

const labels = { open: 'Open', closed: 'Closed', archived: 'Archived' } as const;
const actions = { open: 'Reopen financial group', closed: 'Close financial group', archived: 'Archive financial group' } as const;
const explanations = { open: 'Expenses and settlements can be changed.', closed: 'Expenses are read-only. Settlements remain available.', archived: 'All financial records are read-only.' } as const;
const effects = { open: 'Expense changes become available again. Existing settlements remain effective.', closed: 'Expense creation, correction and removal are frozen. Participants can continue recording settlements. An administrator can reopen the financial group later.', archived: 'Archiving is permanent. No financial records can be added, changed or removed. Authorized readers retain access to history.' } as const;

function failureMessage(problem: FinanceProblem): string {
    switch (problem.kind) {
        case 'finance_group_revision_conflict': return 'The financial group changed. Review the current state before confirming another transition.';
        case 'finance_invalid_transition':
        case 'finance_group_archived': return 'That transition is no longer available. Review the current financial state.';
        case 'finance_group_unsettled': return 'The financial group cannot be archived while balances remain unsettled.';
        case 'finance_authority_unavailable': return 'Current administrator authority could not be verified. No transition was made. Try again after reviewing the current state.';
        case 'finance_actor_inactive':
        case 'finance_actor_not_ready':
        case 'finance_group_not_ready': return 'Financial eligibility changed. Review the current state before trying again.';
        case 'denied': return 'You no longer have permission for this transition.';
        case 'invalid': return 'The transition request was rejected.';
        default: return 'The transition outcome is unknown. Review the current financial state before trying again.';
    }
}

/** A current read-only header resource is independent of the active view's financial projection. */
export function FinancialLifecycle({ pathname, onReconcile }: { pathname: string; onReconcile: () => void }) {
    const context = useFinancialReadContext();
    const api = useFinanceApi();
    const caller = useFinanceCaller();
    const { group } = useGroupWorkspace();
    const revalidate = useGroupAdmissionRevalidation();
    const load = useCallback((signal: AbortSignal) => api.listActors(context.groupId, signal), [api, context.groupId]);
    // The active view owns admission revalidation; do not make a secondary header failure
    // conceal its independent resource or dispatch another Group admission check.
    const resource = useResource(load, classifyFinanceProblem);
    const operation = useExclusiveOperation<'prepare' | 'submit'>();
    const { held, blocked, acquire, isHeld, release } = useFinancialInteraction();
    const [confirmation, setConfirmation] = useState<{ target: FinancialState; snapshot: Snapshot; remaining?: Money }>();
    const [feedback, setFeedback] = useState<{ text: string; unsettled?: boolean; success?: boolean }>();
    const [permissionDenied, setPermissionDenied] = useState(false);
    const trigger = useRef<HTMLButtonElement>(null);
    const status = useRef<HTMLDivElement>(null);
    const restoreFocus = useRef(false);
    const preparation = useRef<AbortController | null>(null);
    useEffect(() => () => preparation.current?.abort(), []);
    const busy = operation.pending !== null;
    const data = resource.state.status === 'ready' ? resource.state.data : undefined;
    const eligible = data !== undefined && group.callerRole === 'admin' && !permissionDenied && writeEligibility(context, data.state, data.items, caller, 'lifecycle') === 'eligible';
    if (confirmation && !eligible && !busy) setConfirmation(undefined);
    useGroupDraftGuard(false, held);
    // Keep the reservation through the header/content reconciliation render.
    useEffect(() => {
        if (held && !busy && !confirmation && resource.state.status !== 'loading') release();
    }, [held, busy, confirmation, resource.state.status, release]);
    useEffect(() => {
        if (!confirmation && !busy && !held && restoreFocus.current && resource.state.status !== 'loading') {
            restoreFocus.current = false;
            if (trigger.current && !trigger.current.disabled) trigger.current.focus(); else status.current?.focus();
        }
    }, [confirmation, busy, held, resource.state.status]);
    function reconcile() {
        if (!isHeld()) return;
        void resource.reload(); onReconcile();
    }
    function refresh() { if (acquire()) reconcile(); }
    function prepare(target: FinancialState) {
        if (!eligible || !data || !availableTransitions(data.state).includes(target) || confirmation || operation.isRunning() || !acquire()) return;
        setFeedback(undefined);
        operation.start('prepare', async (): Promise<ActorList | BalanceView> => {
            const controller = new AbortController(); preparation.current = controller;
            return target === 'archived' ? api.getBalances(context, controller.signal) : api.listActors(context.groupId, controller.signal);
        }, outcome => {
            preparation.current = null;
            if (outcome.status === 'rejected') {
                const problem = classifyFinanceProblem(outcome.error);
                setFeedback({ text: 'Could not load the current financial state for confirmation.' });
                if (problem.kind === 'denied') { setPermissionDenied(true); revalidate(); }
                reconcile(); restoreFocus.current = true; return;
            }
            const fresh = outcome.value;
            if (writeEligibility(context, fresh.state, fresh.items, caller, 'lifecycle') !== 'eligible' || !availableTransitions(fresh.state).includes(target)) {
                setFeedback({ text: 'Financial eligibility changed. Review the current state.' }); reconcile(); restoreFocus.current = true; return;
            }
            setConfirmation({ target, snapshot: fresh, remaining: 'remaining' in fresh ? fresh.remaining : undefined });
        });
    }
    function submit() {
        if (!confirmation || !eligible || operation.isRunning() || !isHeld()) return;
        operation.start('submit', () => api.transition(context.groupId, { newState: confirmation.target, expectedRevision: confirmation.snapshot.revision }), outcome => {
            setConfirmation(undefined); restoreFocus.current = true;
            if (outcome.status === 'fulfilled') setFeedback({ text: `Financial group ${outcome.value.state === 'open' ? 'reopened' : outcome.value.state}.`, success: true });
            else {
                const problem = classifyFinanceProblem(outcome.error);
                if (problem.kind === 'denied') { setPermissionDenied(true); revalidate(); }
                setFeedback({ text: failureMessage(problem), unsettled: problem.kind === 'finance_group_unsettled' });
            }
            reconcile();
        });
    }
    return <Stack gap="xs">
        <FinanceSectionNavigation groupId={context.groupId} pathname={pathname} status={
            <Group gap="xs" wrap="wrap" ref={status} role="group" tabIndex={-1} aria-label="Financial lifecycle">
                {data ? <>
                    {eligible ? <Menu position="bottom-end" shadow="md" width={220} disabled={blocked || held || busy || confirmation !== undefined}>
                        <Menu.Target><Button ref={trigger} aria-label="Financial lifecycle actions" aria-description={`${labels[data.state]}. ${explanations[data.state]}`} title={explanations[data.state]} variant="default" size="sm" rightSection={<CaretDownIcon size={14} weight="fill" aria-hidden />} disabled={blocked || held || busy || confirmation !== undefined}>{labels[data.state]}</Button></Menu.Target>
                        <Menu.Dropdown><Menu.Label className={styles.wrap}>{explanations[data.state]}</Menu.Label>{availableTransitions(data.state).map(target => <Menu.Item key={target} color={target === 'archived' ? 'red' : undefined} onClick={() => prepare(target)}>{actions[target]}</Menu.Item>)}</Menu.Dropdown>
                    </Menu> : <Badge variant="light" color="gray" radius="xl" size="lg" tt="none" title={explanations[data.state]}>{labels[data.state]}</Badge>}
                    <VisuallyHidden>{explanations[data.state]}</VisuallyHidden>
                </> : <Text size="sm" c="dimmed">{resource.state.status === 'loading' ? 'Loading financial lifecycle…' : 'Financial lifecycle unavailable.'}</Text>}
                {resource.state.status === 'failed' && <Button size="compact-xs" variant="subtle" disabled={blocked || held} onClick={refresh}>Refresh lifecycle</Button>}
            </Group>
        } />
        {feedback && <Alert role={feedback.success ? 'status' : 'alert'} variant="light"><Stack gap="xs"><Text size="sm">{feedback.text}</Text>{feedback.unsettled && <Anchor component={Link} href={financeSectionHref('balances', context.groupId)}>View balances</Anchor>}</Stack></Alert>}
        {confirmation && eligible && <ConfirmationDialog title={`${actions[confirmation.target]}?`} confirmLabel={actions[confirmation.target]} danger={confirmation.target === 'archived'} pending={busy} onConfirm={submit} onCancel={() => { if (operation.isRunning()) return; restoreFocus.current = true; setConfirmation(undefined); release(); }}>
            <Text>{effects[confirmation.target]}</Text>
            {confirmation.remaining && <Text size="sm">Observed remaining to settle: {confirmation.remaining.toString()}. The server verifies all current balances before archiving.</Text>}
            <Text size="sm" c="dimmed">Expected financial revision: {confirmation.snapshot.revision.toDecimalString()}</Text>
        </ConfirmationDialog>}
    </Stack>;
}
