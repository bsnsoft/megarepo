# Upgrade Tests

An upgrade must not lose anything or lock anybody out. Two tests check that, with the
same data (`seed.py`): artifacts in all formats, a changed admin password, more users and
a role, a blob store, a proxy with a login, a group, a firewall policy that is in force,
and changed settings.

| | Runs | Checks |
|---|---|---|
| `UpgradeFromReleaseTest` in `app/megarepo-app` | in CI with every build | **The code.** Starts the application on a recorded installation of a released version |
| `test-upgrade.sh OLD_IMAGE NEW_IMAGE` | by hand before and after a release, needs Docker | **The images.** Replaces the container of one published version by another, with the volume and the database that stay |

## Recording a New Release

The installations for the CI test are in
`app/megarepo-app/src/test/resources/upgrade/<version>/`. After each release add one:

```bash
# The JAR as it was published
docker create --name megarepo-release bsnsoft/megarepo:X.Y.Z
docker cp megarepo-release:/opt/megarepo/app.jar /tmp/megarepo-X.Y.Z.jar
docker rm megarepo-release

# Any PostgreSQL on which the user may create databases; pg_dump and psql on the PATH
PGHOST=localhost PGUSER=megarepo PGPASSWORD=megarepo \
  ./create-snapshot.sh /tmp/megarepo-X.Y.Z.jar

cd ../../app && ./gradlew :megarepo-app:test --tests '*UpgradeFromReleaseTest*'
```

Commit the new directory (about 200 KB). The test runs with every directory it finds, so
delete the ones from which nobody upgrades any more.

**Never edit the recorded files.** They are what is installed out there. If the test fails
because something was changed on purpose, users will notice the same: describe it in
`docs/upgrade-guide.md` and list it under `INTENDED` in the test.

If MegaRepo has learned something that an upgrade could lose, add it to `seed.py` first.
Accounts, passwords and names in it are made up. The script refuses to write a recording
that contains the home directory or the name of the machine.
