-- Permissions per repository, and tokens that end with the account.

-- ---------------------------------------------------------------------------
-- 1. The switch
-- ---------------------------------------------------------------------------
--
-- Roles and privileges could always be managed, but nothing checked them: every
-- account could read, publish and delete in every repository. From this version on
-- they can be enforced.
--
-- NOTHING CHANGES ON AN EXISTING INSTALLATION: the switch is off there, because its
-- roles were never tried out, and enforcing them unannounced would stop builds. An
-- administrator turns it on, after a look at who would lose what.
--
-- A new installation starts with it on. It is recognised by what V21 left in the
-- admin account; the application replaces that on the first start that succeeds. The
-- second condition is for a database somebody has filled by hand before that start.
CREATE TABLE repository_permission_settings (
    id         INTEGER      PRIMARY KEY DEFAULT 1 CHECK (id = 1),
    enforced   BOOLEAN      NOT NULL,
    updated_at TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_by VARCHAR(200)
);

INSERT INTO repository_permission_settings (id, enforced)
SELECT 1,
       EXISTS (SELECT 1 FROM users
               WHERE user_id = 'admin' AND password_hash = '!initial-password-pending')
           AND NOT EXISTS (SELECT 1 FROM repositories);

-- ---------------------------------------------------------------------------
-- 2. Roles for the usual cases
-- ---------------------------------------------------------------------------
--
-- For reading there are nx-anonymous (V2) and nx-viewer (V7) already. Existing
-- installations get the new roles as well, to have something to assign before they
-- turn the switch on. A role of the same name that is there already is left alone.
--
-- Their privileges need no rows in "privileges": the application understands the
-- names nx-repository-view-<format>-<repository>-<action> and nx-repository-admin-...
-- by themselves, as Nexus writes them.
WITH added AS (
    INSERT INTO roles (id, name, description, source, read_only)
    VALUES ('nx-publisher', 'nx-publisher',
            'Read, publish and replace artifacts in all repositories, for example for CI', 'default', true),
           ('nx-repository-manager', 'nx-repository-manager',
            'Create, change and delete repositories, and read them', 'default', true)
    ON CONFLICT (id) DO NOTHING
    RETURNING id
)
INSERT INTO role_privileges (role_id, privilege_name)
SELECT added.id, granted.privilege_name
FROM added
JOIN (VALUES ('nx-publisher', 'nx-repository-view-*-*-browse'),
             ('nx-publisher', 'nx-repository-view-*-*-read'),
             ('nx-publisher', 'nx-repository-view-*-*-add'),
             ('nx-publisher', 'nx-repository-view-*-*-edit'),
             ('nx-repository-manager', 'nx-repository-admin-*-*-*'),
             ('nx-repository-manager', 'nx-repository-view-*-*-browse'),
             ('nx-repository-manager', 'nx-repository-view-*-*-read'))
     AS granted (role_id, privilege_name) ON granted.role_id = added.id;

-- ---------------------------------------------------------------------------
-- 3. Tokens end with the account
-- ---------------------------------------------------------------------------
--
-- A token carries the stamp its account had when it was issued. Locking the account
-- or changing its password gives it a new stamp, which ends the tokens that are out
-- there. Accounts that exist now have none, and neither have their tokens: whoever
-- is logged in during the upgrade stays logged in.
ALTER TABLE users ADD COLUMN token_stamp VARCHAR(36);
