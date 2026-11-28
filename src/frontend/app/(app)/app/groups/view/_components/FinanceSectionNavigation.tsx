'use client';

import { Group, NavLink } from '@mantine/core';
import Link from 'next/link';
import { financeSection, financeSectionHref, type FinanceSection } from '@/lib/navigation/group-routes';
import styles from './finance.module.scss';

const sections: readonly { key: FinanceSection; label: string; available: boolean }[] = [
    { key: 'expenses', label: 'Expenses', available: true },
    { key: 'balances', label: 'Balances', available: false },
    { key: 'history', label: 'History', available: false },
];

/** Links rather than ARIA tabs: each section is an independently navigable route. */
export function FinanceSectionNavigation({ groupId, pathname }: { groupId: string; pathname: string }) {
    const active = financeSection(pathname);
    return <Group component="nav" aria-label="Group financial sections" gap="xs" className={styles.navigation}>
        {sections.map(section => section.available
            ? <NavLink key={section.key} component={Link} href={financeSectionHref(section.key, groupId)}
                label={section.label} active={active === section.key} aria-current={active === section.key ? 'page' : undefined} />
            : <NavLink key={section.key} component="span" disabled aria-disabled="true" label={section.label} />)}
    </Group>;
}
