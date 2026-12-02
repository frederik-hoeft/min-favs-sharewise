import { Text } from '@mantine/core';
import { CaretRightIcon } from '@phosphor-icons/react';
import Link from 'next/link';
import { useId, type ReactNode } from 'react';
import listStyles from '@/components/LinkedRecordList.module.scss';
import styles from './finance.module.scss';

/** A stretched record link and sibling identity references, never nested focus targets. */
export function FinancialLedgerRow({ href, name, amount, metadata }: { href: string; name: ReactNode; amount: string; metadata: ReactNode }) {
    const id = useId();
    const nameId = `${id}-name`;
    const amountId = `${id}-amount`;
    const metadataId = `${id}-metadata`;
    return <li className={`${listStyles.row} ${styles.ledgerRow}`}>
        <Link href={href} aria-labelledby={`${nameId} ${amountId} ${metadataId}`} className={`${styles.ledgerLink} ${styles.ledgerAmount}`}>
            <Text id={amountId} fw={700} className={styles.amount}>{amount}</Text>
        </Link>
        <div id={nameId} className={styles.ledgerName}>{name}</div>
        <div id={metadataId} className={styles.ledgerMetadata}>{metadata}</div>
        <CaretRightIcon aria-hidden className={`${listStyles.chevron} ${styles.ledgerChevron}`} />
    </li>;
}
