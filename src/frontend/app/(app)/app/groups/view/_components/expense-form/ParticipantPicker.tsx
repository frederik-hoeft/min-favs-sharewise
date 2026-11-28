'use client';
import { Button, Group, MultiSelect, Pill, Stack, Text } from '@mantine/core';
import type { ActorRef } from '@/core/finance/models';
import { UserAvatar } from '@/components/participants/UserAvatar';
import { memberIdentityLabel, shortUserId, userDisplayLabel } from '@/components/participants/user-presentation';
import { FinanceIdentity, type FinanceIdentities } from '../FinanceIdentity';
import styles from '../finance.module.scss';

export function ParticipantPicker({ actors, selected, identities, disabled, error, onChange }: { actors: readonly ActorRef[]; selected: readonly string[]; identities: FinanceIdentities; disabled: boolean; error?: string; onChange: (ids: readonly string[]) => void }) {
    const byId = new Map(actors.map(a => [a.userId, a]));
    const ids = [...new Set([...actors.map(a => a.userId), ...selected])];
    const label = (id: string) => memberIdentityLabel(identities.values.get(id), identities.secondaryIds.get(id) ?? shortUserId(id));
    return <Stack gap="xs">
        <MultiSelect id="expense-participants" label="Participants" required searchable placeholder="Search participants" nothingFoundMessage="No matching participants"
            data={ids.map(id => ({ value: id, label: `${label(id)}${byId.get(id)?.status === 'inactive' ? ' (Former)' : ''}${!byId.has(id) ? ' (Unavailable)' : ''}`, disabled: !byId.has(id) }))}
            value={[...selected]} onChange={onChange} disabled={disabled} error={error} maxDropdownHeight={280}
            renderOption={({ option }) => <FinanceIdentity userId={option.value} identities={identities} status={byId.get(option.value)?.status} wrapName />}
            renderPill={({ option, onRemove, disabled: pillDisabled }) => {
                const id = String(option.value); const profile = identities.values.get(id);
                return <Pill withRemoveButton={!pillDisabled && !disabled} disabled={disabled} onRemove={onRemove} removeButtonProps={{ 'aria-label': `Remove ${label(id)}`, 'aria-hidden': false, tabIndex: 0 }} className={styles.participantPill}>
                    <Group gap={4} wrap="nowrap"><UserAvatar userId={id} size="xs" displayName={profile?.status === 'resolved' || profile?.status === 'unavailable' ? profile.displayName : undefined} />
                        <Text component="span" size="xs" truncate title={option.label}><bdi>{userDisplayLabel(profile)}</bdi> <bdi dir="ltr">{identities.secondaryIds.get(id) ?? shortUserId(id)}</bdi>{!byId.has(id) ? ' (Unavailable)' : byId.get(id)?.status === 'inactive' ? ' (Former)' : ''}</Text></Group>
                </Pill>;
            }} />
        <Group justify="space-between" wrap="wrap" gap="xs"><Text size="sm" c="dimmed">{selected.length} selected</Text><Group gap="xs">
            <Button type="button" size="compact-sm" variant="subtle" disabled={disabled || actors.length === 0} onClick={() => onChange(actors.map(a => a.userId))}>Select all</Button>
            <Button type="button" size="compact-sm" variant="subtle" disabled={disabled || selected.length === 0} onClick={() => onChange([])}>Deselect all</Button>
        </Group></Group>
    </Stack>;
}
