'use client';
import { ActionIcon, Group, Menu, Text } from '@mantine/core';
import { DotsThreeIcon, PencilSimpleIcon, TrashIcon } from '@phosphor-icons/react';
import Link from 'next/link';
import { useEffect, useRef, useState } from 'react';
import { useFinanceApi } from '@/app/use-finance-api';
import { classifyFinanceProblem, type FinanceProblem } from '@/core/finance/finance-problems';
import type { SettlementDetail } from '@/core/finance/models';
import { ConfirmationDialog } from '@/components/feedback/ConfirmationDialog';
import { settlementEditHref } from '@/lib/navigation/group-routes';
import { useGroupDraftGuard } from '../../_components/group-workspace-context';
import { useFinancialEntityWrite } from './use-financial-entity-write';
import styles from './finance.module.scss';

export function SettlementActions({ data, onFailure }: { data: SettlementDetail; onFailure: (problem: FinanceProblem) => void }) {
    const api = useFinanceApi();
    const write = useFinancialEntityWrite('settlement');
    const [confirming, setConfirming] = useState(false);
    const trigger = useRef<HTMLButtonElement>(null);
    const restoreFocus = useRef(false);
    const busy = write.operation.pending !== null || write.navigating;
    useGroupDraftGuard(false, busy);
    useEffect(() => {
        if (!confirming && restoreFocus.current) { restoreFocus.current = false; trigger.current?.focus(); }
    }, [confirming]);
    function remove() {
        if (!confirming || write.completed.current) return;
        write.operation.start('submit', () => api.removeSettlement(data.groupId, data.settlement.key, data.settlement.change.revision), outcome => {
            if (outcome.status === 'fulfilled') { write.commit(outcome.value, 'removed'); return; }
            setConfirming(false);
            onFailure(classifyFinanceProblem(outcome.error));
        });
    }
    return <><Group gap="xs" wrap="nowrap">
        <Menu position="bottom-end" shadow="md" disabled={busy || confirming}>
            <Menu.Target><ActionIcon ref={trigger} aria-label="Settlement actions" variant="default" size="lg" disabled={busy || confirming}><DotsThreeIcon size={20} aria-hidden /></ActionIcon></Menu.Target>
            <Menu.Dropdown><Menu.Item component={Link} href={settlementEditHref(data.groupId, data.settlement.key)} leftSection={<PencilSimpleIcon aria-hidden />}>Correct amount</Menu.Item><Menu.Item color="red" leftSection={<TrashIcon aria-hidden />} onClick={() => setConfirming(true)}>Remove settlement</Menu.Item></Menu.Dropdown>
        </Menu>
    </Group>{confirming && <ConfirmationDialog title="Remove settlement?" confirmLabel="Remove settlement" danger pending={busy} onConfirm={remove} onCancel={() => { restoreFocus.current = true; setConfirming(false); }}>
        <Text className={styles.wrap}>Remove this transfer ({data.settlement.amount.toString()}, revision {data.settlement.change.revision.toDecimalString()}) from the current ledger?</Text>
        <Text size="sm">The settlement will no longer be available in the current ledger. Its financial history is retained.</Text>
    </ConfirmationDialog>}</>;
}
