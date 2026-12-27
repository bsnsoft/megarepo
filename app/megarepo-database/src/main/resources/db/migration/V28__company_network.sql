-- Company networks: certificates that take effect, private networks MegaRepo may
-- connect to, reverse proxies it believes, and a login brake that knows its users.
--
-- V25 to V27 belong to other changes of the same release.

-- ---------------------------------------------------------------------------
-- 1. Certificates
-- ---------------------------------------------------------------------------
--
-- Certificates added in the UI were stored and never used. From this version on
-- they are trusted for every outgoing connection. THE ONES THAT ARE ALREADY THERE
-- ARE NOT: nothing depends on them, since they never had an effect, and nobody may
-- remember why they are there. Whoever can present one of them could read the
-- passwords MegaRepo sends to its upstreams. An administrator confirms them one by
-- one, see docs/upgrade-guide.md.
ALTER TABLE ssl_certificates ADD COLUMN trusted BOOLEAN NOT NULL DEFAULT TRUE;
UPDATE ssl_certificates SET trusted = FALSE;

-- ---------------------------------------------------------------------------
-- 2. Network settings
-- ---------------------------------------------------------------------------
--
-- All lists are comma separated.
--
-- allowed_private_networks  private networks MegaRepo may fetch from
-- approved_http_proxies     host:port of forward proxies of single repositories that may
--                           be anywhere, also on this machine
-- trusted_proxies           reverse proxies whose X-Forwarded-* headers count
-- upstreams_to_check        hosts of the upstreams from before the upgrade
-- take_upstreams_until      until when their private networks are added to the first list
-- take_proxies_until        until when reverse proxies in private networks are added to the
--                           third list when they are seen for the first time
CREATE TABLE network_settings (
    id                       INTEGER     PRIMARY KEY DEFAULT 1 CHECK (id = 1),
    allowed_private_networks TEXT        NOT NULL DEFAULT '',
    approved_http_proxies    TEXT        NOT NULL DEFAULT '',
    trusted_proxies          TEXT        NOT NULL DEFAULT '',
    upstreams_to_check       TEXT        NOT NULL DEFAULT '',
    take_upstreams_until     TIMESTAMPTZ,
    take_proxies_until       TIMESTAMPTZ
);
INSERT INTO network_settings (id) VALUES (1);

-- Until now the address of an upstream was only checked when a repository was saved, and
-- repositories imported from Nexus were not checked at all. So there can be upstreams in
-- private networks that work, and they have to go on working. Which ones those are only
-- shows when their names are looked up, which SQL cannot do: NetworkSettingsService does.
-- The same goes for reverse proxies. A new installation has neither.
UPDATE network_settings
SET take_upstreams_until = NOW() + INTERVAL '14 days',
    take_proxies_until = NOW() + INTERVAL '14 days',
    upstreams_to_check = COALESCE((
        SELECT string_agg(DISTINCT host, ',')
        FROM (SELECT lower(substring(attributes -> 'proxy' ->> 'remoteUrl'
                         FROM '^\s*[A-Za-z][A-Za-z0-9+.-]*://(?:[^/?#@]*@)?(\[[^]]*\]|[^:/?#]+)')) AS host
              FROM repositories
              WHERE upper(type) = 'PROXY') AS upstreams
        WHERE host IS NOT NULL), ''),
    approved_http_proxies = COALESCE((
        SELECT string_agg(DISTINCT lower(trim(attributes -> 'proxy' -> 'httpProxy' ->> 'host'))
                              || ':' || (attributes -> 'proxy' -> 'httpProxy' ->> 'port'), ',')
        FROM repositories
        WHERE upper(type) = 'PROXY'
          AND trim(attributes -> 'proxy' -> 'httpProxy' ->> 'host') <> ''
          AND attributes -> 'proxy' -> 'httpProxy' ->> 'port' ~ '^\d+$'), '')
WHERE EXISTS (SELECT 1 FROM repositories);

-- ---------------------------------------------------------------------------
-- 3. S3 blob stores
-- ---------------------------------------------------------------------------
--
-- S3 did not use the outbound proxy (System -> HTTP). New blob stores do. An existing one
-- works the way it is, and its server may be one the proxy does not reach.
UPDATE blob_stores
SET config = config || '{"useOutboundProxy": false}'::jsonb
WHERE upper(type) = 'S3';

-- ---------------------------------------------------------------------------
-- 4. Known logins
-- ---------------------------------------------------------------------------
--
-- From where an account has logged in. Wrong passwords sent by somebody else must not
-- keep it from logging in from there. Entries that are not used for 90 days are deleted.
CREATE TABLE known_logins (
    user_id    VARCHAR(200) NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    address    VARCHAR(64)  NOT NULL,
    last_login TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    PRIMARY KEY (user_id, address)
);
CREATE INDEX idx_known_logins_account ON known_logins (lower(user_id), address);
CREATE INDEX idx_known_logins_last_login ON known_logins (last_login);

-- ---------------------------------------------------------------------------
-- 5. Routing rules
-- ---------------------------------------------------------------------------
--
-- They could be stored, and nothing asked them. From this version on a rule applies to the
-- proxy repositories that name it in attributes.proxy.routingRule. No version has offered that
-- setting before; should somebody have sent it nevertheless, it had no effect, and must not get
-- one by an update. The rules themselves stay, for an administrator to assign.
UPDATE repositories
SET attributes = attributes #- '{proxy,routingRule}'
WHERE attributes #> '{proxy,routingRule}' IS NOT NULL;

-- ---------------------------------------------------------------------------
-- 6. Roles from the groups of a directory
-- ---------------------------------------------------------------------------
--
-- user_roles still has all roles of an account. This table says which of them came from its LDAP
-- groups, so that these, and only these, go when the account leaves the group.
--
-- For the roles that LDAP accounts have today, nobody has recorded where they came from. They
-- start as not confirmed: the next login of the account finds out which ones its groups give.
-- The others are kept, since an administrator may have assigned them.
CREATE TABLE directory_roles (
    user_id   VARCHAR(200) NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    role_id   VARCHAR(200) NOT NULL REFERENCES roles(id) ON DELETE CASCADE,
    confirmed BOOLEAN      NOT NULL,
    PRIMARY KEY (user_id, role_id)
);
INSERT INTO directory_roles (user_id, role_id, confirmed)
SELECT user_id, role_id, FALSE
FROM user_roles JOIN users USING (user_id)
WHERE users.source = 'ldap';
