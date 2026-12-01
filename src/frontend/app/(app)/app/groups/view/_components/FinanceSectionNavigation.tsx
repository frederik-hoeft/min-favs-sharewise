'use client';

import { Group } from '@mantine/core';
import { ReceiptIcon, ArrowsLeftRightIcon, ScalesIcon, ClockCounterClockwiseIcon } from '@phosphor-icons/react';
import Link from 'next/link';
import { financeSection, financeSectionHref, type FinanceSection } from '@/lib/navigation/group-routes';
import styles from './finance.module.scss';
import { useFinancialReadContext } from './finance-context';

const sections: readonly { key: FinanceSection; label: string; Icon: typeof ReceiptIcon }[] = [
    { key: 'expenses', label: 'Expenses', Icon: ReceiptIcon },
    { key: 'settlements', label: 'Settlements', Icon: ArrowsLeftRightIcon },
    { key: 'balances', label: 'Balances', Icon: ScalesIcon },
    { key: 'history', label: 'History', Icon: ClockCounterClockwiseIcon },
];

/** Links rather than ARIA tabs: each section is an independently navigable route. */
export function FinanceSectionNavigation({ groupId, pathname }: { groupId: string; pathname: string }) {
    const active = financeSection(pathname);
    const { maxRevision } = useFinancialReadContext();
    return <Group component="nav" aria-label="Group financial sections" gap={0} className={styles.navigation}>
        {sections.map(section => <Link key={section.key} href={financeSectionHref(section.key, groupId, maxRevision)} className={styles.navigationLink} aria-current={active === section.key ? 'page' : undefined}><section.Icon size="1rem" aria-hidden />{section.label}</Link>)}
    </Group>;
}
