-- Blobs are deleted later than the assets that used them.
--
-- An artifact is a row here and a file in a blob store, and no transaction covers both.
-- Until now every place that replaced or deleted a row took care of the file itself:
-- some deleted it before the commit, most did not delete it at all, and nothing found
-- what they left behind.
--
-- V25 and V26 belong to other changes of the same release.

-- ---------------------------------------------------------------------------
-- 1. Blobs to be deleted
-- ---------------------------------------------------------------------------
--
-- The task blobstore.compact deletes the file when the entry is older than
-- megarepo.storage.deletion-grace-period and no asset uses the blob by then. Until
-- that moment a download that is running can finish, and a database backup still
-- finds the files it refers to.
CREATE TABLE blob_deletions (
    blob_ref  VARCHAR(500) PRIMARY KEY,
    size      BIGINT,
    marked_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_blob_deletions_marked_at ON blob_deletions (marked_at);

-- The database makes the entries, not the application: this way they are part of the
-- transaction that changes the asset, whoever changes it. Deleting a repository
-- deletes its assets by a cascade that no code of the application sees.
--
-- Another asset can still use the same blob; Docker images share their layers. That
-- is looked up when the file is about to be deleted, not here.
CREATE FUNCTION mark_blobs_of_deleted_assets() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO blob_deletions (blob_ref, size)
    SELECT blob_ref, MAX(size)
    FROM deleted_assets
    WHERE blob_ref IS NOT NULL
    GROUP BY blob_ref
    ORDER BY blob_ref
    ON CONFLICT (blob_ref) DO UPDATE SET marked_at = EXCLUDED.marked_at;
    RETURN NULL;
END
$$;

CREATE TRIGGER assets_deleted
    AFTER DELETE ON assets
    REFERENCING OLD TABLE AS deleted_assets
    FOR EACH STATEMENT
    EXECUTE FUNCTION mark_blobs_of_deleted_assets();

CREATE FUNCTION mark_replaced_blob() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO blob_deletions (blob_ref, size)
    VALUES (OLD.blob_ref, OLD.size)
    ON CONFLICT (blob_ref) DO UPDATE SET marked_at = EXCLUDED.marked_at;
    RETURN NULL;
END
$$;

CREATE TRIGGER assets_blob_replaced
    AFTER UPDATE OF blob_ref ON assets
    FOR EACH ROW
    WHEN (OLD.blob_ref IS NOT NULL AND OLD.blob_ref IS DISTINCT FROM NEW.blob_ref)
    EXECUTE FUNCTION mark_replaced_blob();

-- ---------------------------------------------------------------------------
-- 2. Files and assets that do not match
-- ---------------------------------------------------------------------------
--
-- What the task blobstore.check found last, per blob store: files no asset uses,
-- which earlier versions left behind, and assets without their file. It reports, and
-- deletes nothing unless megarepo.storage.remove-orphaned-files is on.
CREATE TABLE blob_store_checks (
    blob_store_name VARCHAR(200) PRIMARY KEY REFERENCES blob_stores(name) ON DELETE CASCADE,
    checked_at      TIMESTAMPTZ NOT NULL,
    report          JSONB       NOT NULL
);

-- Weekly, because it reads the directory of every file; for the first time an hour
-- after the upgrade, so that the administrator soon knows what there is.
INSERT INTO scheduled_tasks (name, type, cron_expression, config, next_run)
VALUES ('Check blob stores', 'blobstore.check', '0 0 5 ? * SUN', '{}', NOW() + INTERVAL '1 hour');
