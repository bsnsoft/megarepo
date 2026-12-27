-- npm dist-tags.
--
-- Until now "latest" was simply the version created last, and "npm publish --tag"
-- was ignored. A tag belongs to a version: when the version goes, so does the tag.
CREATE TABLE npm_dist_tags (
    repository_id UUID          NOT NULL REFERENCES repositories(id) ON DELETE CASCADE,
    package_name  VARCHAR(1001) NOT NULL,
    tag           VARCHAR(200)  NOT NULL,
    component_id  UUID          NOT NULL REFERENCES components(id) ON DELETE CASCADE,
    updated_at    TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    PRIMARY KEY (repository_id, package_name, tag)
);
CREATE INDEX idx_npm_dist_tags_component ON npm_dist_tags(component_id);

-- Write policy of hosted repositories.
--
-- The setting was accepted but never applied, so every existing hosted repository
-- lets an upload replace a stored artifact. It is applied from this version on, and
-- this statement keeps what existing repositories do today:
--
--   * No value stored: ALLOW. MegaRepo never wrote a value itself — neither the
--     default repositories, the presets, the Nexus import nor the web UI did.
--   * A value MegaRepo does not know: ALLOW, for the same reason.
--   * ALLOW, ALLOW_ONCE or DENY: kept. Such a value can only come from a request
--     that asked for it by name.
--
-- The value also moves to its one place, storage.writePolicy; the flat writePolicy
-- was documented in the sample setup.
UPDATE repositories r
SET attributes = (r.attributes - 'writePolicy')
        || jsonb_build_object('storage',
               CASE WHEN jsonb_typeof(r.attributes -> 'storage') = 'object'
                    THEN r.attributes -> 'storage' ELSE '{}'::jsonb END
               || jsonb_build_object('writePolicy',
                      CASE WHEN chosen.policy IN ('ALLOW', 'ALLOW_ONCE', 'DENY')
                           THEN chosen.policy ELSE 'ALLOW' END))
FROM (SELECT id,
             upper(trim(COALESCE(attributes -> 'storage' ->> 'writePolicy',
                                 attributes ->> 'writePolicy'))) AS policy
      FROM repositories) AS chosen
WHERE chosen.id = r.id
  AND upper(r.type) = 'HOSTED';
