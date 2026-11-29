'use client';
import { useMemo } from 'react';
import { useGroupWorkspace } from '../../_components/group-workspace-context';
import type { FinancialReadContext } from '@/core/finance/models';

/** Current financial read coordinate; a future historical view can supply a bound here. */
export function useFinancialReadContext(): FinancialReadContext {
    const { group } = useGroupWorkspace();
    return useMemo(() => ({ groupId: group.id.toLowerCase() }), [group.id]);
}

export function useFinanceCaller(): string | undefined {
    const workspace = useGroupWorkspace();
    return workspace.members.find(member => member.id === workspace.callerMembershipId)?.userId.toLowerCase();
}
