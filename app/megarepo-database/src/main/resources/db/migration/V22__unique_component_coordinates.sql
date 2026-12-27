-- One component row per coordinate, also when it has no namespace.
--
-- V1 declared UNIQUE (repository_id, namespace, name, version). PostgreSQL
-- treats NULLs in such a constraint as different from each other, so it never
-- applied to components without a namespace: every PyPI and NuGet package,
-- every unscoped npm package, every raw file in the root directory. Two clients
-- fetching two files of the same new version at the same time (the wheels of a
-- release for two platforms, a .nupkg and its .nuspec) could each insert a row.
-- From then on every lookup of that component found two rows where the code
-- expects at most one, and each further file of that version failed with a 500.
--
-- This migration merges such duplicates and then closes the gap. Nothing that
-- can be downloaded is lost: assets move to the row that stays, and only the
-- emptied duplicates are deleted.
--
-- It runs in one transaction. If it fails, the database is exactly as before.

-- NULLS NOT DISTINCT needs PostgreSQL 15; the documented minimum is 16. Without
-- this check an older server would report a bare syntax error.
DO $$
BEGIN
    IF current_setting('server_version_num')::int < 150000 THEN
        RAISE EXCEPTION 'MegaRepo requires PostgreSQL 16 or newer, but this server is version %. '
            'Nothing was changed. Upgrade PostgreSQL, or start the previous MegaRepo version again.',
            current_setting('server_version');
    END IF;
END
$$;

-- Keeps an instance that is still running from adding a duplicate between the
-- clean-up and the new constraint. Reads go on.
LOCK TABLE components, assets IN SHARE ROW EXCLUSIVE MODE;

-- The oldest row of each coordinate stays; the id only breaks ties, so that the
-- outcome does not depend on the physical order of the table.
CREATE TEMPORARY TABLE component_duplicates ON COMMIT DROP AS
SELECT ranked.id AS duplicate_id, ranked.keep_id
FROM (SELECT id,
             first_value(id) OVER (PARTITION BY repository_id, name, version
                                   ORDER BY created_at, id) AS keep_id
      FROM components
      WHERE namespace IS NULL) ranked
WHERE ranked.id <> ranked.keep_id;

CREATE INDEX ON component_duplicates (duplicate_id);
ANALYZE component_duplicates;

-- Attributes (description, licence, NuGet dependencies, …) are combined. Where
-- both rows have a key, the row that stays wins.
UPDATE components kept
SET attributes = merged.attributes || kept.attributes
FROM (SELECT d.keep_id, jsonb_object_agg(entry.key, entry.value
                                        ORDER BY c.created_at DESC, c.id) AS attributes
      FROM component_duplicates d
      JOIN components c ON c.id = d.duplicate_id AND jsonb_typeof(c.attributes) = 'object'
      CROSS JOIN LATERAL jsonb_each(c.attributes) entry
      GROUP BY d.keep_id) merged
WHERE kept.id = merged.keep_id
  AND jsonb_typeof(kept.attributes) = 'object';

UPDATE assets a
SET component_id = d.keep_id
FROM component_duplicates d
WHERE a.component_id = d.duplicate_id;

UPDATE firewall_quarantine q
SET component_id = d.keep_id
FROM component_duplicates d
WHERE q.component_id = d.duplicate_id;

DELETE FROM components c
USING component_duplicates d
WHERE c.id = d.duplicate_id;

ALTER TABLE components
    DROP CONSTRAINT IF EXISTS components_repository_id_namespace_name_version_key,
    ADD CONSTRAINT components_coordinates_key
        UNIQUE NULLS NOT DISTINCT (repository_id, namespace, name, version);
