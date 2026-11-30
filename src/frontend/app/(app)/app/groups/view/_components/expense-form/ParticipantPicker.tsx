'use client';
import { assertUniqueBy } from '@/lib/collections';
import { Group, Pill, Scroller, Select, Stack } from '@mantine/core';
import { useState } from 'react';
import type { ActorRef } from '@/core/finance/models';
import { CompactUserIdentity } from '@/components/participants/CompactUserIdentity';
import { memberIdentityLabel, shortUserId } from '@/components/participants/user-presentation';
import { FinanceIdentity, type FinanceIdentities } from '../FinanceIdentity';
import styles from '../finance.module.scss';

export function ParticipantPicker({ actors, selected, identities, disabled, error, onChange }: { actors: readonly ActorRef[]; selected: readonly string[]; identities: FinanceIdentities; disabled: boolean; error?: string; onChange: (ids: readonly string[]) => void }) {
    const [search, setSearch] = useState('');
    assertUniqueBy(selected, id => id, 'Selected participant pills');
    // Selected actors are omitted from Select; assert before constructing the status map.
    assertUniqueBy(actors, actor => actor.userId, 'Participant choices');
    const byId = new Map(actors.map(a => [a.userId, a]));
    const selectedIds = new Set(selected);
    const label = (id: string) => memberIdentityLabel(identities.values.get(id), identities.secondaryIds.get(id) ?? shortUserId(id));
    const optionLabel = (id: string) => `${label(id)}${byId.get(id)?.status === 'inactive' ? ' (Left)' : ''}${!byId.has(id) ? ' (Unavailable)' : ''}`;
    return <Stack gap="xs">
        <Select id="expense-participants" label={`Participants (${selectedIds.size} selected)`} withAsterisk aria-required={selected.length === 0} searchable placeholder="Search participants" nothingFoundMessage="No matching participants"
            data={actors.filter(actor => !selectedIds.has(actor.userId)).map(actor => ({ value: actor.userId, label: optionLabel(actor.userId) }))}
            value={null} searchValue={search} onSearchChange={setSearch} onChange={id => {
                if (!disabled && id && byId.has(id) && !selectedIds.has(id)) onChange([...selected, id]);
                setSearch('');
            }} disabled={disabled} error={error} maxDropdownHeight={280} withCheckIcon={false}
            renderOption={({ option }) => <FinanceIdentity userId={option.value} identities={identities} status={byId.get(option.value)?.status} wrapName />} />
        {selected.length > 0 && <Scroller className={styles.participantScroll} edgeGradientColor="var(--sw-surface)" controlSize="sm" role="region" aria-label="Selected participant list">
            <Group gap="xs" wrap="nowrap" className={styles.participantPills} role="group" aria-label="Selected participants">
                {selected.map(id => <Pill key={id} withRemoveButton={!disabled} disabled={disabled} onRemove={() => onChange(selected.filter(value => value !== id))} removeButtonProps={{ 'aria-label': `Remove ${label(id)}`, 'aria-hidden': false, tabIndex: 0 }} className={styles.participantPill} classNames={{ label: styles.participantPillLabel }}>
                    <CompactUserIdentity userId={id} profile={identities.values.get(id)} secondaryId={identities.secondaryIds.get(id)} status={!byId.has(id) ? 'Unavailable' : byId.get(id)?.status === 'inactive' ? 'Left' : undefined} />
                </Pill>)}
            </Group>
        </Scroller>}
    </Stack>;
}
