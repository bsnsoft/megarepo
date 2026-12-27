-- Secrets an installation generates for itself instead of shipping a default.
--
-- First user: the JWT signing key. It used to fall back to a value printed in
-- the public source, which let anyone who had read it sign an administrator
-- token. It lives here rather than in the data directory because the database is
-- the one thing every instance of an installation shares: the data directory is
-- per container unless somebody mounts it, and two instances with two keys would
-- reject each other's sessions.
--
-- The value column follows the project's existing secret convention (plaintext
-- column, never returned by the API), the same as ldap_servers.auth_password and
-- outbound_proxy_settings.password.
--
-- Deliberately empty here: a value written by a migration would be one more
-- published default. The application fills it on startup.
CREATE TABLE instance_secrets (
    name        VARCHAR(100) PRIMARY KEY,
    value       TEXT         NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);
