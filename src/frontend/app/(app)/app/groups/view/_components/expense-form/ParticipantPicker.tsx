'use client';
import { assertUniqueBy } from '@/lib/collections';
import { Group, Pill, Scroller, Stack } from '@mantine/core';
import type { ActorRef } from '@/core/finance/models';
import { CompactUserIdentity } from '@/components/participants/CompactUserIdentity';
import { memberIdentityLabel, shortUserId } from '@/components/participants/user-presentation';
import type { FinanceIdentities } from '../FinanceIdentity';
import { FinanceActorSelect } from '../FinanceActorSelect';
import styles from '../finance.module.scss';

export function ParticipantPicker({ actors, selected, identities, disabled, error, onChange }: { actors: readonly ActorRef[]; selected: readonly string[]; identities: FinanceIdentities; disabled: boolean; error?: string; onChange: (ids: readonly string[]) => void }) {
    assertUniqueBy(selected, id => id, 'Selected participant pills');
    // Selected actors are omitted from Select; assert before constructing the status map.
    assertUniqueBy(actors, actor => actor.userId, 'Participant choices');
    const byId = new Map(actors.map(a => [a.userId, a]));
    const selectedIds = new Set(selected);
    const label = (id: string) => memberIdentityLabel(identities.values.get(id), identities.secondaryIds.get(id) ?? shortUserId(id));
    return <Stack gap="xs">
        <FinanceActorSelect actors={actors.filter(actor => !selectedIds.has(actor.userId))} identities={identities} id="expense-participants" label={`Participants (${selectedIds.size} selected)`}
            value={null} append required={selected.length === 0} disabled={disabled} error={error} onChange={id => {
                if (id && byId.has(id) && !selectedIds.has(id)) onChange([...selected, id]);
            }} />
        {selected.length > 0 && <Scroller className={styles.participantScroll} edgeGradientColor="var(--sw-surface)" controlSize="sm" role="region" aria-label="Selected participant list">
            <Group gap="xs" wrap="nowrap" className={styles.participantPills} role="group" aria-label="Selected participants">
                {selected.map(id => <Pill key={id} withRemoveButton={!disabled} disabled={disabled} onRemove={() => onChange(selected.filter(value => value !== id))} removeButtonProps={{ 'aria-label': `Remove ${label(id)}`, 'aria-hidden': false, tabIndex: 0 }} className={styles.participantPill} classNames={{ label: styles.participantPillLabel, remove: styles.participantPillRemove }}>
                    <CompactUserIdentity distinguish userId={id} profile={identities.values.get(id)} secondaryId={identities.secondaryIds.get(id)} status={!byId.has(id) ? 'Unavailable' : byId.get(id)?.status === 'inactive' ? 'Left' : undefined} />
                </Pill>)}
            </Group>
        </Scroller>}
    </Stack>;
}
