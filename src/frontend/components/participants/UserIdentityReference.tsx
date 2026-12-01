'use client';

import { HoverCard } from '@mantine/core';
import type { ProfileResolution } from '@/core/identity';
import { UserIdentity } from './UserIdentity';
import { userDisplayLabel } from './user-presentation';
import styles from './UserIdentityReference.module.scss';

/** An inline identity description, not a profile-navigation link or an action. */
export function UserIdentityReference({ userId, profile, own = false }: { userId: string; profile?: ProfileResolution; own?: boolean }) {
    return <HoverCard role="tooltip" width={336} shadow="md" radius="md" openDelay={120} closeDelay={180}
        interactive events={{ hover: true, focus: true, touch: true }} middlewares={{ inline: true }}>
        <HoverCard.Target><span tabIndex={0} className={styles.reference}><bdi>{userDisplayLabel(profile)}</bdi>{own && ' (You)'}</span></HoverCard.Target>
        <HoverCard.Dropdown className={styles.dropdown}>
            <UserIdentity userId={userId} profile={profile} secondaryId={userId} own={own} wrapName />
        </HoverCard.Dropdown>
    </HoverCard>;
}
