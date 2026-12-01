'use client';

import { useEffect, useRef, type ReactNode } from 'react';
import { ReceiptIcon, ArrowsLeftRightIcon, ScalesIcon, ClockCounterClockwiseIcon } from '@phosphor-icons/react';
import Link from 'next/link';
import { financeSection, financeSectionHref, type FinanceSection } from '@/lib/navigation/group-routes';
import styles from './finance.module.scss';
import { useFinancialReadContext } from './finance-context';

const sections: readonly { key: FinanceSection; label: string; Icon: typeof ReceiptIcon }[] = [
    { key: 'expenses', label: 'Expenses', Icon: ReceiptIcon },
    { key: 'balances', label: 'Balances', Icon: ScalesIcon },
    { key: 'settlements', label: 'Settlements', Icon: ArrowsLeftRightIcon },
    { key: 'history', label: 'History', Icon: ClockCounterClockwiseIcon },
];

/** Links rather than ARIA tabs: each section is an independently navigable route. */
export function FinanceSectionNavigation({ groupId, pathname, status }: { groupId: string; pathname: string; status?: ReactNode }) {
    const active = financeSection(pathname);
    const { maxRevision } = useFinancialReadContext();
    const nav = useRef<HTMLElement>(null);
    useEffect(() => {
        const element = nav.current;
        const selected = element?.querySelector('[aria-current="page"]');
        if (!element || !selected) return;
        const viewport = element.getBoundingClientRect();
        const link = selected.getBoundingClientRect();
        if (link.right > viewport.right) element.scrollLeft += link.right - viewport.right;
        if (link.left < viewport.left) element.scrollLeft -= viewport.left - link.left;
    }, [active, groupId]);
    return <div className={styles.navigationBar}><div className={styles.navigationRow}>
        <nav ref={nav} aria-label="Group financial sections" className={styles.navigation}>
            {sections.map(section => <Link key={section.key} href={financeSectionHref(section.key, groupId, maxRevision)} className={styles.navigationLink} aria-current={active === section.key ? 'page' : undefined}><section.Icon size="1rem" aria-hidden />{section.label}</Link>)}
        </nav>
        {status && <div className={styles.navigationStatus}>{status}</div>}
    </div></div>;
}
