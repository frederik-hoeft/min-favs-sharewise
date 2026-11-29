'use client';

import { assertUniqueBy } from '@/lib/collections';
import { createContext, useCallback, useContext, useEffect, useRef, type ReactNode } from 'react';
import { usePathname } from 'next/navigation';
import { useGroupsApi } from '@/app/use-groups-api';
import { classifyGroupProblem, type GroupList, type GroupProblem } from '@/core/groups';
import { useResource, type Resource } from '@/lib/hooks/use-resource';
import { groupRoutes } from '@/lib/navigation/group-routes';

const GroupDirectoryContext = createContext<Resource<GroupList, GroupProblem> | null>(null);

/** One directory per authenticated workspace lifetime, shared by every navigation surface and the index. */
export function GroupDirectoryProvider({ children }: { children: ReactNode }) {
    const api = useGroupsApi();
    const load = useCallback((signal: AbortSignal) => api.list(signal), [api]);
    const resource = useResource(load, classifyGroupProblem);
    const { reload } = resource;
    const pathname = usePathname();
    const previousPath = useRef(pathname);
    useEffect(() => {
        const previous = previousPath.current;
        previousPath.current = pathname;
        if (pathname === groupRoutes.list && previous !== pathname && previous !== '/app') void reload();
    }, [pathname, reload]);
    if (resource.state.status === 'ready') assertUniqueBy(resource.state.data.items, item => item.id, 'Group directory');
    return <GroupDirectoryContext.Provider value={resource}>{children}</GroupDirectoryContext.Provider>;
}

export function useGroupDirectory(): Resource<GroupList, GroupProblem> {
    const directory = useContext(GroupDirectoryContext);
    if (!directory) throw new Error('GroupDirectoryProvider is required in the authenticated workspace.');
    return directory;
}
