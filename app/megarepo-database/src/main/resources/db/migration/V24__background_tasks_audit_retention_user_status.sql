-- Background tasks that can be seen, happen once and recover; a limit for the
-- audit log; and user accounts repaired that the user dialog had broken.
--
-- V22 and V23 belong to other changes of the same release.

-- ---------------------------------------------------------------------------
-- 1. Task runs
-- ---------------------------------------------------------------------------
--
-- A task used to run inside one transaction: RUNNING was written and replaced by
-- WAITING before anybody could see it, and nothing kept a second instance from
-- running the same task. Now RUNNING is committed before the task starts and is
-- the lock at the same time. TaskRunStore holds the statements.
--
-- run_id      which run holds the task, so that a run that lost it cannot
--             overwrite the state of its successor
-- lease_until until when the lock is valid. The running instance extends it; if
--             it dies, the lock expires and the task can run again.
ALTER TABLE scheduled_tasks
    ADD COLUMN run_id      UUID,
    ADD COLUMN lease_until TIMESTAMPTZ;

UPDATE scheduled_tasks SET current_state = 'WAITING' WHERE current_state <> 'WAITING';

-- Two rows of the same type run the same code on the same data. The database
-- rules it out, because two instances could both look and see no other run.
CREATE UNIQUE INDEX uq_scheduled_tasks_active_type
    ON scheduled_tasks (type) WHERE current_state <> 'WAITING';

-- ---------------------------------------------------------------------------
-- 2. Audit log retention
-- ---------------------------------------------------------------------------
--
-- Deletes entries older than megarepo.audit.retention-days (default 180, 0 keeps
-- everything). THE FIRST RUN IS 24 HOURS AWAY ON PURPOSE: on an existing
-- installation it removes entries that nobody was told would go, and this leaves
-- time to change the setting or to export them. See docs/upgrade-guide.md.
INSERT INTO scheduled_tasks (name, type, cron_expression, config, next_run)
VALUES (
    'Purge old audit log entries',
    'audit.purge',
    '0 0 4 * * ?',
    '{}',
    NOW() + INTERVAL '24 hours'
);

-- ---------------------------------------------------------------------------
-- 3. Which assets use a blob
-- ---------------------------------------------------------------------------
--
-- Several assets can share one blob (Docker mounts a layer into another image
-- that way), so a blob may only be deleted when no row refers to it any more.
-- That question is asked once per deleted asset.
CREATE INDEX idx_assets_blob_ref ON assets (blob_ref);

-- ---------------------------------------------------------------------------
-- 4. User status
-- ---------------------------------------------------------------------------
--
-- The user dialog sent "active" and "disabled", and the server stored whatever it
-- was given. The login only knows the upper-case names and failed on everything
-- else, so none of these accounts could log in. Whoever was meant to be active is
-- active again; a value that means nothing stays locked out, as DISABLED.
UPDATE users
SET status = CASE UPPER(REGEXP_REPLACE(status, '[^A-Za-z]', '', 'g'))
        WHEN 'ACTIVE'         THEN 'ACTIVE'
        WHEN 'LOCKED'         THEN 'LOCKED'
        WHEN 'CHANGEPASSWORD' THEN 'CHANGE_PASSWORD'
        ELSE 'DISABLED'
    END
WHERE status NOT IN ('ACTIVE', 'LOCKED', 'DISABLED', 'CHANGE_PASSWORD');
