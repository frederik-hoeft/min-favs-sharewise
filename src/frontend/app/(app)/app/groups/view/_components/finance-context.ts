'use client';
import { createContext, useContext } from 'react';
import { useGroupWorkspace } from '../../_components/group-workspace-context';
import type { FinancialReadContext } from '@/core/finance/models';

/** The shared workspace parses the URL before admitting financial child views. */
export const FinancialReadContextProvider = createContext<FinancialReadContext | null>(null);
export function useFinancialReadContext(): FinancialReadContext {
    const context = useContext(FinancialReadContextProvider);
    if (!context) throw new Error('Financial workspace is missing');
    return context;
}

export function useFinanceCaller(): string | undefined {
    const workspace = useGroupWorkspace();
    return workspace.members.find(member => member.id === workspace.callerMembershipId)?.userId.toLowerCase();
}
