import { assertUniqueBy } from '@/lib/collections';
import { Group, Stack, Text } from '@mantine/core';
import type { ActorRef, Allocation } from '@/core/finance/models';
import { FinanceIdentity, type FinanceIdentities } from './FinanceIdentity';
import styles from './finance.module.scss';

/** Display stored or previewed shares without recalculating the supplied allocation. */
export function FinanceAllocationList({ label, allocations, identities, actors, distinguish = false }: { label: string; allocations: readonly Allocation[]; identities: FinanceIdentities; actors: readonly ActorRef[]; distinguish?: boolean }) {
    assertUniqueBy(allocations, a => a.participantId, 'Allocation list');
    assertUniqueBy(actors, actor => actor.userId, 'Allocation actor statuses');
    const statuses = new Map(actors.map(actor => [actor.userId, actor.status]));
    return <Stack component="ul" aria-label={label} gap="sm" p={0} m={0} style={{ listStyle: 'none' }}>
        {allocations.map(a => <Group component="li" key={a.participantId} justify="space-between" wrap="wrap" gap="xs">
            <div className={styles.identity}><FinanceIdentity userId={a.participantId} identities={identities} status={statuses.get(a.participantId)} wrapName distinguish={distinguish} /></div>
            <Text fw={600} className={styles.amount}>{a.amount.toString()}</Text>
        </Group>)}
    </Stack>;
}
