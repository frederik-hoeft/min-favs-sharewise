import { Text, VisuallyHidden } from '@mantine/core';
import type { ProfileResolution } from '@/core/identity';
import { UserAvatar } from './UserAvatar';
import { UserIdentityReference } from './UserIdentityReference';
import { shortUserId } from './user-presentation';
import styles from './CompactUserIdentity.module.scss';

/** Compact avatar and inspectable name; commands still use the authoritative UUID. */
export function CompactUserIdentity({ userId, profile, secondaryId = shortUserId(userId), own = false, status }: {
    userId: string; profile?: ProfileResolution; secondaryId?: string; own?: boolean; status?: string;
}) {
    const avatarName = profile?.status === 'resolved' || profile?.status === 'unavailable' ? profile.displayName : undefined;
    const outdated = profile?.status === 'unavailable' && avatarName !== undefined;
    const detail = [status, outdated ? 'Name may be outdated' : undefined].filter(Boolean).join(' · ');
    return <span className={styles.identity}>
        <UserAvatar userId={userId} displayName={avatarName} size="xs" />
        <UserIdentityReference userId={userId} profile={profile} own={own} compact />
        <VisuallyHidden component="span"><bdi dir="ltr">{secondaryId}</bdi></VisuallyHidden>
        {detail && <Text component="span" size="xs" className={styles.detail}>{detail}</Text>}
    </span>;
}
