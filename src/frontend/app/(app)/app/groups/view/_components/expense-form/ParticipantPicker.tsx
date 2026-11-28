'use client';
import { Button, Group, Pill, ScrollArea, Select, Stack, Text } from '@mantine/core';
import { useState } from 'react';
import type { ActorRef } from '@/core/finance/models';
import { UserAvatar } from '@/components/participants/UserAvatar';
import { memberIdentityLabel, shortUserId, userDisplayLabel } from '@/components/participants/user-presentation';
import { FinanceIdentity, type FinanceIdentities } from '../FinanceIdentity';
import styles from '../finance.module.scss';

export function ParticipantPicker({ actors, selected, identities, disabled, error, onChange }: { actors: readonly ActorRef[]; selected: readonly string[]; identities: FinanceIdentities; disabled: boolean; error?: string; onChange: (ids: readonly string[]) => void }) {
    const byId = new Map(actors.map(a => [a.userId, a]));
    const [search, setSearch] = useState('');
    const selectedIds = new Set(selected);
    const label = (id: string) => memberIdentityLabel(identities.values.get(id), identities.secondaryIds.get(id) ?? shortUserId(id));
    const optionLabel = (id: string) => `${label(id)}${byId.get(id)?.status === 'inactive' ? ' (Left)' : ''}${!byId.has(id) ? ' (Unavailable)' : ''}`;
    return <Stack gap="xs">
        <Select id="expense-participants" label="Participants" withAsterisk aria-required={selected.length === 0} searchable placeholder="Search participants" nothingFoundMessage="No matching participants"
            data={actors.filter(actor => !selectedIds.has(actor.userId)).map(actor => ({ value: actor.userId, label: optionLabel(actor.userId) }))}
            value={null} searchValue={search} onSearchChange={setSearch} onChange={id => {
                if (!disabled && id && byId.has(id) && !selectedIds.has(id)) onChange([...selected, id]);
                setSearch('');
            }} disabled={disabled} error={error} maxDropdownHeight={280} withCheckIcon={false}
            renderOption={({ option }) => <FinanceIdentity userId={option.value} identities={identities} status={byId.get(option.value)?.status} wrapName />} />
        {selected.length > 0 && <ScrollArea.Autosize mah="8rem" scrollbars="y" type="auto" offsetScrollbars="present" classNames={{ content: styles.participantScrollContent }}>
            <Group gap="xs" wrap="wrap" role="group" aria-label="Selected participants">
                {selected.map(id => {
                    const profile = identities.values.get(id);
                    return <Pill key={id} withRemoveButton={!disabled} disabled={disabled} onRemove={() => onChange(selected.filter(value => value !== id))} removeButtonProps={{ 'aria-label': `Remove ${label(id)}`, 'aria-hidden': false, tabIndex: 0 }} className={styles.participantPill} classNames={{ label: styles.participantPillLabel }}>
                        <Group gap={4} wrap="nowrap" className={styles.pillIdentity}><UserAvatar userId={id} size="xs" displayName={profile?.status === 'resolved' || profile?.status === 'unavailable' ? profile.displayName : undefined} />
                            <Text component="span" size="xs" truncate title={optionLabel(id)} className={styles.pillName}><bdi>{userDisplayLabel(profile)}</bdi></Text>
                            <Text component="span" size="xs" truncate title={optionLabel(id)} className={styles.pillIdentifier}><bdi dir="ltr">{identities.secondaryIds.get(id) ?? shortUserId(id)}</bdi>{!byId.has(id) ? ' (Unavailable)' : byId.get(id)?.status === 'inactive' ? ' (Left)' : ''}</Text></Group>
                    </Pill>;
                })}
            </Group>
        </ScrollArea.Autosize>}
        <Group justify="space-between" wrap="wrap" gap="xs"><Text size="sm" c="dimmed">{selected.length} selected</Text><Group gap="xs">
            <Button type="button" size="compact-sm" variant="subtle" disabled={disabled || actors.length === 0} onClick={() => onChange(actors.map(a => a.userId))}>Select all</Button>
            <Button type="button" size="compact-sm" variant="subtle" disabled={disabled || selected.length === 0} onClick={() => onChange([])}>Deselect all</Button>
        </Group></Group>
    </Stack>;
}
