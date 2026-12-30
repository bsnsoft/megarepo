# Changelog

## 0.13.0 (2026-12-31)

Every pull request now runs MegaRepo with the clients themselves: Docker with both of its image stores,
containerd, Podman, Buildah, Skopeo, crane, Helm, npm, pnpm, Yarn, Maven 3 and 4, Gradle, pip, twine, uv and
`dotnet`, see [test-projects/clients](test-projects/clients/README.md). That is how most of what follows was found.

### Security
- **The checksums of a PyPI index reach the client** — a proxy dropped them from the links. pip compares
  a file with them, and uv writes them into its lock file.
- **Helm chart: no default password for the database** — a new installation gets a random one, which upgrades keep.
  An existing installation keeps its own, also `megarepo`; the
  [upgrade guide](docs/upgrade-guide.md#helm-postgresql-is-the-official-image) says how to change it.
- **Helm chart: fewer rights** — MegaRepo and PostgreSQL run in namespaces with the pod security standard
  `restricted`: not as root, without privileges, MegaRepo with a read-only file system, and without a token
  for the API of Kubernetes.
- **No default password for the database in the Compose file for developers** — `app/docker-compose.yml`
  generates a random one for a new database and keeps it; an existing database keeps its password. The
  port of the database can only be reached from the machine itself. The examples in the documentation do
  not contain a password any more.
- **An account that is disabled or has expired in Active Directory loses its open sessions** — it could
  not log in any more, but a session that was open went on for up to 30 days as long as it was still in
  its groups. Other directories behave as before.
- **A deleted account loses its sessions also where the search starts at the root of the domain** — Active
  Directory adds references to other servers to such a search. MegaRepo took them for an error, so
  the sessions went on for 24 hours, with all roles.
- **pip does not download past MegaRepo after a failure of the database** — if the database was away while an
  index page of a PyPI proxy was being fetched, the page was cached with the links of the upstream. Until
  it expired (5 minutes by default), pip fetched packages from there directly, past the firewall, or not
  at all in a closed network. Such a page is neither cached nor served now; pip gets the expired
  one or an error, and tries again.

### Added
- **Build tools say why they are refused** — an answer 401 for a repository was a web page or had no text at
  all. It now says whether the login is missing or wrong, as a missing permission has said since 0.12.0. NuGet
  prints the reason of every refused push, such as a version that exists already; before, it was a number.
  And after a wrong password, a large file does not end with "broken pipe" any more, unless sending it takes
  longer than 30 seconds.
- **More lines to paste** — the web UI has them for Yarn 2 and later.
- **Active Directory, step by step** — the [admin guide](docs/admin-guide.md#active-directory) says how to
  set it up, a button in *Security → LDAP* fills in the settings, and *Verify* looks for users and
  groups and says what is wrong. It only tried the login so far. All of it is tested against a domain
  controller of Samba now.
- **Components without files can be deleted all at once** — versions before 0.12.0 left them in the lists and
  in the search when the last file of a component was deleted. If there are any, *System → Missing Content*
  shows them, with a button to delete them (`GET` and `DELETE /api/v1/admin/empty-components`). Nothing
  is deleted by itself.

### Changed
- **A `HEAD` request is not a download any more** in the audit log, the live view and
  `GET /api/v1/metrics/throughput`. Build tools ask that way whether a file has changed, and each time
  counted as a download of the whole file. Such requests are recorded with the action `HEAD`. The
  preview of repository permissions still includes them, because they need the permission to read, and
  they still count as use for cleanup policies. Entries from before the upgrade stay as they are.
- `GET /api/v1/metrics/throughput` has no field `cacheHitRatio` any more. It was always 0. The counters
  for Prometheus have the numbers, see [docs/monitoring.md](docs/monitoring.md).
- `docker-compose.prod.yml` and the Helm chart give MegaRepo a minute to stop, so that running uploads
  and downloads can finish. Docker's default of 10 seconds broke them off. If you have your own Compose
  file, add `stop_grace_period: 1m`.
- **The Compose file and the Helm chart give half of the memory of the container to the heap.** So far it was three
  quarters with Compose, and a quarter with Helm. In addition to the heap MegaRepo needs about 350 MB, so with the
  limit of 1 GB in the Compose file, the container was killed as soon as the heap was used up. If you set
  `JAVA_OPTS` yourself, nothing changes; [Sizing](docs/admin-guide.md#sizing) has the figures.

### Fixed
- **`docker push` works with every Docker** — it ended with "unauthorized" for Docker 28 and older and for
  a Docker 29 that was upgraded from one, because uploads were continued at an address for which Docker does
  not send its login. Docker 29 in a new installation has another image store and was not affected. If
  repositories have a host name of their own, the reverse proxy needs a line for the same reason, see
  [More Than One Docker Repository](docs/nginx-docker-proxy.md#more-than-one-docker-repository).
- **`mvn deploy` works with Maven 3.10 and 4** — deploying a new artifact failed with 404, because these
  versions took the page of a file that does not exist for a failure.
- **Docker groups work while Docker Hub is down** — Docker 29 could not pull images that MegaRepo has, neither
  hosted nor cached ones, because it also asks for their signatures. A push through a group failed after
  30 seconds if the upstream did not answer at all, and with crane also if it refused the connection.
- **PyPI proxies for other indexes than pypi.org** — pip found the versions and then got 404 for the file, for
  example from Nexus, Artifactory, devpi, pypiserver or PyTorch.
- **Files with spaces, umlauts or a plus sign in their name** — what was uploaded through the web UI or the
  REST API could not be downloaded. And a version such as `1.0+build.5` existed twice, because Gradle writes the plus
  sign differently from Maven. Files that are already stored keep their address.
- **Lines to paste that did not work** — the login for npm on Linux with a long password; `dotnet nuget push`
  while anonymous access is off, for which an API key is not enough, and passwords with characters such as `$`;
  and those for Yarn, which since version 2 has a file of its own. In the guides, NuGet and Gradle over plain http.
- **Builds that depend on a SNAPSHOT** did not find it with the `settings.xml` of the README, the web UI and the
  migration guide: Maven has to be told to look for snapshots. The lines contain that now.
- **The nginx configuration for Docker** also works on ports other than 443, and the
  [migration guide](docs/migration-from-nexus.md) no longer tells Docker to use the port without TLS.
- **The Helm chart can be installed again** — the image of PostgreSQL that it used has been withdrawn, so a new
  installation did not start, and an existing one only as long as its node still had the image. The chart uses the
  official image of PostgreSQL 17 now and takes over the data of the old one.
- **Helm chart, releases without "megarepo" in their name** looked for the database under a name that did not exist.
- **Helm chart: a database that is away for a while** made Kubernetes restart MegaRepo again and again. The pod gets
  no requests until the database is back now, and goes on by itself. The first start and a long migration have 30 minutes.
- **Helm chart: `helm uninstall` leaves the volume with the artifacts**, as it always left that of the database.
- **Helm chart: more than one replica** is refused where they could not share their volume.
- **A first start that is interrupted** after the first default repositories, by a full disk for example, left the
  others out for good. They are created together or not at all now.
- **Several instances on one database** — two that were started at the same time on an empty database could
  both create the default repositories, and one of them failed. A blob store that was created on one instance could
  not be used on the others until they were restarted.
- **The user MegaRepo runs as in the image has a fixed number**, 101. It was the next free one, and in the image
  of 0.11.0 it was another one than before, so that nothing could be uploaded after an upgrade from 0.10.0-beta. The
  log has the reason and the way out now, see the
  [upgrade guide](docs/upgrade-guide.md#files-belong-to-another-user).
- **An S3 bucket that cannot be used** was accepted for a new blob store, and the first upload failed. MegaRepo
  stores, reads and deletes a small object now before it creates the blob store, and says what is wrong.
- **An S3 server that hangs** held every request for one and a half minutes, and with that the threads
  for all other repositories. They are answered with 500 after about half a minute now.
- **Active Directory from the root of the domain** — for the same reason nobody could log in when the
  groups were searched for (*Static*), and every wrong name left a warning in the log.
- **People and groups with special characters in Active Directory** — somebody whose full name contains
  a slash, a quotation mark or a backslash could not log in, and a group with a comma in its name did not
  give its role.
- **Groups of an account with more than 1,500 of them** are read to the end; the roles used to stay as they
  were.
- **An LDAP base DN that is left empty** counts as the search base. The form said so by its examples, and
  filled in `ou=users`, with which nothing was found.
- **Roles, LDAP servers, users, cleanup policies and routing rules with a space in their name** were created
  and answered with 400.
- **A certificate of your own authority for another host name** was reported as one of an unknown authority.
- **Garage and other S3 servers** — a blob store on Garage could be created, but every upload was
  answered with 500: it refuses the signed chunks in which the client of Amazon sends content over
  `http`. For blob stores with an `endpoint`, MegaRepo sends content in one piece now, with the
  checksums in the headers, as every server that speaks S3 can read it.
- **Repository firewall, if the clocks of MegaRepo and its database differ** — what was published right after the
  firewall had been switched on, for as long as the clock of the database was behind, counted as stored before,
  and was never blocked.
- **Blocked paths of a proxy repository** — a list that was changed together with the other settings of the
  repository, or by another instance, took effect after the next restart only.
- **The license is still there after an update of the container** — it was stored beside the program, which is
  not on a volume. It is in the data directory now. One that is still in the old place counts as before.
- **More than 50 downloads at once from S3** — the next ones waited for ten seconds and were answered
  with 500.
- **Deleted versions are no longer offered to Maven** — `maven-metadata.xml` went on listing them,
  whether they were deleted by a cleanup policy, in the web UI or through the API. A build with a
  version range or `LATEST` chose such a version and failed. This also applies to versions that were
  deleted before the upgrade.
- **Cleanup policies keep `maven-metadata.xml`** as long as there is a version of the artifact. A policy
  with `lastDownloaded` deleted it, because builds with fixed versions never ask for it, and the next
  `mvn deploy` began a new list with only its own version.
- **Temporary files of a killed process are deleted** — an upload that was running when MegaRepo was
  killed left its file in the directory for temporary files, with S3 as well as with `docker push` and
  uploads by form (web UI, twine, NuGet). Nobody deleted it. Now the next start does, and the task
  **Check blob stores**. Files of a process that is still running are not touched, and those that
  earlier versions have left behind go when they are 24 hours old.
- **Deletions in the web UI and through the management API are in the audit log** — only those by a client
  of the repository, such as `npm unpublish`, were. This also goes into the preview of repository permissions.
- A client that hangs up in the middle of a transfer, such as a cancelled build, no longer leaves an `ERROR`
  with a stack trace in the log.
- A clock that was ahead for a while no longer leaves traces when it is right again. Tasks that ran in
  the meantime had their next run on a date in the future and did not run until then, cached index
  pages of an upstream were not refreshed, and "not found" answers stayed. All of these are now
  recognised and corrected within a minute, or with the next request.
- `GET /api/v1/activity/stream`: a client that no longer reads its stream does not hold up downloads
  and uploads any more, and open streams do not delay a shutdown by 30 seconds, which is longer than
  Docker waits by default.
- Maven groups: the prefixes of plugins reach the client. With a group as the only repository,
  `mvn versions:display-dependency-updates` and the like failed with "No plugin found for prefix".
- Maven groups: if two members have the same snapshot, its newest files are named. So far the answer
  named none, and Maven asked for files that do not exist.
- Maven groups: versions are in the order of Maven, so a release candidate no longer counts as newer
  than its release, and `RELEASE` and `LATEST` are right.
- Snapshots uploaded in the web UI work with Gradle. Their `maven-metadata.xml` named files that do
  not exist, also for a snapshot deployed by `mvn deploy` before. Upload such a snapshot once more to
  correct it.
- Large repositories no longer fill the memory. For the index and every project page of a hosted PyPI repository,
  for the NuGet search, for cleanup policies that keep a number of versions, and for deleting cached files
  by a pattern, MegaRepo loaded all entries of the repository at once.
- NuGet search: a term that only matches a version, such as `2.0`, returns the package with all of its
  versions and the right latest one, not only with those that match.
- With many artifacts, the pages of the web UI and `/actuator/prometheus` answer sooner. The numbers and
  sizes of the repositories are counted with one query instead of three for each of them. If that takes
  long, the figures are used again for up to a minute, so they can be that old. The list of names for
  the repository firewall, which is built at every start and every half hour, is read in one pass; the time
  for it grew with the square of the number of components.
- If the memory runs out for a moment, the audit log and running background tasks go on. The thread that
  writes the audit log ended, and up to 10,000 entries were never written.
- **The database machine may disappear without a word** — if it loses its power or the network, or fails over to
  another one, MegaRepo notices within a minute. Whoever was waiting for an answer at that moment waited for
  ever: requests kept their connections until the pool was used up, and if it hit the threads in the
  background, no nightly task ran any more until the next restart. If you set `socketFactory` or
  `tcpKeepAlive` in your JDBC URL, your values apply.
- A client whose upload is refused by the write policy or the firewall keeps its connection for 30 seconds at most
  if it goes on sending.
- **An upload to the wrong place says what is wrong** — into a proxy, a group without a hosted member, an offline
  repository or one that does not exist, at a path that Maven does not have, or without a package in it. There
  was only the status, or a broken pipe.

## 0.12.0 (2026-12-27)

Before upgrading, read [Breaking Changes](docs/upgrade-guide.md#breaking-changes) in the upgrade guide.
Installations that use a repository firewall or LDAP should upgrade soon, see *Security*.

### Added
- **Permissions per repository** — roles decide who may read, publish, replace and delete
  what in which repository, with the privileges of Nexus
  (`nx-repository-view-<format>-<repository>-<action>`, `nx-repository-admin-…`, wildcards,
  nested roles). They could be managed before, but were never checked. They cover all
  formats, `/v2`, the upload form, the management API and anonymous access; lists, search
  and dashboard leave out what an account may not see. A refusal names the missing
  permission, and Maven, npm, Docker and Helm print it. New roles: `nx-publisher` for CI
  and `nx-repository-manager`. The role editor has a table to tick instead of text fields.
  **Existing installations do not change** until an administrator turns this on under
  *Security → Repository Permissions*, which shows who would lose access first. New
  installations start with it.
- **Certificates of your own authority** — certificates added under *Security → SSL
  Certificates* were stored and never used. They count now for upstreams of all formats,
  Docker, LDAP over TLS, S3 and the vulnerability feeds, at once and on top of the public
  authorities. The page, which showed nothing, can add, confirm and delete them. **Those
  you have already must be confirmed first**, see the
  [upgrade guide](docs/upgrade-guide.md#certificates-added-in-the-ui-have-to-be-confirmed).
- **Everything goes through the outbound proxy** — with its login and exceptions, also the
  NVD feed, the import from Nexus, certificate lookups and new S3 blob stores.
- **Upstreams in private networks** — could not be added at all. They can, once an
  administrator has allowed the network under *System → HTTP*.
- **Docker groups are complete** — lists of tags and images cover all members, a push
  through a group continues at the group, brings along layers another member has, and errors
  come in the format of the protocol. With `megarepo.docker.default-repository` set to a
  group, one address serves for pushing and pulling, see the
  [admin guide](docs/admin-guide.md#one-address-for-all-images).
- **Routing rules work** — they could be stored but were never applied. A rule now decides
  which paths a proxy may ask its upstream for, before the request goes out and also through
  groups, where the next member is asked instead. **Existing rules do not change anything until
  they are assigned** to a proxy repository, see the
  [upgrade guide](docs/upgrade-guide.md#routing-rules-take-effect-where-they-are-assigned).
- **A dashboard that says what to do** — administrators see upstreams that do not answer, full
  disks, failed tasks with their reason, files that are missing in the storage, what the
  firewall is holding, and administrators with their initial password, each with the way there.
- **Lines to paste** — repositories and components show how to use them with Maven, Gradle,
  npm, pip, NuGet, Docker and curl, with the address and the login that work here.
- **Cleanup policies can be applied** — a policy had no way of being given a repository, so
  none ever deleted anything. Choose the repositories in the policy, and see before saving how
  much it would delete. **Existing policies still delete nothing** until somebody does that,
  see the [admin guide](docs/admin-guide.md#cleanup).
- **State of the upstreams** — *System → Status* lists whether each upstream works, including
  refused logins and exhausted limits, and checks one on request
  (`GET /api/v1/admin/upstreams`, `POST /api/v1/admin/upstreams/{repository}/check`).
- **Tasks can be edited** — name, schedule and whether they run. A schedule that cannot be
  read is refused; it used to be stored, and the task never ran.
- **Missing content in the UI** — *System → Missing Content* lists files whose content is gone.
- **Builds with a password are as fast as with a token** — build tools such as Maven and pip send it
  with every request, and every time it was checked anew, which is slow on purpose. It is now
  remembered for a short time, in a form that is of no use to anybody. A new password, a locked
  account or a lost role counts as quickly as before. An LDAP directory is asked once a minute
  instead of for every file, see `megarepo.security.ldap.password-check-interval` in the
  [admin guide](docs/admin-guide.md#passwords-of-build-tools).
- **Replaced and deleted artifacts give their disk space back** — the file of an artifact that
  was replaced stayed on the disk for ever, and so did all files of a deleted repository. They
  are deleted now by the task **Compact blob store**, which ran every night and did nothing. It
  waits for `megarepo.storage.deletion-grace-period` (24 hours) first, so that a download that
  is running can finish and a restored database still finds its files.
- **A check for files without an artifact, and artifacts without a file** — the task **Check
  blob stores** counts what earlier versions have left behind, once an hour after the upgrade
  and then every Sunday. The numbers are in the log and at
  `GET /api/v1/admin/blob-store-checks`. It deletes nothing unless you set
  `megarepo.storage.remove-orphaned-files`, and never touches a file that is not from MegaRepo.
  See [Disk Space and Orphaned Files](docs/admin-guide.md#disk-space-and-orphaned-files).

### Changed
- **The web UI is reworked** for daily use: it works with the keyboard and on small screens,
  lists can be searched and sorted, forms name errors at the field and lose nothing, and a
  list that could not be loaded no longer looks like an empty one. It loads half as much, and
  nothing from Google: the font comes with MegaRepo.
- **The search finds everything** — it only looked at the first 50 components of each
  repository. It also understands several words, groups and versions as well as pasted
  coordinates (`com.example:library:1.0`), and has pages (`total`, `continuationToken`).
- **The component list shows what is there** — deleting a Docker image in the list left its tag,
  which could still be pulled. It goes with it now. And a component goes with its last file, or
  its tag: until now it stayed in the list and in the search, and nobody could download it.
- A blob store that a repository uses can no longer be deleted (409).
- Blob stores no longer keep counters in `metadata.properties`, and a start no longer counts all
  files. The numbers per blob store on the dashboard are those of the database, as they are in
  the list of blob stores already.

### Security
- **Tokens end with their account** — a token stayed valid after its account had been
  locked, deleted or stripped of a role, and could be renewed for ever. Roles are now read
  from the account, a new password ends all tokens, and renewing ends 30 days after the
  login (`megarepo.security.jwt.max-session`). See
  [docs/upgrade-guide.md](docs/upgrade-guide.md#tokens-end-with-their-account).
- **A disabled LDAP account stays disabled** — its next login made it active again.
- **A locked LDAP account cannot be used under another spelling of its name** — a directory finds
  `jdoe` also as `JDoe` or with a space behind it, and each spelling became a new account with the roles
  of the LDAP groups. All versions with LDAP are affected. The name now comes from the directory. If
  somebody already has several accounts and one is locked, none can be used; the log names them at
  the start. See the [upgrade guide](docs/upgrade-guide.md#ldap-accounts-have-one-name).
- **Another spelling of a name is not good for more guesses** — the limit for wrong passwords counted
  names with spaces or accents separately, so it could be avoided for LDAP accounts. And an address where
  the LDAP account `Admin` had logged in was not limited for the local account `admin` either.
- **Upstreams cannot lead MegaRepo to internal services** — the address of an upstream was
  checked when its repository was saved. A redirect, or another DNS answer later on, could
  reach services on the same machine and the metadata service of the cloud. Every connection
  is checked now. Upstreams in private networks keep working, **those on the same machine do
  not**, see the [upgrade guide](docs/upgrade-guide.md#connections-to-other-servers).
- **Forged addresses** — anybody could set `X-Forwarded-*` headers, and with them the address in
  the audit log and the links in npm and NuGet documents; a NuGet proxy even cached such
  links for everybody. They count from trusted reverse proxies only. Those of the documented
  setups are, others are taken over by the upgrade, see the
  [upgrade guide](docs/upgrade-guide.md#reverse-proxies-have-to-be-trusted).
- **Guessing passwords is limited everywhere** — the limit covered the login page only, and a
  header was enough to avoid it. It now includes Basic authentication and `docker login`,
  per account and address, and cannot be used to lock somebody out. Parallel builds with the
  right password are never refused; before, more than ten logins at once were.
- **Leaving an LDAP group takes its role away** — an account that had left all mapped groups
  kept its old roles, `nx-admin` included. Roles assigned by hand are now told apart and
  stay; a login used to delete them. Roles from before the upgrade are kept if in doubt,
  and the log names them, see the
  [upgrade guide](docs/upgrade-guide.md#ldap-groups-also-take-roles-away). The directory is also
  asked before a session is renewed, so an open one does not keep a role for up to 30 days. A
  directory that does not show its groups takes no roles away.
- **Messages do not name members of a group** to somebody who may use the group but has no
  permission for the member: error texts, `X-MegaRepo-Incomplete` and the page of a download that
  the firewall has refused.
- **A blocked package cannot be had by writing its address differently** — both firewalls and the
  blacklist took it for another one and let it through. A capital letter was enough for NuGet, a
  percent sign for proxies of all formats but Docker: they answered `com/ac%6de/lib` with the package
  `com/acme/lib`. What a proxy has stored under such an address before keeps the wrong name until it
  is fetched again or deleted.
- **The NVD API key is no longer readable** — the API returned it to administrators.
- **The CSV export of the audit log contains no formulas** — paths, accounts and addresses come from
  clients, and a spreadsheet calculates values that begin with `=`, `+`, `-`, `@`, a tab or a carriage
  return. They get a single quote in front. The JSON export is literal.
- **Details of the health check are for administrators** — with any login, `/actuator/health` named
  the directories of the blob stores on the server. The status itself stays public, for probes and
  load balancers.

### Fixed
- **The components of a group are complete** — the list left out what comes from a group
  inside the group, and showed components of members that are offline, which the group does
  not deliver. It now consists of the same repositories as the downloads.
- **Pushing to a group of Docker repositories** no longer fails with 502 while a proxy in it cannot
  reach its upstream. Tested with Helm.
- **Proxy repositories behind a company proxy** — could not be saved if the server itself does
  not know the names of the internet.
- **LDAP groups without a role no longer prevent the login** — if one group of an account
  had no role of the same name in MegaRepo, its login was answered with an error.
- An upload beyond the size limit is answered with 413 instead of 500.
- Saving the members of a group no longer drops the member that takes its uploads, and a cache
  time of 0 minutes is no longer turned into the default.
- The filters of the audit log apply together. Only one of them did, and an open period none.
- Requests that lack a required field are answered with 400 instead of 500.
- **An artifact can no longer be listed without its content** — deleting from a raw, Maven, PyPI
  or NuGet repository removed the file first and the database entry afterwards. If MegaRepo was
  killed or lost the database in between, the artifact stayed in the list and answered 404.
- **A version is published once, also if several clients try at the same time** — with the write
  policy `ALLOW_ONCE`, simultaneous `npm publish` or `dotnet nuget push` of one version, or
  `docker push` of one tag, could all be accepted, each replacing the one before.
- **npm packages over about 15 MB can be published** — they were answered with 400.
- **Large packages no longer need memory** — `npm publish`, `dotnet nuget push` and the upload of
  npm and NuGet packages through the web UI or the REST API held the whole package in memory. A
  package of 1 GB ended the request with an `OutOfMemoryError` on a small heap. All of them are
  streamed now; 1 GB in every format takes 256 MB of heap.
- **A file is complete or not there** — artifacts are written under a temporary name, synced to
  the disk and renamed. After a power failure a file could be there with only part of its content.
- **An upload of several files is stored as a whole or not at all** — this applies to the web UI
  and the REST API, and to `npm publish` with several versions.
- **An index page of PyPI cannot interfere with a download** — refreshing it while one of its
  files was being fetched could take the content away from that file.
- **A NuGet version is the same one, whatever its spelling** — `1.0.0-Beta` could not be deleted
  with `dotnet nuget delete`, and `1.0` or `1.0.0+build.7` found nothing where `1.0.0` was
  stored. Ids and versions are compared the way NuGet does it now: case does not count, `1.0`
  is `1.0.0`, and neither does anything after a `+`. This applies to publishing, downloading,
  deleting and the metadata, to hosted, proxy and group repositories, to routing rules and to both
  firewalls.
- **Artifacts of more than 5 GB can be stored on S3** — they were answered with 500, because S3
  takes no more in one request. Objects of more than 100 MB are uploaded in parts now. The parts
  of an upload that failed are removed; for this, the account needs
  [three more permissions](docs/admin-guide.md#large-objects-on-s3).
- **A full disk is not the client's fault** — `npm publish` answered every storage failure with
  400 "Invalid publish payload". It is 500 now, as in the other formats.

## 0.11.0 (2026-12-27)

Before upgrading, read [Breaking Changes](docs/upgrade-guide.md#breaking-changes) in the upgrade guide.

### Security
- **Upstream passwords stay with the upstream** — when the PyPI or NuGet metadata of an
  upstream linked to another server, that server received the login of the proxy repository.
  It is now sent only to the server in the remote URL, also when the upstream redirects,
  whatever Java version MegaRepo runs on. See the
  [upgrade guide](docs/upgrade-guide.md#upstream-logins-stay-with-the-upstream) if your
  upstream uses more than one address.
- **New installations ask hosted repositories before proxies** — in the default groups the
  proxy came first, so a package published to a public registry under the name of an
  internal one was delivered instead of it (dependency confusion). The groups of a new
  installation and the presets have the hosted repositories first now. **Existing groups
  are not changed**: every start logs a warning for each group with a proxy before a hosted
  repository, the web UI points it out while you edit the members and can reorder them, and
  the [upgrade guide](docs/upgrade-guide.md#hosted-repositories-first-in-groups) explains
  how to switch and what changes for packages that exist on both sides.
- **An uploaded page cannot take over a session** — artifacts are served from the same
  origin as the web UI. A script in an uploaded HTML file could therefore read the
  session token of whoever opened the file, including an administrator. Everything
  under `/repository/` and `/v2/` is now sandboxed in the browser. Hosted HTML
  documentation still works, scripts included, but no longer shares cookies or storage
  with the web UI.
- **No more default credentials** — new installations no longer start with
  `admin` / `admin123`. `admin` gets the password from
  `megarepo.security.default-admin-password` (`MEGAREPO_ADMIN_PASSWORD` in
  `docker-compose.prod.yml`), which earlier versions accepted and ignored, or a
  random one in `<data-directory>/admin.password`. The JWT signing secret no longer
  falls back to a value printed in the source, with which anyone could sign an
  administrator token; without a setting, or with one of the documented placeholders,
  a random secret is generated and kept in the database. The account `anonymous`,
  which had the same password, can no longer log in. **Upgrading locks nobody out:**
  a password you have chosen is never touched, and `admin123` keeps working where it
  is still in use, with a warning on every start and a web UI that insists on a new
  one. Installations without a JWT secret of their own have to log in again once. See
  [docs/upgrade-guide.md](docs/upgrade-guide.md#default-credentials-removed).
- **Changing a password means changing it** — an account with the status
  `CHANGE_PASSWORD` cannot use the web UI before it has a new password; until now the
  status was only displayed. The API and Basic Auth stay open for it. The server
  refuses the current password and `admin123` as a new password.
- **Upstream passwords are no longer readable** — `GET /api/v1/repositories` returned
  the passwords of proxy upstreams and per-repository HTTP proxies in plain text to
  every signed-in account. They are write-only now, like the password of the outbound
  proxy: responses contain `passwordSet: true` instead. On update, a missing or empty
  `password` keeps the stored one and an empty `username` removes the credentials (see
  *Upstream credentials* in the admin guide). The edit page of the web UI works the
  same way. **If other people have accounts on your instance, change the upstream
  passwords after the update**, they may have been read.
- **A stored upstream password stays with its server** — every signed-in account can
  update a repository, and could have pointed it at a server of its own to receive the
  password. If the scheme, host or port of the upstream URL changes, or another HTTP
  proxy is set, the password has to be entered again; otherwise the update is answered
  with 400. The password of a per-repository HTTP proxy is now sent to that proxy only,
  no longer to an upstream that asks for a login.
- **Credentials kept out of other places** — `GET /api/v1/blobstores` no longer returns
  the S3 `secretAccessKey`; credentials written into an upstream URL are left out of
  responses, the YAML export, audit entries and logs; and a rejected request no longer
  writes the rejected value, which could be a password, to the log. The YAML export never
  contained the credential fields; it now names the repositories that need them again
  after an import.
- **LDAP: an empty password is never accepted** — a login with an empty password
  (possible over HTTP Basic and the Docker token endpoint) was passed on to the
  directory as a bind. Directories such as Active Directory answer a bind with a DN
  and no password with success, so every LDAP user could be impersonated. MegaRepo
  now rejects an empty password before it contacts a server.
- **LDAP: a directory entry can no longer take over a local account** — when the
  local password did not match, MegaRepo asked the directory as well. An LDAP entry
  named `admin` could sign in as the local administrator, keep its roles and turn
  the account into an LDAP account, which also locked the local password out. Local
  accounts are now checked against their local password only; LDAP is used for
  accounts that came from LDAP and for names MegaRepo does not know yet. Existing
  LDAP accounts keep working. If you created a local account for someone who was
  meant to sign in through LDAP, delete it; the next LDAP login creates it again.
  Check **Security → Users** for accounts with source `ldap` that should be local:
  they were converted by the old behaviour, and the update does not change them
  back.
- **Anonymous access only reads** — while it was on, which is the default, requests
  without credentials could also upload, overwrite and delete artifacts in every
  format, Docker included; while it was off, `/repository/**` still served downloads.
  Uploading and deleting now always need an account, and downloads do when anonymous
  access is off. The same goes for the ways around it: tokens issued to a guest by
  `/v2/token` are good for pulling only and end when anonymous access is switched off,
  the account `anonymous` cannot log in, and `POST /api/v1/security/auth/regenerate-token`
  no longer hands a valid token to callers without credentials. Accounts are not
  affected. Builds that publish without credentials need an account now, and it is worth
  checking the audit log for earlier changes by `anonymous`:
  [upgrade guide](docs/upgrade-guide.md#anonymous-access-only-reads).
- **Docker clients log in with anonymous access on** — `/v2/` answered 200 to a client
  without credentials, so `docker login` accepted any password and `docker push` never
  sent one. It now answers 401 with the token endpoint. Pulling without `docker login`
  still works.
- **Fix for CVE-2026-114938 ("Java2Shell")** — the Docker image runs on Temurin
  21.0.13.1, which fixes the flaw together with the other CVEs of the OpenJDK
  advisory of 2026-11-17 (CVE-2026-114939 to CVE-2026-114947). The flaw is a heap
  overflow in the JIT-compiled `java.util.Base64` decoder on x86-64 CPUs with
  AVX-512 VBMI (Intel Ice Lake and newer, AMD Zen 4 and newer); MegaRepo decodes
  untrusted Base64 before authentication (HTTP Basic). ARM64 hosts are not
  affected. The interim image from 2026-11-18 started the JVM with
  `-XX:-UseBASE64Intrinsics` instead; that flag is gone again. If you run the jar
  outside the image on an older JDK, add the flag until your JDK has the fix
  (OpenJDK 21.0.13.1 / 17.0.21.1 / 25.0.5.1 or newer).
- **Dependency update (December 2026)** — pgjdbc 42.7.15 (security release,
  CVE-2026-134841 to CVE-2026-134848, among them SQL injection through JDBC
  escapes), Spring Boot 4.2.0 (Spring Framework 7.1.0, Spring Security 7.2.0,
  Hibernate 7.4.15, Jackson 2.21.8, Logback 1.6.6), Flyway 12.11.0, springdoc
  3.2.1, AWS SDK 2.59.9, Gradle 9.9.2. Web UI: react-router 7.18.7, Vitest 5.1.2.
  The rebuilt image also carries current Alpine packages (OpenSSL, BusyBox,
  GnuTLS, expat). The sample projects under `test-projects/` use current
  versions of their dependencies (Guava, commons-lang3, requests, Flask).
- **Dependency and platform update for open advisories (November 2026)** —
  Spring Boot 3.5.16 → 4.1.2 (Spring Framework 7.0.10, Spring Security 7.1.2,
  Tomcat 11.0.27, Hibernate 7.4, Flyway 12.4, Testcontainers 2.0.5, springdoc 3.2.0),
  which closes the critical Spring MVC advisories CVE-2026-47884 and CVE-2026-47890
  that have no fix on the 6.2 line. Jackson 2.21.7, Netty 4.2.19, HttpClient 5.6.5 /
  HttpCore 5.4.4, Log4j API 2.25.5, Guava 33.8.0 and pgjdbc 42.7.14 come with it.
  The Web UI moves to React 19, react-router 7.18, Vite 8, Vitest 5 and
  TypeScript 7, clearing the open react-router, Vite, Vitest/tinypool, undici,
  postcss, nanoid and browserslist advisories. Gradle 9.9.1. JSON on the REST API
  is still written by Jackson 2 with the same settings as before
  (`spring.http.converters.preferred-json-mapper: jackson2`); moving to Jackson 3
  is a separate step.
Three authorization gaps of the same class, all present since the first public
release (the NVD firewall API since 0.10.0-beta). They share one cause: MegaRepo
expresses authorization only as filter-chain matchers, and the chain ends with
`/api/v1/**` merely `authenticated()` — so a controller without its own matcher
was silently open to **every** signed-in account, including the read-only
`nx-viewer` role that is also the LDAP default when no group mapping applies.
Operators who ran an affected version should assume any account could reach these
endpoints and rotate accordingly.

- **Privilege escalation through user administration** — `POST` and
  `PUT /api/v1/security/users` accepted a free-form `roles` list from any
  signed-in account, so a read-only user could grant themselves `nx-admin` and
  defeat every other role check in the product. Role administration, anonymous
  access, LDAP, SSL and system settings were writable the same way, and
  `PUT /api/v1/security/users/{id}/change-password` was open to every account.
  User, role and system administration now require `nx-admin`, and `UserService`
  refuses a role change from a non-administrator as a second line of defence.
  (osTicket #155155)
- **NVD firewall administration was open to every signed-in account** —
  `/api/v1/security/nvd-firewall` returned the configured NVD API key in
  cleartext, let the firewall be switched off with a `PUT`, and let the whitelist
  be written. Now `nx-admin`. Rotate the API key if an affected version was
  reachable by non-administrators. (osTicket #155155)
- **The build now refuses an endpoint nobody decided about** — every HTTP
  endpoint is enumerated out of Spring's handler mapping and checked against an
  inventory that records, per endpoint, who may call it and why. An endpoint that
  is merely swept up by the blanket `/api/v1/**` rule counts as undecided and has
  to say so in as many words. A new controller therefore costs one deliberate
  line — or the build fails, naming the class. This is what closes the class of
  bug the three findings above belong to. (osTicket #155155)
- **Operational administration and artifact deletion required no privilege** —
  running a scheduled task (which includes cleanup, and therefore deletes
  artifacts), reading blob stores (whose `GET` returned the S3
  `secretAccessKey`), editing cleanup policies and routing rules, invalidating
  caches, editing the blacklist, reading audit and activity logs, and `DELETE` on
  repositories, components and assets are all `nx-admin` now. Creating and
  updating repositories, uploading, searching, metrics and the remaining read
  endpoints were deliberately left as they were, because documented provisioning
  scripts and CI identities use them without administrator rights. (osTicket
  #155155)

### Added
- **Repository firewall, phase 1: identity, sources and audit mode** — components
  are identified by package URL (purl) instead of a CPE product name guessed from
  the artifact name, with a version scheme per ecosystem (Maven, npm, PyPI, NuGet,
  Docker, raw) so "1.0.0-beta" and "1.0.0" are ordered the way the ecosystem
  orders them. Advisories come from NVD, OSV and GHSA. A new **AUDIT mode**
  records what enforcement *would* do without blocking anything, and a comparison
  report shows CPE-based against purl-based matching on the existing data, so an
  operator can see the difference before switching. All enforcement sits behind a
  global master switch that is off by default. (osTicket #155155)
- **Repository firewall, phase 2: quarantine, rules, exemptions and upload
  enforcement** — a blocked component now enters a quarantine state machine and is
  released automatically once it stops matching (rather than staying blocked until
  someone notices). Five rule types were added on top of the vulnerability check:
  minimum age, unknown component, license, typosquatting and namespace confusion.
  Exemptions carry a scope and an expiry and have a request flow, so an override
  is a dated decision instead of a permanent hole. Uploads are evaluated, not just
  downloads, and the firewall has its own UI. (osTicket #155155)
- **Repository copy button copies the full URL** — the copy action on the
  repositories list now puts the absolute URL (scheme + host +
  `/repository/<name>`) on the clipboard instead of just the path. (osTicket
  #558135)
- **Delete components and assets from the UI** — the component detail page has
  delete buttons (with confirmation) for the whole component and for individual
  assets. The management API (`DELETE /api/v1/components/{id}`,
  `DELETE /api/v1/assets/{id}`) now removes the backing blob(s) from storage as
  well as the database rows, and component deletion cascades to its assets
  (previously these leaked blobs / orphaned assets). (osTicket #558135)
- **Password-gated NuGet API key reveal (Account → NuGet API Key)** — the key is
  now hidden behind a password prompt (Sonatype-style); revealing it re-verifies
  the password server-side (`POST /api/v1/security/users/me/verify-password`).
  The key is a bearer token (sent as `X-NuGet-ApiKey` or `Authorization: Bearer`)
  — now stated plainly in the UI and admin guide. (osTicket #558135)
- **Legacy NuGet V2 (OData) read support for hosted repositories** — `$metadata`,
  `FindPackagesById()`, `Packages(Id='…',Version='…')` and `Search()` are served
  as OData/Atom XML so older clients (V2 sources, legacy nuget.exe) can list,
  inspect and download packages. Content is shared with V3 (the Atom entries link
  to the V3 flat-container download); push is unchanged. Hosted-only; the full
  OData query grammar (`$filter`/`$orderby`/…) and V2 proxying are out of scope.
  (osTicket #558135)
- **NuGet API key in the UI (Account → API Key)** — the personal access token
  that doubles as the `dotnet nuget push --api-key` value (and the npm/Maven
  bearer token) is now surfaced on the Account page: view (masked, with
  show/copy) and **Reset** to regenerate it
  (`POST /api/v1/security/auth/regenerate-token`). Note: tokens are stateless
  JWTs, so a reset does not retroactively invalidate the old key before it
  expires — a persistent, individually revocable personal-access-token model is
  planned. (osTicket #117649)
- **Outbound proxy configurable in the UI (System → HTTP)** — the global forward
  proxy (`enabled/host/port/username/password/non-proxy-hosts`) can now be set at
  runtime in the web UI and takes effect immediately without a restart. The
  deployment-side `megarepo.outbound-proxy.*` (Helm/env) configuration remains
  the fallback and is used until the UI is configured. The proxy password is
  write-only (never returned to the browser; blank on save keeps the stored
  value). New table `outbound_proxy_settings` (migration `V10`). (osTicket
  #117649)

### Changed
- **The write policy of hosted repositories is applied** — `ALLOW`, `ALLOW_ONCE` and
  `DENY` could be stored but were never checked, so a second `mvn deploy` or
  `npm publish` replaced a release. The policy now covers the uploads of all formats,
  Docker tags and `POST /api/v1/components/upload`. A refused upload gets `400` with
  the wording of Nexus; npm and Maven 3.9 print the reason and `twine --skip-existing`
  recognizes it. SNAPSHOT versions, `maven-metadata.xml`, checksums, npm dist-tags and
  deprecations can still change under `ALLOW_ONCE`. New Maven, npm, PyPI and NuGet
  repositories start with `ALLOW_ONCE`. **Existing repositories keep accepting
  redeployments** unless a policy was set through the API; the upgrade guide says how
  to check that and how to protect your releases. The web UI has a field for it.

- **The repository firewall judges every upload** — in a repository in `QUARANTINE`
  mode it only looked at `mvn deploy` and `PUT`s to raw repositories. `npm publish`,
  `twine upload`, NuGet pushes and everything uploaded in the web UI or through
  `POST /api/v1/components/upload` went through unjudged, also when a group passed the
  upload on. They are now refused with `403` like a deployment: **if you use
  enforcement, expect uploads to be blocked that were accepted until now.** Nothing
  changes while the firewall is off, which is the default. A refused upload no longer
  removes the artifact it would have replaced, and npm prints the reason.
- **MegaRepo refuses to start on a database of a newer version** and says how to go on.
  An older image used to start after a failed upgrade and work with tables it does not
  know. This protects from 0.11.0 on; earlier versions only log a warning.
- **A fixed version instead of `latest`** — `docker-compose.prod.yml` runs the version in
  `MEGAREPO_VERSION` (`.env`), the Helm chart the release it belongs to. With `latest`,
  any pull or rescheduled pod could install a new version and migrate the database
  without a backup.

### Fixed
- **npm packages from hosted repositories bring their dependencies** — the package
  document contained only name, version and checksums, so `npm install` left out
  `dependencies`, `bin`, `engines`, `os`, `cpu`, peer dependencies and install scripts.
  It now carries the complete manifest, also in the abbreviated form npm and pnpm
  install from. Packages published before are completed from their stored tarballs in
  the background after the start; nothing has to be published again.
- **npm dist-tags** — `npm publish --tag` was ignored and `latest` was whatever had been
  published last, prereleases included. Tags are stored now, `latest` follows the rules
  of npm, and `npm dist-tag add|rm|ls`, `npm deprecate` and `npm unpublish` work.
- **npm and NuGet groups link to themselves** — the metadata a group served sent the
  client to the member repository for the download. With anonymous access off, pnpm
  failed with 401 there, because it sends credentials only to the repository it is
  configured with. Tarball addresses of npm groups and the links in NuGet
  registrations, search results and the V2 feed name the group now. Checksums do not
  change and existing lock files stay valid; the upgrade guide says when a
  `pnpm-lock.yaml` has to be adjusted.
- **Audit log entries are deleted after 180 days** — the audit log grew forever. A daily
  task deletes older entries, those from before the upgrade included, for the first time
  24 hours after the upgrade. `megarepo.audit.retention-days`
  (`MEGAREPO_AUDIT_RETENTION_DAYS`) changes the limit, `0` keeps everything. See
  [docs/upgrade-guide.md](docs/upgrade-guide.md#audit-log-entries-are-deleted-after-180-days).
- **Tasks run in the background** — `POST /api/v1/tasks/{id}/run` answers at once instead of
  when the task has ended, and with `409` if it is running already. The tasks page follows a
  running task and shows why the last run failed.
- **Docker: deleting one image could damage others** — tags of the same image, and images
  that share a layer, use the same file. Deleting one of them deleted the file for all, so
  after `latest` was deleted, `1.4.2` could not be pulled either. A file is now deleted with
  the last image that uses it, also while others are being pushed. This applies to deletions
  through the registry, the management API and the cache of proxy repositories.
  **Images damaged before the update stay damaged.** The new
  `GET /api/v1/admin/missing-blobs` lists them, together with artifacts of other formats
  whose content is missing; pushing an image again repairs it. See the
  [upgrade guide](docs/upgrade-guide.md#docker-images-that-earlier-versions-have-damaged).
- **Docker garbage collection** — it deleted the layers of a push that was still running, and
  those of an image whose manifest it could not read. Layers are now left alone for 24 hours
  (`megarepo.docker.gc.grace-period`), a push that relies on an older layer keeps it, and a
  repository with an unreadable manifest is skipped and named in the result of the task.
- **Docker: cleanup policies keep layers** — "last downloaded" deleted layers of images in
  use, because downloads of layers were never noted. Policies now decide about tags and
  manifests, and keep every manifest that a tag, a multi-platform image or a signature still
  needs. Layers are deleted by the garbage collection: **a repository with a cleanup policy
  needs the task "Docker Garbage Collection" to free disk space**, see the
  [upgrade guide](docs/upgrade-guide.md#docker-cleanup-policies-do-not-delete-layers).
- **Docker proxy in company networks** — it ignored the outbound proxy
  (`megarepo.outbound-proxy.*`, System → HTTP) and the HTTP proxy of the repository, and
  failed where only the proxy can resolve public names. It also ignored the user name and
  password of the repository, so private images and the higher limits of a Docker Hub
  account were out of reach. The password is sent to the registry and its own token server
  only, never to a host it redirects to.
- **Docker proxy: only complete images in the cache** — layers and manifests are stored after
  their digest has been checked. An expired tag is checked with a request Docker Hub does not
  count as a pull; if the upstream is down or its pull limit is reached, the cached tag is
  served instead of an error. Clients that want the same layer at the same time cause one
  download, a stalled one ends after `megarepo.proxy.read-timeout`, long tag lists are no
  longer cut off after the first page, and content lost from the cache is fetched again.
- **`helm push`** and other OCI clients failed because the start of an upload was answered
  with 201 instead of 202. The registry now follows the OCI Distribution Specification:
  status codes, error format, uploads that are continued or cancelled, `n` and `last` for tag
  lists and the catalog, and partial downloads (`Range`). A manifest whose layers are missing
  is refused instead of stored. See the
  [upgrade guide](docs/upgrade-guide.md#docker-stricter-answers).
- **Outbound proxy with a login set in the UI** — it answered every `https://` upstream with
  `407`, for all formats, because the login was not sent.
- **Uploads with `curl --data-binary` are no longer stored empty** — curl labels
  such a body `application/x-www-form-urlencoded`, and for PUT and PATCH a Spring
  filter parsed it as a form before the repository saw it. The request was answered
  with 201, but the stored file had 0 bytes (or the upload failed with 500 for
  binary content). A body sent as `multipart/form-data` to a raw or Maven
  repository was lost the same way, and so was a Docker blob sent with a single
  POST. Uploads under `/repository/**` and `/v2/**` are now stored byte for byte
  whatever `Content-Type` the client sends. **Files uploaded this way before the
  update are empty and have to be uploaded again**; `curl -T` / `--upload-file`,
  Maven, npm, twine, NuGet and Docker clients were not affected. A PyPI upload
  beyond the multipart size limit is now answered with 413 instead of 500.
- **Groups find an artifact behind a proxy that does not have it or cannot answer** —
  the first request for an internal artifact got a 404 if a proxy stood before the
  hosted repository in the group, and a 502 (or no answer at all) as long as that
  proxy's upstream was down. The search now goes on to the next member. If nobody has
  the artifact, the answer is 404 only when every member could be asked and 502
  otherwise, so that build tools do not remember a "not found" that nobody verified. A
  403 from the repository firewall or a proxy blacklist still ends the search.
- **Changing the members of a group keeps its writable member** — saving a new member
  list, in the web UI or with `PUT /api/v1/repositories/{name}/members`, removed
  `writableMember`, after which uploads through the group were refused.
- **Metadata from a group says when it is incomplete** — if a proxy could not be asked,
  `maven-metadata.xml` and the npm, PyPI and NuGet documents carry
  `X-MegaRepo-Incomplete` and `Cache-Control: no-store`, and a warning is logged. npm,
  PyPI and NuGet documents that are not merged come from the first member that has
  them, without asking the members behind it.
- **Groups inside groups** are resolved; they used to answer 404. Groups that contain
  each other are safe.
- **Concurrent first downloads of one version** — pip or NuGet fetching several files of
  a new version at once could create the component more than once, after which every
  further file of that version failed with a 500; Maven got a 409. There is one row per
  coordinate now. Migration V22 merges existing duplicates and keeps all their files.
  Concurrent first requests for a PyPI index page no longer get empty responses.
- **Large artifacts through proxy repositories** — artifacts are streamed into the blob
  store instead of being held in memory twice (three times with S3), so a download no
  longer needs heap for its size. S3 uploads go through a temporary file.
- **Upstreams that stop sending** — `megarepo.proxy.read-timeout` now also applies while
  the body is transferred; a stalled download used to block forever. Requests waiting
  for a download that is already running wait up to
  `megarepo.proxy.coalesced-wait-timeout` (5 minutes) and then get a 503 with
  `Retry-After`; they used to get a 404 after 60 seconds.
- **An unreachable upstream no longer slows down every request** — after a failed
  connection or a timeout, the upstream of a proxy repository is skipped for 30 seconds
  (`megarepo.proxy.unreachable-pause`), then one request tries it again. Meanwhile cached
  artifacts are served even if they have expired, groups go straight to the next member,
  and other requests get a 502 that says why. The state is in the log, in the metrics
  `megarepo_proxy_upstream_*` and on the repository's page in the web UI. Docker proxies
  are not covered.
- **Groups answer within the time limits of build tools** — a group waits 10 seconds for
  the upstream of a proxy to start answering (`megarepo.proxy.group-wait-timeout`), not a
  minute, before it asks its other members. If none of them has the artifact, it goes back
  and gives the upstream the full time. The connect timeout of proxy repositories is
  5 seconds instead of 10, and a connection attempt that timed out is not repeated.
- **Upstream logins work behind a forward proxy with a login** — with a user name for the
  outbound proxy, or for the HTTP proxy of a repository, the login of the repository at its
  upstream was dropped and the upstream answered 401. The same happened to the GitHub token
  of the advisory sync. Both logins work together now, for `http` and `https` upstreams.
- **The HTTP proxy of a NuGet repository** (`proxy.httpProxy`) is used for the service index,
  registrations and search as well, not only for packages. A changed password of a
  repository's HTTP proxy applies at once instead of after a restart.
- **The default PyPI proxy works** — `pypi-proxy` is set up with
  `https://pypi.org/simple/`, but only `https://pypi.org/` was understood, so every
  package was "not found". Both forms work now. Packages that were asked for before the
  update are found once their negative cache entry has expired (24 hours by default) or
  the repository's cache is invalidated.
- **Cached artifacts whose blob is gone** are fetched again from the upstream instead of
  being reported as not found, and expired PyPI files are served while the upstream is
  down, as in the other formats.
- **Open files** — HEAD requests and merged group metadata left the files (with S3, the
  connections) of the artifacts open. Broken uploads no longer leave `.bytes.tmp` files.
- **Downloads could undo uploads** — every download saved the whole asset to note its date,
  and with it the content as it was when the download started. An upload of the same file at
  that moment was lost: a new `maven-metadata.xml` or SNAPSHOT pointed to the old content
  again, without an error anywhere. Downloads write only the date now, once a day per file,
  and no longer wait for that or for their audit entry. Cleanup policies with "last
  downloaded" allow for this and delete a file up to a day later than before.
- **Background tasks** — a running task was shown as waiting, "Stop" did not stop it, several
  instances on one database ran each task several times, and a task that failed in the
  database started again every minute. The state is now visible while the task runs and locks
  it against other instances; a failed task waits for its next scheduled time; the lock of an
  instance that died ends after five minutes (`megarepo.tasks.lease-duration`).
- **Cleanup policies** — a run skipped about as many files as it deleted, so it took several
  days to catch up. It also deleted content that another file still used, as Docker images do
  that share a layer, and deleted it before the entry in the database was gone, so that an
  interrupted run left files without content behind.
- **Monitoring counters** — downloads, uploads and proxy cache hits and misses were always 0
  in `/actuator/prometheus`. `docs/monitoring.md` called the gauge for the used storage
  `megarepo_storage_bytes_total`; its name is `megarepo_storage_bytes`.
- **Accounts locked out by the user dialog** — changing the status of an account in the web UI
  made it impossible to log in, even when it was set to active, and the status chosen for a
  new account was ignored. Both work, and the upgrade repairs accounts that were affected.
  The API accepts the status in upper or lower case and refuses an unknown one with `400`.
- **Docker health check** — the image checked port 8081, but MegaRepo listens on
  8080, so Docker reported every container as `unhealthy`. The check now asks
  `/actuator/health` on port 8080, which also turns the container unhealthy when
  the database is unreachable. `docker-compose.prod.yml` overrode the check with
  `curl`, which the image does not contain; it uses BusyBox `wget` now.
- **`JAVA_OPTS` reaches the JVM** — the image started Java directly, so the
  `JAVA_OPTS` set in `docker-compose.prod.yml`, the Helm chart (`env.JAVA_OPTS`)
  and the admin guide had no effect, and the JVM ran with its default heap of a
  quarter of the container memory. The entrypoint now passes `JAVA_OPTS` on; the
  JVM stays PID 1 and still shuts down gracefully on `docker stop`.
- **Helm: artifacts are stored on the volume** — the chart mounted its volume at
  `/data`, but MegaRepo writes to `/opt/megarepo/data`, so every restart of the pod
  deleted all artifacts. `persistence.mountPath` now defaults to the right path, the
  volume is writable for the user of the image (`podSecurityContext.fsGroup`), and
  upgrades stop the old pod before starting the new one (`strategy: Recreate`).
  **Save the artifacts from the running pod before you upgrade**, and do not upgrade
  with `--reuse-values`, which keeps the old path:
  [upgrade guide](docs/upgrade-guide.md#helm-artifacts-were-not-stored-on-the-volume).
  The compose file in `docs/nginx-docker-proxy.md` had the same mistake.
- **Helm: `springConfig` takes effect** — it was mounted where Spring Boot does not
  look for it.
- **`megarepo.data-directory` decides where artifacts are stored** — the setting
  (`MEGAREPO_DATA_DIRECTORY`) was documented but ignored; blob stores were always
  created below the working directory. **Existing files are found where they are**, also
  if the setting names another place, with a warning that lists them. The absolute
  path of every blob store is logged at startup, together with a warning if one is
  empty although the database lists artifacts in it. See the
  [upgrade guide](docs/upgrade-guide.md#the-data-directory-setting-takes-effect).
- **The health check looks at the directories in use** — it checked a path from the
  configuration. It is `DOWN` if the blob store of any hosted or proxy repository is
  missing or not writable, and lists the directories for administrators.
- **Restoring a backup by the documentation lost the artifacts** — the archive of
  `tools/backup.sh` was unpacked one level too deep, so every download answered 404.
  Script and instructions fit together now, and have been tested by restoring into an
  empty environment. `backup.sh -c docker-compose.prod.yml` backs up a Compose
  installation, which it could not do before, and a missing data directory is an error
  instead of a backup without artifacts. **If you use the script, check its result
  after the update.**
- **Helm: `externalDatabase.password` is used** — it had no effect, and the Secret had
  to be created by hand. That still works if the value is empty.
- **Documented API calls** — the examples for creating Maven repositories, users and
  roles in the admin and the migration guide were rejected with 400.
- **Scheduled tasks seeded at installation never ran** — the seeded tasks
  (including the NVD firewall sync and the cleanup tasks) were written without a
  `next_run`, and the scheduler only considers tasks that have one. They were
  therefore skipped forever on every installation, and only a manual run did
  anything. `next_run` is now derived from the cron expression during a scheduler
  pass. A missing `next_run` deliberately does **not** mean "due immediately" —
  manual-only tasks would then fire every minute. (osTicket #155155)
- **Group repositories bypassed the firewall completely** — a download resolved
  through a group repository ran neither enforcement nor audit, so any group was a
  way around the firewall. The resolving member now governs mode, policy and
  attribution, and a block is final: the group does not fall through to the next
  member that happens to hold a clean copy. A 403 names both the group and the
  member. Setting a firewall mode on the group itself is now rejected with a 400
  instead of being silently ignored. (osTicket #155155)
- **Uploads and downloads reached different firewall verdicts** — the two paths
  had grown apart in 17 ways, among them ignored exemptions, a release button for
  components classified as malicious, rejection of components that had been
  cleared, and grandfathering without an audit trail. Both directions now decide
  through the same assembly, which makes the divergence unrepresentable rather
  than merely fixed. (osTicket #155155)
- **Visual Studio could not browse NuGet proxy repositories** — the upstream
  service index was matched with an exact `@type` comparison, but the NuGet V3
  spec allows versioned spellings (`SearchQueryService/3.5.0`), and feeds may
  publish only those. The search resource then stayed unresolved and
  `/v3/search` answered 502. Resources are now grouped by base type with a
  documented, document-order-independent preference (named variant first,
  otherwise highest version). (osTicket #155155)
- **npm proxy: cached packages now appear in Browse** — an npm proxy repository
  passed the upstream packument through unchanged, so every `dist.tarball` still
  pointed at the upstream registry. npm and pnpm therefore downloaded packages
  directly from upstream: nothing was cached, no components were created, and
  Browse stayed empty. Tarball URLs are now rewritten to point back at the
  repository, so downloads flow through MegaRepo and are cached and listed like
  any other format. Tarball URLs served by a *different* host than the configured
  `remoteUrl` (a registry with a separate download CDN) are left untouched.
  (GitHub #1)
- **npm proxy: unscoped packages were never registered as components** — the
  coordinate extractor only recognised the short tarball layout
  (`-/pkg-1.0.0.tgz`) and not the layout registries actually serve
  (`pkg/-/pkg-1.0.0.tgz`), so proxied unscoped packages were cached as assets but
  never linked to a component. Scoped packages were unaffected. (GitHub #1)
- **npm proxy: scoped-package metadata requests were very slow** — three separate
  causes, all fixed. Upstream fetches now advertise `Accept-Encoding: gzip` and
  inflate the response (the JDK HTTP client does neither on its own); the
  client's request for the abbreviated packument
  (`Accept: application/vnd.npm.install-v1+json`, which npm and pnpm send on
  every install) is forwarded upstream and cached separately from the full
  document; and metadata responses are no longer tagged with a *strong* ETag,
  which had silently prevented the servlet container from compressing them. For
  `@typescript-eslint/parser` this takes the response from ~15.7 MB uncompressed
  to ~2.5 MB on the wire. (GitHub #1)
- Admin guide: corrected the NuGet API-key login snippet to read the `token`
  field (was `accessToken`).
- **Every documented login snippet worked against the wrong endpoint** — the
  admin guide, the Nexus migration guide, the architecture document and the
  upgrade test all posted to `/api/v1/auth/login` and read `.accessToken`. The
  endpoint is `/api/v1/security/auth/login` and the response field is `token`,
  so anyone following the guides — a migrator most of all — got a 404 on their
  first step.

### UI
- **Screens and controls follow the server's rules** — the operational screens
  that became administrator-only (tasks, blob stores, cleanup policies, routing
  rules, audit log) are no longer offered to accounts that cannot use them, and
  the delete controls for repositories, components and assets are hidden the same
  way. The repository screens themselves stay open, because creating and updating
  a repository is deliberately still open on the server. The blob store picker on
  the create screen falls back to a name field for non-administrators instead of
  a select that silently lists nothing. This is presentation only — the server
  enforces every one of these rules for itself. (osTicket #155155)

### Removed
- **Settings without effect** — remove them from your configuration if you have set them:
  `megarepo.blob-stores.default-path` (`MEGAREPO_BLOB_STORES_DEFAULT_PATH`), which only the
  health check read; `megarepo.security.jwt.refresh-token-expiry` (`auth.refreshTokenExpiry`
  in the Helm chart), because MegaRepo issues no refresh tokens; and
  `megarepo.firewall.quarantine.retention`, because decided quarantine entries are kept.

## 0.8 (2026-03-29)

### Highlights
- **7 milestones completed** (0.2 through 0.8)
- **113 issues closed** across 56 sprints
- **5 format plugins**: Maven, PyPI, npm, Raw, Docker
- **Real-world validated**: Spring Boot built through proxy (245 artifacts)
- **Production-ready**: Swagger API, admin guide, migration guide, backup tools

### Features
- Docker Registry V2 support (push/pull, proxy, multi-arch, GC)
- 15 default repositories on first startup
- Proxy cache TTL configuration + upstream authentication
- Format-specific search fields (Maven GAV, npm scope, PyPI)
- File upload widget for Raw repositories
- User/role CRUD complete (create, edit, delete)
- Group repository member picker
- Cleanup policy presets (simple mode + advanced)
- Task scheduling and execution
- License management with active user tracking (30-day audit log)
- Blob store create/manage UI with storage metrics
- Repository edit page (online/offline, proxy URL, group members)
- Account page with password change, profile editing

### Infrastructure
- Prometheus metrics (/actuator/prometheus) with custom gauges/counters
- Grafana dashboard JSON template
- Production docker-compose.yml with health checks, memory limits
- nginx TLS reverse proxy template
- Helm chart for Kubernetes deployment
- CI pipeline: build, test, integration test (Docker API), package, deploy
- Docker Hub publishing (bsnsoft/megarepo)

### Security
- JWT authentication with Docker token auth flow
- Anonymous access scoped to repository reads only
- SSRF protection on proxy URLs
- Path traversal protection
- Input validation on all DTOs
- Tomcat thread exhaustion fix
- OWASP Top 10 scan passed (except rate limiting)

### Documentation
- Admin guide, migration guide (from Nexus), upgrade guide
- Backup & restore procedures with scripts
- TLS setup guide, nginx proxy guide
- Monitoring guide with alert rules
- Support process with SLA tiers
- arc42 architecture document (IST/SOLL)
- API documentation via Swagger UI

### UI
- Professional design system (Inter font, consistent spacing)
- Tailwind CSS v4 with proper @layer cascade
- SVG icons throughout (no emoji)
- Responsive layout with mobile sidebar
- DE/EN landing page at bsnsoft.de/megarepo
- Impressum + Datenschutz (legal compliance)

