'use client';
import { Badge, Text } from '@mantine/core';
import { useUserProfiles } from '@/app/use-user-profiles';
import { disambiguateUserIds } from '@/components/participants/user-presentation';
import { UserIdentity } from '@/components/participants/UserIdentity';
import { UserIdentityReference } from '@/components/participants/UserIdentityReference';
import type { ActorRef } from '@/core/finance/models';

export function useFinanceIdentities(ids: readonly string[], callerId?: string) {
    const profiles = useUserProfiles(ids);
    return { ...profiles, secondaryIds: disambiguateUserIds(ids), callerId };
}
export type FinanceIdentities = ReturnType<typeof useFinanceIdentities>;
export function FinanceIdentity({ userId, identities, status, wrapName = false, distinguish = false }: { userId: string; identities: FinanceIdentities; status?: ActorRef['status']; wrapName?: boolean; distinguish?: boolean }) {
    return <UserIdentity userId={userId} profile={identities.values.get(userId)} own={userId === identities.callerId}
        wrapName={wrapName} accessibleId={distinguish ? identities.secondaryIds.get(userId) : undefined}
        nameAccessory={status === 'inactive' ? <Badge color="gray" variant="light" size="xs" title="Former member" style={{ flexShrink: 0 }}>Left</Badge> : undefined} />;
}

/** Inspect a resolved financial identity inline, without an additional avatar or request. */
export function FinanceIdentityReference({ userId, identities, status }: { userId: string; identities: FinanceIdentities; status?: ActorRef['status'] }) {
    return <><UserIdentityReference userId={userId} profile={identities.values.get(userId)} own={userId === identities.callerId} />{status === 'inactive' && <Text component="span" inherit c="dimmed"> (former member)</Text>}</>;
}
