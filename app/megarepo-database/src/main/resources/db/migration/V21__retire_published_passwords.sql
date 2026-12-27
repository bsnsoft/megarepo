-- Retires the password hashes V2 and V3 ship.
--
-- Both accounts were seeded with a hash printed in the public source: V3's is the
-- hash of a password that is in the README, V2's was meant to be. V2 and V3 cannot
-- be edited any more (Flyway checksums), so what they leave behind is corrected
-- here.
--
-- The replacement values start with "!", as in /etc/shadow: they are not BCrypt
-- hashes, so no password matches them.

-- 1. anonymous
--
-- Anonymous access does not use a password — AnonymousAccessFilter takes the
-- account over without one — so the hash only ever served people logging in as
-- "anonymous" by name. An account whose password an administrator has set keeps it.
UPDATE users
SET password_hash = '!no-password', updated_at = NOW()
WHERE user_id = 'anonymous'
  AND password_hash IN (
      '$2a$10$kP5UMwSLkIITjQpBVfVJ4OLbszEagEoO5k1gIpmB7Ox2VmSTSEG3C',
      '$2a$10$PA.MVRspi1fFbheoNZtGOOTeOY9Q2LiaHZKbkWRORPF5wvvpKHhQS');

-- 2. admin, on a new installation only
--
-- The marker tells AdminPasswordSetup that nobody has ever had a password here, so
-- it may set one. Doing this in the migration rather than deciding "new or not" in
-- the application makes it survive a crash: if the first start dies after the
-- migrations, the next one still finds the marker instead of a published hash.
--
-- An existing installation is NOT touched, whatever its password: somebody may
-- depend on it, and AdminPasswordSetup deals with it without locking them out. It
-- is recognised by what every completed start leaves behind — FirstRunSetup creates
-- repositories and their blob stores whenever there are none — or by any sign that
-- somebody used it. When in doubt this errs towards "existing".
UPDATE users
SET password_hash = '!initial-password-pending'
WHERE user_id = 'admin'
  AND password_hash IN (
      '$2a$10$kP5UMwSLkIITjQpBVfVJ4OLbszEagEoO5k1gIpmB7Ox2VmSTSEG3C',
      '$2a$10$PA.MVRspi1fFbheoNZtGOOTeOY9Q2LiaHZKbkWRORPF5wvvpKHhQS')
  AND updated_at = created_at
  AND NOT EXISTS (SELECT 1 FROM repositories)
  AND NOT EXISTS (SELECT 1 FROM blob_stores WHERE name <> 'default')
  AND NOT EXISTS (SELECT 1 FROM users WHERE user_id NOT IN ('admin', 'anonymous'))
  AND NOT EXISTS (SELECT 1 FROM audit_log);
