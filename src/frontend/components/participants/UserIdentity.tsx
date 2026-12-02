import type { ReactNode } from 'react';
import { Group, Stack, Text, VisuallyHidden } from '@mantine/core';
import type { ProfileResolution } from '@/core/identity';
import { UserAvatar } from './UserAvatar';
import { shortUserId, userDisplayLabel } from './user-presentation';
import styles from './UserIdentity.module.scss';

export interface UserIdentityProps {
  userId: string;
  profile?: ProfileResolution;
  secondaryId?: string;
  own?: boolean;
  showSecondaryId?: boolean;
  nameAccessory?: ReactNode;
  identifierAccessory?: ReactNode;
  wrapName?: boolean;
  accessibleId?: string;
}

/** Short visible IDs; consequential contexts can provide a distinct accessible identifier. */
export function UserIdentity({ userId, profile, secondaryId = shortUserId(userId), own = false, showSecondaryId = true, nameAccessory, identifierAccessory, wrapName = false, accessibleId }: UserIdentityProps) {
  const name = profile?.status === 'resolved' || profile?.status === 'unavailable' ? profile.displayName : undefined;
  const accessibleOverride = accessibleId && accessibleId !== secondaryId ? accessibleId : undefined;
  const identifier = <Text size="xs" c="dimmed" className={styles.identifier} title={userId}><bdi dir="ltr" aria-hidden={accessibleOverride !== undefined}>{secondaryId}</bdi>{accessibleOverride && <VisuallyHidden component="span"><bdi dir="ltr">{accessibleOverride}</bdi></VisuallyHidden>}</Text>;
  return <Group wrap="nowrap" gap="sm" align="center" className={styles.identity}>
    <UserAvatar userId={userId} displayName={name} />
    <Stack gap={2} className={styles.label}>
      <div className={styles.heading}>
        <Text size="sm" fw={600} className={styles.name}>
          <bdi className={wrapName ? styles.fullName : styles.truncatedName} title={userDisplayLabel(profile)}>{userDisplayLabel(profile)}</bdi>
          {own && <span className={styles.own}> (You)</span>}
        </Text>
        {nameAccessory}
      </div>
      {showSecondaryId && (identifierAccessory === undefined ? identifier : <div className={styles.identifierRow}>{identifier}{identifierAccessory}</div>)}
      {profile?.status === 'unavailable' && name !== undefined && <Text size="xs" c="dimmed">Name may be outdated</Text>}
    </Stack>
  </Group>;
}
