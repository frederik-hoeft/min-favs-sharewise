'use client';
import { Divider, Group, Stack, Text, TextInput } from '@mantine/core';
import type { ActorRef, Allocation } from '@/core/finance/models';
import { Money } from '@/core/finance/money';
import { sumAllocations } from '@/core/finance/splitting';
import { FinanceIdentity, type FinanceIdentities } from '../FinanceIdentity';
import { FinanceAllocationList } from '../FinanceAllocationList';
import { memberIdentityLabel, shortUserId } from '@/components/participants/user-presentation';
import { parseAmount, SHARE_AMOUNT_ERROR } from '../amount-input';
import styles from '../finance.module.scss';

interface ParticipantsProps { identities: FinanceIdentities; actors: readonly ActorRef[] }
export function SplitTotals({ total, allocated }: { total: Money; allocated: Money }) {
    const remaining = total.subtract(allocated);
    return <Stack gap="xs" role="status" aria-label="Allocation totals"><Divider /><Group justify="space-between"><Text>Total expense</Text><Text fw={600} className={styles.amount}>{total.toString()}</Text></Group>
        <Group justify="space-between"><Text>Allocated</Text><Text fw={600} className={styles.amount}>{allocated.toString()}</Text></Group>
        <Group justify="space-between"><Text>Remaining</Text><Text fw={600} c={remaining.amountMinor === BigInt(0) ? undefined : 'red'} className={styles.amount}>{remaining.toString()}</Text></Group></Stack>;
}
export function EqualSplitEditor({ allocations, total, ...participants }: ParticipantsProps & { allocations: readonly Allocation[]; total: Money }) {
    return <Stack gap="sm"><Text size="sm" c="dimmed">The total is distributed equally. Any remaining cents are assigned deterministically.</Text><FinanceAllocationList distinguish label="Allocation preview" allocations={allocations} {...participants} /><SplitTotals total={total} allocated={sumAllocations(allocations, total.currency)} /></Stack>;
}
export function FixedSplitEditor({ ids, values, total, identities, actors, errors, disabled, onChange }: ParticipantsProps & { ids: readonly string[]; values: Readonly<Record<string, string>>; total: Money; errors?: Readonly<Record<string, string>>; disabled: boolean; onChange: (id: string, value: string) => void }) {
    const allocated = ids.reduce((sum, id) => sum.add(parseAmount(values[id] ?? '') ?? new Money(BigInt(0))), new Money(BigInt(0)));
    return <Stack gap="sm"><Text size="sm" c="dimmed">Enter an exact amount for each participant, including zero where appropriate. Unset or invalid amounts must be corrected.</Text>
        {ids.map(id => <Group key={id} wrap="wrap" align="center" gap="xs"><div className={styles.identity}><FinanceIdentity userId={id} identities={identities} status={actors.find(a => a.userId === id)?.status} wrapName distinguish /></div>
            <TextInput id={`expense-share-${id}`} aria-label={`Share for ${memberIdentityLabel(identities.values.get(id), identities.secondaryIds.get(id) ?? shortUserId(id))}`} inputMode="decimal" rightSection={total.currency.symbol} rightSectionPointerEvents="none" className={styles.shareInput} value={values[id] ?? ''} error={errors?.[id] ?? (values[id] && !parseAmount(values[id]) ? SHARE_AMOUNT_ERROR : undefined)} disabled={disabled} onChange={e => onChange(id, e.currentTarget.value)} /></Group>)}
        <SplitTotals total={total} allocated={allocated} /></Stack>;
}
