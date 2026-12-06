'use client';
import { createContext, useCallback, useContext, useEffect, useRef, useState, type ReactNode } from 'react';

type Owner = symbol;
interface Reservation {
    readonly owner: Owner | null;
    tryAcquire(owner: Owner): boolean;
    owns(owner: Owner): boolean;
    release(owner: Owner): void;
}
const InteractionContext = createContext<Reservation | null>(null);

/** Exclude competing same-workspace interactions, not server-side financial commands. */
export function FinancialInteractionProvider({ children }: { children: ReactNode }) {
    const active = useRef<Owner | null>(null);
    const [owner, setOwner] = useState<Owner | null>(null);
    const tryAcquire = useCallback((candidate: Owner) => {
        if (active.current !== null) return false;
        active.current = candidate;
        setOwner(candidate);
        return true;
    }, []);
    const owns = useCallback((candidate: Owner) => active.current === candidate, []);
    const release = useCallback((candidate: Owner) => {
        if (active.current !== candidate) return;
        active.current = null;
        setOwner(null);
    }, []);
    return <InteractionContext.Provider value={{ owner, tryAcquire, owns, release }}>{children}</InteractionContext.Provider>;
}

/** Component-local lease; stale cleanup cannot release a different owner's reservation. */
export function useFinancialInteraction() {
    const context = useContext(InteractionContext);
    if (!context) throw new Error('Current financial workspace is missing');
    const [token] = useState(() => Symbol('financial interaction'));
    const { owner, tryAcquire, owns, release } = context;
    const acquire = useCallback(() => tryAcquire(token), [tryAcquire, token]);
    const isHeld = useCallback(() => owns(token), [owns, token]);
    const relinquish = useCallback(() => release(token), [release, token]);
    useEffect(() => relinquish, [relinquish]);
    return { held: owner === token, blocked: owner !== null && owner !== token, acquire, isHeld, release: relinquish };
}

export type FinancialInteraction = ReturnType<typeof useFinancialInteraction>;
