'use client';
import { useEffect, useRef, useState } from 'react';
import { useRouter } from 'next/navigation';
import type { ExpenseMutationResult } from '@/core/finance/models';
import { expenseDetailHref, groupViewHref } from '@/lib/navigation/group-routes';
import { useExclusiveOperation, type OperationOutcome } from '@/lib/hooks/use-exclusive-operation';
import { usePublishFinancialSuccess } from '../../_components/group-workspace-context';

/** A write remains exclusive through its committed acknowledgment and route transition. */
export function useExpenseWrite() {
    const router = useRouter();
    const publish = usePublishFinancialSuccess();
    const completed = useRef(false);
    const [navigating, setNavigating] = useState(false);
    const operation = useExclusiveOperation<'submit' | 'reload'>();
    const recoveryRead = useRef<AbortController | null>(null);
    useEffect(() => () => recoveryRead.current?.abort(), []);
    /** Cancel abandoned recovery reads, never treat abandonment of a dispatched write as rollback. */
    function startRecoveryRead<T>(request: (signal: AbortSignal) => Promise<T>, settle: (outcome: OperationOutcome<T>) => void): boolean {
        return operation.start('reload', () => {
            const controller = new AbortController();
            recoveryRead.current = controller;
            return request(controller.signal);
        }, outcome => {
            recoveryRead.current = null;
            settle(outcome);
        });
    }
    function commit(result: ExpenseMutationResult, kind: 'created' | 'corrected' | 'removed') {
        completed.current = true;
        setNavigating(true);
        const href = kind === 'removed' ? groupViewHref(result.groupId) : expenseDetailHref(result.groupId, result.key);
        publish({ href, message: `Expense ${kind}.` });
        router.replace(href);
    }
    return { completed, navigating, operation, startRecoveryRead, commit };
}
