import { classifyGroupProblem, type GroupProblem } from '@/core/groups';
import { useResource, type Resource, type ResourceState } from '@/lib/hooks/use-resource';

export type GroupResourceState<T> = ResourceState<T, GroupProblem>;
export type GroupResource<T> = Resource<T, GroupProblem>;

/** Group error classification over the shared view-owned resource lifetime. */
export function useGroupResource<T>(load: () => Promise<T>): GroupResource<T> {
    return useResource(load, classifyGroupProblem);
}
