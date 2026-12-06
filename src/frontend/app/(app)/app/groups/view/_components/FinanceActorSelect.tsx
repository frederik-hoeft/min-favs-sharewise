'use client';
import { Select } from '@mantine/core';
import { useState } from 'react';
import { assertUniqueBy } from '@/lib/collections';
import type { ActorRef } from '@/core/finance/models';
import { memberIdentityLabel, shortUserId } from '@/components/participants/user-presentation';
import { FinanceIdentity, type FinanceIdentities } from './FinanceIdentity';

export function FinanceActorSelect({ actors, identities, id, label, value, disabled, error, onChange, append = false, required = true }: {
    actors: readonly ActorRef[]; identities: FinanceIdentities; id: string; label: string; value: string | null;
    disabled: boolean; error?: string; onChange: (id: string | null) => void; append?: boolean; required?: boolean;
}) {
    const [search, setSearch] = useState('');
    assertUniqueBy(actors, actor => actor.userId, 'Participant choices');
    const byId = new Map(actors.map(actor => [actor.userId, actor]));
    const options = actors.map(actor => ({ value: actor.userId,
        label: `${memberIdentityLabel(identities.values.get(actor.userId), identities.secondaryIds.get(actor.userId) ?? shortUserId(actor.userId))}${actor.status === 'inactive' ? ' (Left)' : ''}` }));
    return <Select id={id} label={label} withAsterisk aria-required={required} searchable placeholder="Search participants" nothingFoundMessage="No matching participants"
        data={options} value={value} searchValue={append ? search : undefined} onSearchChange={append ? setSearch : undefined} onChange={id => {
            if (!disabled && (id === null || byId.has(id))) onChange(id);
            if (append) setSearch('');
        }} disabled={disabled} error={error} maxDropdownHeight={280} withCheckIcon={false} clearable={!append} allowDeselect={false}
        renderOption={({ option }) => <FinanceIdentity userId={option.value} identities={identities} status={byId.get(option.value)?.status} wrapName distinguish />} />;
}
