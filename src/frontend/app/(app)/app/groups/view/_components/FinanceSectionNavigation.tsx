'use client';

import { Group, NavLink } from '@mantine/core';
import Link from 'next/link';
import { financeSection, financeSectionHref, type FinanceSection } from '@/lib/navigation/group-routes';
import styles from './finance.module.scss';

const sections: readonly { key: FinanceSection; label: string }[] = [
    { key: 'expenses', label: 'Expenses' },
    { key: 'balances', label: 'Balances' },
    { key: 'history', label: 'History' },
];

/** Links rather than ARIA tabs: each section is an independently navigable route. */
export function FinanceSectionNavigation({ groupId, pathname }: { groupId: string; pathname: string }) {
    const active = financeSection(pathname);
    return <Group component="nav" aria-label="Group financial sections" gap="xs" className={styles.navigation}>
        {sections.map(section => <NavLink key={section.key} component={Link} href={financeSectionHref(section.key, groupId)}
                label={section.label} active={active === section.key} aria-current={active === section.key ? 'page' : undefined} />)}
    </Group>;
}
