import { useCallback, useEffect, useRef, useState } from 'react';

export type ResourceState<T, P> = { status: 'loading' } | { status: 'ready'; data: T } | { status: 'failed'; problem: P };
export interface Resource<T, P> {
    state: ResourceState<T, P>;
    reload: () => Promise<T | null>;
    replace: (data: T) => void;
}

/** A view-owned resource: the latest request or replacement wins, including after disposal. */
export function useResource<T, P>(load: (signal: AbortSignal) => Promise<T>, classify: (error: unknown) => P): Resource<T, P> {
    const [result, setResult] = useState<{ load: typeof load; state: ResourceState<T, P> }>({ load, state: { status: 'loading' } });
    const pending = useRef<AbortController | null>(null);
    const settle = useCallback((controller: AbortController, loading: Promise<T>) => loading.then(
        data => {
            if (controller.signal.aborted) return null;
            setResult({ load, state: { status: 'ready', data } });
            return data;
        },
        (error: unknown) => {
            if (!controller.signal.aborted) setResult({ load, state: { status: 'failed', problem: classify(error) } });
            return null;
        },
    ), [load, classify]);
    const start = useCallback(() => {
        pending.current?.abort();
        const controller = new AbortController();
        pending.current = controller;
        let loading: Promise<T>;
        try { loading = load(controller.signal); } catch (error) { loading = Promise.reject(error); }
        return settle(controller, loading);
    }, [load, settle]);
    useEffect(() => {
        void start();
        const active = pending;
        return () => active.current?.abort();
    }, [start]);
    const reload = useCallback(() => {
        setResult({ load, state: { status: 'loading' } });
        return start();
    }, [load, start]);
    const replace = useCallback((data: T) => {
        pending.current?.abort();
        setResult({ load, state: { status: 'ready', data } });
    }, [load]);
    // A changed loader cannot expose the previous context even before its effect runs.
    return { state: result.load === load ? result.state : { status: 'loading' }, reload, replace };
}
