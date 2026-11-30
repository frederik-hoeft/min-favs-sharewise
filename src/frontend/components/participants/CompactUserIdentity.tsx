import { Text } from '@mantine/core';
import type { ProfileResolution } from '@/core/identity';
import { UserAvatar } from './UserAvatar';
import { memberIdentityLabel, shortUserId, userDisplayLabel } from './user-presentation';
import styles from './CompactUserIdentity.module.scss';

/** Inline identity for compact metadata and participant chips; never a mutation target. */
export function CompactUserIdentity({ userId, profile, secondaryId = shortUserId(userId), own = false, status }: {
    userId: string; profile?: ProfileResolution; secondaryId?: string; own?: boolean; status?: string;
}) {
    const displayName = userDisplayLabel(profile);
    const avatarName = profile?.status === 'resolved' || profile?.status === 'unavailable' ? profile.displayName : undefined;
    const outdated = profile?.status === 'unavailable' && avatarName !== undefined;
    const detail = [status, outdated ? 'Name may be outdated' : undefined].filter(Boolean).join(' · ');
    return <span className={styles.identity} title={`${memberIdentityLabel(profile, secondaryId)}${own ? ' (You)' : ''}${detail ? ` · ${detail}` : ''}`}>
        <UserAvatar userId={userId} displayName={avatarName} size="xs" />
        <Text component="span" size="xs" className={styles.name}><bdi>{displayName}</bdi>{own && <span className={styles.own}> (You)</span>}</Text>
        <Text component="span" size="xs" className={styles.identifier} title={userId}><bdi dir="ltr">{secondaryId}</bdi></Text>
        {detail && <Text component="span" size="xs" className={styles.detail}>{detail}</Text>}
    </span>;
}
