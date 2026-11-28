'use client';
import { Divider, Group, Stack, Text, TextInput } from '@mantine/core';
import type { ActorRef } from '@/core/finance/models';
import { Money } from '@/core/finance/money';
import type { Allocation } from '@/core/finance/splitting';
import { FinanceIdentity, type FinanceIdentities } from '../FinanceIdentity';
import { memberIdentityLabel, shortUserId } from '@/components/participants/user-presentation';
import { parseAmount } from './expense-draft';
import styles from '../finance.module.scss';

interface ParticipantsProps { identities: FinanceIdentities; actors: readonly ActorRef[] }
export function AllocationPreview({ allocations, identities, actors }: ParticipantsProps & { allocations: readonly Allocation[] }) {
    return <Stack component="ul" aria-label="Allocation preview" gap="sm" p={0} m={0} style={{ listStyle: 'none' }}>
        {allocations.map(a => <Group component="li" key={a.participantId} justify="space-between" wrap="wrap" gap="xs"><div className={styles.identity}><FinanceIdentity userId={a.participantId} identities={identities} status={actors.find(x => x.userId === a.participantId)?.status} wrapName /></div><Text fw={600} className={styles.amount}>{a.amount.toString()}</Text></Group>)}
    </Stack>;
}
export function SplitTotals({ total, allocated }: { total: Money; allocated: Money }) {
    const remaining = total.subtract(allocated);
    return <Stack gap="xs" role="status" aria-label="Allocation totals"><Divider /><Group justify="space-between"><Text>Total expense</Text><Text fw={600} className={styles.amount}>{total.toString()}</Text></Group>
        <Group justify="space-between"><Text>Allocated</Text><Text fw={600} className={styles.amount}>{allocated.toString()}</Text></Group>
        <Group justify="space-between"><Text>Remaining</Text><Text fw={600} c={remaining.amountMinor === BigInt(0) ? undefined : 'red'} className={styles.amount}>{remaining.toString()}</Text></Group></Stack>;
}
export function EqualSplitEditor({ allocations, total, ...participants }: ParticipantsProps & { allocations: readonly Allocation[]; total: Money }) {
    return <Stack gap="sm"><Text size="sm" c="dimmed">The total is distributed equally. Any remaining cents are assigned deterministically.</Text><AllocationPreview allocations={allocations} {...participants} /><SplitTotals total={total} allocated={allocations.reduce((sum, allocation) => sum.add(allocation.amount), new Money(BigInt(0)))} /></Stack>;
}
export function FixedSplitEditor({ ids, values, total, identities, actors, errors, disabled, onChange }: ParticipantsProps & { ids: readonly string[]; values: Readonly<Record<string, string>>; total: Money; errors?: Readonly<Record<string, string>>; disabled: boolean; onChange: (id: string, value: string) => void }) {
    const allocated = ids.reduce((sum, id) => sum.add(parseAmount(values[id] ?? '') ?? new Money(BigInt(0))), new Money(BigInt(0)));
    return <Stack gap="sm"><Text size="sm" c="dimmed">Enter an exact amount for each participant, including zero where appropriate. Unset or invalid amounts must be corrected.</Text>
        {ids.map(id => <Group key={id} wrap="wrap" align="center" gap="xs"><div className={styles.identity}><FinanceIdentity userId={id} identities={identities} status={actors.find(a => a.userId === id)?.status} wrapName /></div>
            <TextInput id={`expense-share-${id}`} aria-label={`Share for ${memberIdentityLabel(identities.values.get(id), identities.secondaryIds.get(id) ?? shortUserId(id))}`} inputMode="decimal" rightSection={total.currency.symbol} rightSectionPointerEvents="none" className={styles.shareInput} value={values[id] ?? ''} error={errors?.[id] ?? (values[id] && !parseAmount(values[id]) ? 'Enter a valid nonnegative amount.' : undefined)} disabled={disabled} onChange={e => onChange(id, e.currentTarget.value)} /></Group>)}
        <SplitTotals total={total} allocated={allocated} /></Stack>;
}
