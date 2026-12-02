'use client';
import { ActionIcon, Menu, Text } from '@mantine/core';
import { DotsThreeIcon, PencilSimpleIcon, TrashIcon } from '@phosphor-icons/react';
import Link from 'next/link';
import { useEffect, useRef, useState } from 'react';
import { useFinanceApi } from '@/app/use-finance-api';
import { classifyFinanceProblem, type FinanceProblem } from '@/core/finance/finance-problems';
import type { ExpenseDetail } from '@/core/finance/models';
import { ConfirmationDialog } from '@/components/feedback/ConfirmationDialog';
import { expenseEditHref } from '@/lib/navigation/group-routes';
import { useFinancialEntityWrite } from './use-financial-entity-write';
import styles from './finance.module.scss';
import type { FinancialInteraction } from './financial-interaction';

export function ExpenseActions({ data, onFailure, interaction }: { data: ExpenseDetail; interaction: FinancialInteraction; onFailure: (problem: FinanceProblem) => Promise<void> }) {
    const api = useFinanceApi();
    const write = useFinancialEntityWrite('expense');
    const { held, blocked, acquire, isHeld, release } = interaction;
    const [confirming, setConfirming] = useState(false);
    const trigger = useRef<HTMLButtonElement>(null);
    const restoreFocus = useRef(false);
    const busy = write.operation.pending !== null || write.navigating;
    const reconciling = useRef(false);
    // The detail resource owns the lease through its recovery read, even when
    // loading temporarily removes this action component.
    useEffect(() => () => { if (!reconciling.current) release(); }, [release]);
    useEffect(() => {
        if (!confirming && restoreFocus.current) { restoreFocus.current = false; trigger.current?.focus(); }
    }, [confirming]);
    function remove() {
        if (!confirming || write.completed.current || !isHeld()) return;
        write.operation.start('submit', () => api.removeExpense(data.groupId, data.expense.key, data.expense.change.revision), outcome => {
            if (outcome.status === 'fulfilled') { write.commit(outcome.value, 'removed'); return; }
            setConfirming(false);
            reconciling.current = true;
            void onFailure(classifyFinanceProblem(outcome.error)).finally(() => { reconciling.current = false; release(); });
        });
    }
    return <>
        <Menu position="bottom-end" shadow="md" disabled={blocked || held || busy || confirming}>
            <Menu.Target><ActionIcon ref={trigger} aria-label="Expense actions" variant="subtle" size="lg" disabled={blocked || held || busy || confirming}><DotsThreeIcon size={20} aria-hidden /></ActionIcon></Menu.Target>
            <Menu.Dropdown><Menu.Item component={Link} href={expenseEditHref(data.groupId, data.expense.key)} leftSection={<PencilSimpleIcon aria-hidden />}>Edit expense</Menu.Item><Menu.Item color="red" leftSection={<TrashIcon aria-hidden />} onClick={() => { if (acquire()) setConfirming(true); }}>Remove expense</Menu.Item></Menu.Dropdown>
        </Menu>
    {confirming && <ConfirmationDialog title="Remove expense?" confirmLabel="Remove expense" danger pending={busy} onConfirm={remove} onCancel={() => { if (write.operation.isRunning()) return; restoreFocus.current = true; setConfirming(false); release(); }}>
        <Text className={styles.wrap}>Remove <Text span fw={600}>{data.expense.name}</Text> ({data.expense.total.toString()}, revision {data.expense.change.revision.toDecimalString()}) from the current ledger?</Text>
        <Text size="sm">The expense will no longer be available in the current ledger. Its financial history is retained.</Text>
    </ConfirmationDialog>}</>;
}
