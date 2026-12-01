'use client';
import { Stack, VisuallyHidden } from '@mantine/core';
import { useCallback } from 'react';
import { useFinanceApi } from '@/app/use-finance-api';
import { useFinancialReadContext } from './finance-context';
import { FinanceFailure, FinanceLoading } from './FinanceResourceState';
import { useFinanceResource } from './use-finance-resource';
import { FinancialTimeline } from './FinancialTimeline';

export function FinancialHistory() {
    const context = useFinancialReadContext();
    const api = useFinanceApi();
    const load = useCallback((signal: AbortSignal) => api.getHistory(context, signal), [api, context]);
    const resource = useFinanceResource(load);
    return <Stack gap="md"><VisuallyHidden component="h2">History</VisuallyHidden>
        {resource.state.status === 'loading' ? <FinanceLoading label="Loading financial history…" /> : resource.state.status === 'failed' ? <FinanceFailure problem={resource.state.problem} onRetry={() => void resource.reload()} /> : <FinancialTimeline data={resource.state.data} />}
    </Stack>;
}
