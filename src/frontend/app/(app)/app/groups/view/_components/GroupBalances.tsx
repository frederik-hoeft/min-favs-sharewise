'use client';
import { assertUniqueBy } from '@/lib/collections';
import { Alert, Button, Card, Divider, Group, SimpleGrid, Stack, Text, Title, VisuallyHidden } from '@mantine/core';
import { useCallback } from 'react';
import Link from 'next/link';
import { writeEligibility } from '@/core/finance/financial-capabilities';
import { financeSectionHref, settlementCreateHref } from '@/lib/navigation/group-routes';
import { useFinanceApi } from '@/app/use-finance-api';
import type { BalanceView } from '@/core/finance/models';
import type { Money } from '@/core/finance/money';
import { FinanceIdentity, useFinanceIdentities } from './FinanceIdentity';
import { useFinanceCaller, useFinancialReadContext } from './finance-context';
import { FinanceFailure, FinanceLoading } from './FinanceResourceState';
import { useFinanceResource } from './use-finance-resource';
import styles from './finance.module.scss';

const ZERO = BigInt(0);
const magnitude = (amount: bigint) => amount < ZERO ? -amount : amount;
function signed(amount: Money): string { return `${amount.amountMinor > ZERO ? '+' : ''}${amount.toString()}`; }
function position(amount: Money): 'credit' | 'debit' | 'settled' { return amount.amountMinor > ZERO ? 'credit' : amount.amountMinor < ZERO ? 'debit' : 'settled'; }

/** Only this bounded visual ratio uses number; monetary labels retain exact minor units. */
function balanceWidth(amount: bigint, maximum: bigint): string {
    return `${maximum === ZERO ? 0 : Number(magnitude(amount) * BigInt(10000) / maximum) / 100}%`;
}
function BalanceBar({ amount, maximum }: { amount: Money; maximum: bigint }) {
    const kind = position(amount);
    const width = balanceWidth(amount.amountMinor, maximum);
    return <div className={styles.balanceTrack} aria-hidden="true">
        <div className={styles.balanceHalf}>{kind === 'debit' && <div className={styles.debitBar} style={{ width }} />}</div>
        <div className={styles.balanceHalf}>{kind === 'credit' && <div className={styles.creditBar} style={{ width }} />}</div>
    </div>;
}
export function GroupBalances() {
    const context = useFinancialReadContext();
    const api = useFinanceApi();
    const load = useCallback((signal: AbortSignal) => api.getBalances(context, signal), [api, context]);
    const resource = useFinanceResource(load);
    return <Stack gap="md"><VisuallyHidden component="h2">Balances</VisuallyHidden>
        {resource.state.status === 'loading' ? <FinanceLoading label="Loading balances…" /> : resource.state.status === 'failed' ? <FinanceFailure problem={resource.state.problem} onRetry={() => void resource.reload()} /> : <BalanceContent data={resource.state.data} />}
    </Stack>;
}
function BalanceContent({ data }: { data: BalanceView }) {
    const context = useFinancialReadContext();
    const caller = useFinanceCaller();
    const identities = useFinanceIdentities(data.items.map(item => item.userId), caller);
    assertUniqueBy(data.items, item => item.userId, 'Group balances');
    const personal = data.items.find(item => item.userId === caller);
    const maximum = data.items.reduce((max, item) => magnitude(item.balance.amountMinor) > max ? magnitude(item.balance.amountMinor) : max, ZERO);
    const rows = [...data.items].sort((a, b) => Number(b.userId === caller) - Number(a.userId === caller) || (a.userId < b.userId ? -1 : a.userId > b.userId ? 1 : 0));
    return <Stack gap="md">
        <Card padding="lg"><Stack component="section" aria-labelledby="personal-balance-title" gap="xs">
            <Group justify="space-between" gap="xs"><Title id="personal-balance-title" order={3} size="h4">Your net balance</Title><Text size="sm" c="dimmed">Financial revision {data.revision.toDecimalString()} · {data.state === 'open' ? 'Open' : data.state === 'closed' ? 'Closed' : 'Archived'}</Text></Group>
            {personal ? <><Text size="2rem" fw={700} className={styles.amount} data-position={position(personal.balance)}>{signed(personal.balance)}</Text>
                <Text size="sm">{position(personal.balance) === 'credit' ? 'You are owed money overall.' : position(personal.balance) === 'debit' ? 'You owe money overall.' : 'Your net position is settled.'}</Text></> : <Alert variant="light">Your financial actor is not yet available. Your personal balance cannot be shown.</Alert>}
        </Stack><Divider my="md" />
        <SimpleGrid minColWidth="min(100%, 12rem)" autoFlow="auto-fit" spacing="sm">
            <Stack component="section" aria-label="Total group expenses" gap={2}><Text c="dimmed" size="sm">Total group expenses</Text><Text fw={700} size="xl" className={styles.amount}>{data.totalExpenses.toString()}</Text></Stack>
            <Stack component="section" aria-label="Remaining to settle" gap={2}><Text c="dimmed" size="sm">Remaining to settle</Text><Text fw={700} size="xl" className={styles.amount}>{data.remaining.toString()}</Text></Stack>
        </SimpleGrid><Divider my="md" /><Group justify="flex-end" wrap="wrap">
            <Button component={Link} href={financeSectionHref('settlements', context.groupId, context.maxRevision)} variant="default">View settlements</Button>
            {writeEligibility(context, data.state, data.items, caller, 'settlement') === 'eligible' && <Button component={Link} href={settlementCreateHref(context.groupId)}>Record settlement</Button>}
        </Group></Card>
        <Stack gap="md">
            <Title order={3} size="h4" mt="md">Group balances</Title>
            <Text size="sm" c="dimmed">Net positions within the group, not amounts payable to particular participants.</Text>
            {rows.length === 0 ? <Text size="sm" c="dimmed">No financial actors yet.</Text> : <Stack component="ul" role="list" aria-label="Group balances" gap="md" p={0} m={0} style={{ listStyle: 'none' }}>
                {rows.map(item => <Stack component="li" key={item.userId} gap="xs" className={styles.balanceRow}>
                    <div className={styles.balanceIdentityRow}>
                        <div className={styles.balanceIdentity}><FinanceIdentity userId={item.userId} identities={identities} status={item.status} /></div>
                        <Stack gap={0} className={styles.balanceAmount}><Text fw={650} className={styles.amount} data-position={position(item.balance)}>{signed(item.balance)}</Text><Text size="xs" c="dimmed">{position(item.balance) === 'credit' ? 'Is owed overall' : position(item.balance) === 'debit' ? 'Owes overall' : 'Settled'}</Text></Stack>
                    </div><BalanceBar amount={item.balance} maximum={maximum} />
                </Stack>)}
            </Stack>}
            {rows.length > 0 && <Group justify="space-between" gap="xs" aria-hidden="true"><Text size="xs" c="dimmed">Owes</Text><Text size="xs" c="dimmed">Zero</Text><Text size="xs" c="dimmed">Is owed</Text></Group>}
            {identities.unavailable && <Text c="dimmed" size="xs">Some names are unavailable. Financial amounts are unaffected.</Text>}
        </Stack>
    </Stack>;
}
