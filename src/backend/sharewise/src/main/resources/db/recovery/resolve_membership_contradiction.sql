-- Operator script, not a migration: resolves a contradicting Group membership fact in Finance.
-- Procedure and interpretation of the results: docs/development.md, "Resolve a contradicting
-- membership fact". Contract: docs/architecture/messaging.md.
--
-- Run with psql as sharewise_migrator and the variables group_id, user_id and revision.
\set ON_ERROR_STOP on

BEGIN ISOLATION LEVEL READ COMMITTED;
SET LOCAL lock_timeout = '10s';

-- psql does not substitute variables inside the dollar-quoted block below.
SELECT set_config('sharewise.recovery_group_id', :'group_id', true) AS group_id,
       set_config('sharewise.recovery_revision', :'revision', true) AS revision;

-- Same rows, in the same order, as the application: no membership change, then no Finance
-- delivery, can interleave. A missing root would lock nothing, so it aborts the transaction.
-- So does a revision that Group has not reached: settling it would leave the actor ahead of Group,
-- and Finance would discard Group's next facts as stale.
DO $$
DECLARE
    recovered_group uuid := current_setting('sharewise.recovery_group_id')::uuid;
    recovered_revision bigint := current_setting('sharewise.recovery_revision')::bigint;
    group_revision bigint;
BEGIN
    SELECT membership_revision INTO group_revision
    FROM groups.groups WHERE id = recovered_group FOR UPDATE;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Group root % does not exist', recovered_group
            USING HINT = 'Nothing was changed. Investigate manually before any recovery.';
    END IF;

    IF recovered_revision > group_revision THEN
        RAISE EXCEPTION 'Revision % exceeds membership revision % of group %',
            recovered_revision, group_revision, recovered_group
            USING HINT = 'Nothing was changed. Investigate manually before any recovery.';
    END IF;

    PERFORM FROM finance.groups WHERE id = recovered_group FOR UPDATE;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Finance root % does not exist', recovered_group
            USING HINT = 'Nothing was changed. Investigate manually before any recovery.';
    END IF;
END;
$$;

-- Nothing to resolve unless the pair's publication that disagrees with the actor is outstanding, in
-- any status; otherwise an old command would apply a later membership to this revision. Evaluated
-- once, after the locks and before the change, because correcting the actor alters the answer.
SELECT set_config('sharewise.recovery_outstanding', EXISTS (
    SELECT 1
    FROM finance.actors a
    JOIN messaging.event_publication p
      ON p.listener_id = CASE WHEN a.deleted THEN 'finance.membership-added.v1'
                              ELSE 'finance.membership-removed.v1' END
    WHERE a.group_id = :'group_id'::uuid AND a.user_id = :'user_id'::uuid
      AND a.upstream_revision = :'revision'::bigint
      AND p.serialized_event::jsonb @> jsonb_build_object(
          'groupId', :'group_id'::uuid, 'userId', :'user_id'::uuid, 'membershipRevision', :'revision'::bigint)
    )::text, true) AS contradiction_outstanding;

-- Adopt Group's current membership, only while the actor is at the contradicted revision.
UPDATE finance.actors a
SET deleted = g.removed
FROM (SELECT NOT EXISTS (
          SELECT 1 FROM groups.group_members
          WHERE group_id = :'group_id'::uuid AND user_id = :'user_id'::uuid) AS removed) g
WHERE a.group_id = :'group_id'::uuid AND a.user_id = :'user_id'::uuid
  AND a.upstream_revision = :'revision'::bigint AND a.deleted <> g.removed
  AND current_setting('sharewise.recovery_outstanding')::boolean
RETURNING a.group_id, a.user_id, a.deleted, a.upstream_revision;

-- Settle both facts of the pair, under the same guards.
DELETE FROM messaging.event_publication p
USING finance.actors a
WHERE a.group_id = :'group_id'::uuid AND a.user_id = :'user_id'::uuid
  AND a.upstream_revision = :'revision'::bigint
  AND current_setting('sharewise.recovery_outstanding')::boolean
  AND p.listener_id IN ('finance.membership-added.v1', 'finance.membership-removed.v1')
  AND p.serialized_event::jsonb @> jsonb_build_object(
      'groupId', :'group_id'::uuid, 'userId', :'user_id'::uuid, 'membershipRevision', :'revision'::bigint)
RETURNING p.id, p.listener_id, p.status;

COMMIT;
