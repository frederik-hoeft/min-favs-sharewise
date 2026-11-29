-- Operator script, not a migration: resolves a contradicting Group membership fact in Finance.
-- Procedure and interpretation of the results: docs/development.md, "Resolve a contradicting
-- membership fact". Contract: docs/architecture/messaging.md.
--
-- Run with psql as sharewise_migrator and the variables group_id, user_id and revision.
\set ON_ERROR_STOP on

BEGIN ISOLATION LEVEL READ COMMITTED;
SET LOCAL lock_timeout = '10s';

-- psql does not substitute variables inside the dollar-quoted block below.
SELECT set_config('sharewise.recovery_group_id', :'group_id', true) AS group_id;

-- Same rows, in the same order, as the application: no membership change, then no Finance
-- delivery, can interleave. A missing root would lock nothing, so it aborts the transaction.
DO $$
DECLARE
    recovered_group uuid := current_setting('sharewise.recovery_group_id')::uuid;
BEGIN
    PERFORM FROM groups.groups WHERE id = recovered_group FOR UPDATE;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Group root % does not exist', recovered_group
            USING HINT = 'Nothing was changed. Investigate manually before any recovery.';
    END IF;

    PERFORM FROM finance.groups WHERE id = recovered_group FOR UPDATE;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Finance root % does not exist', recovered_group
            USING HINT = 'Nothing was changed. Investigate manually before any recovery.';
    END IF;
END;
$$;

-- Adopt Group's current membership, only while the actor is at the contradicted revision.
UPDATE finance.actors a
SET deleted = g.removed
FROM (SELECT NOT EXISTS (
          SELECT 1 FROM groups.group_members
          WHERE group_id = :'group_id'::uuid AND user_id = :'user_id'::uuid) AS removed) g
WHERE a.group_id = :'group_id'::uuid AND a.user_id = :'user_id'::uuid
  AND a.upstream_revision = :'revision'::bigint AND a.deleted <> g.removed
RETURNING a.group_id, a.user_id, a.deleted, a.upstream_revision;

-- Settle both facts of the pair, under the same guard.
DELETE FROM messaging.event_publication p
USING finance.actors a
WHERE a.group_id = :'group_id'::uuid AND a.user_id = :'user_id'::uuid
  AND a.upstream_revision = :'revision'::bigint
  AND p.listener_id IN ('finance.membership-added.v1', 'finance.membership-removed.v1')
  AND p.serialized_event::jsonb @> jsonb_build_object(
      'groupId', :'group_id'::uuid, 'userId', :'user_id'::uuid, 'membershipRevision', :'revision'::bigint)
RETURNING p.id, p.listener_id, p.status;

COMMIT;
