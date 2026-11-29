'use client';
import { useEffect } from 'react';
import { classifyFinanceProblem } from '@/core/finance/finance-problems';
import { useResource } from '@/lib/hooks/use-resource';
import { useGroupAdmissionRevalidation } from '../../_components/group-workspace-context';

export function useFinanceResource<T>(load: (signal: AbortSignal) => Promise<T>) {
    const resource = useResource(load, classifyFinanceProblem);
    const revalidate = useGroupAdmissionRevalidation();
    const denied = resource.state.status === 'failed' && resource.state.problem.kind === 'denied';
    useEffect(() => { if (denied) revalidate(); }, [denied, revalidate]);
    return resource;
}
