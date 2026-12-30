# MegaRepo Load Tests

Two scripts. Both run MegaRepo, PostgreSQL and everything else they need on this machine, listen on
127.0.0.1 only, ask no public server for anything, and delete what they have created.

| Script | Question it answers |
|---|---|
| `soak.py` | Does it stay as fast and as small as at the start while a team works with it for hours, and does it go on by itself after a disturbance without losing anything? |
| `large.py` | What do the upgrade, requests and the nightly tasks cost with hundreds of thousands of artifacts, and more or less than in another version? |

They need Java 21, Python 3.9 and the programs of PostgreSQL 16 or newer (`initdb`, `pg_ctl`, `psql`)
in the `PATH`. With OpenLDAP (`slapd`) half of the developers in `soak.py` log in through a directory.

## soak.py

```bash
./gradlew -p ../../app :megarepo-app:bootJar
python3 soak.py run ../../app/megarepo-app/build/libs/megarepo.jar --minutes 130 --directory /var/tmp/soak
```

**The load** is a team at work: builds that download through groups, from hosted repositories and
from proxies, publications in all formats, people who search and browse, administrators, tokens that
run out, accounts without permission, downloads that are broken off. Images, packages and files are
small, old versions are deleted by cleanup policies, and what belongs to the night (cleanup, compact,
blob store check) happens every five minutes. So the disk does not fill up, however long it runs.

**The disturbances** (`FAULTS` in `soak.py`), spread over the run:

| | |
|---|---|
| PostgreSQL | stopped for 45 seconds; killed; connections cut in the middle of `COMMIT` |
| Upstream | answers after 20 seconds; is gone; hangs up in the middle of a file |
| Disk of the blob store | full for a minute |
| MegaRepo | `SIGTERM` and `SIGKILL`, both in the middle of uploads |
| LDAP server | gone for 75 seconds |
| Clock | two hours back; 40 days ahead for three minutes (Linux, with `--faketime`) |

**What is checked.** Every publication and deletion that was acknowledged is written down, and at the
end every file is downloaded and compared. While it runs, every answer is checked: content against its
checksum, status against what the account may do. Errors that come outside of a disturbance and the
two minutes after it are listed separately; there should be none. In the end the blob store check must
find no missing and no superfluous file.

**The report** shows, for each fifth of the run, memory after a garbage collection, threads, open
files, database connections, table sizes, and response times by kind of request.
`python3 soak.py report --directory /var/tmp/soak` prints it again.

The blobs are on a file system of 500 MB, because it is filled on purpose. On macOS the script creates
it. On Linux, give it one, or that disturbance is left out:

```bash
mount -t tmpfs -o size=500m tmpfs /mnt/soak
python3 soak.py run megarepo.jar --minutes 130 --directory /var/tmp/soak --disk /mnt/soak \
  --faketime /usr/lib/x86_64-linux-gnu/faketime/libfaketimeMT.so.1
```

`--everything-on-the-disk` puts the database and the temporary files on the same small file system,
like an installation with a single volume. `--minutes 5 --no-faults` is a quick look at the response
times. The run ends early if less than 15 GB are free on the disk (`--min-free-gb`) or if it takes
more than 3 GB itself (`--max-gb`). `SOAK_PORT` is the first of the five ports it uses, 18090 if not set.

## large.py

```bash
python3 large.py --jar megarepo.jar --compare megarepo-0.12.0.jar --directory /var/tmp/large
```

It fills the recorded installation of 0.11.0 that the upgrade tests use with 300,000 assets and 1.5 million
audit entries (`--assets`, `--audit`), and measures the upgrade, typical requests, the background tasks,
and changes that affect a lot at once. With `--compare` it does all of this with two versions in turns,
on the same data. That is the way to see what a change is worth.

Times depend on the machine and on what else it does. So the tables also have what does not:

- **statements** and **blocks**: the SQL statements of a request, and the blocks of 8 KB that PostgreSQL
  reads for them. If these grow with the number of artifacts, the request will be slow one day.
- **MB**: the memory that MegaRepo allocates for it.

`<directory>.plans.log` has the plans of all statements that took longer than 200 ms, with the
blocks of every step, and `<directory>.json` the figures.

It takes twice the size of the database while it runs, 2.5 GB with the default numbers. The invented
artifacts have no content, so downloads are not measured here.

The figures of the current version are in [docs/admin-guide.md](../../docs/admin-guide.md#sizing).
