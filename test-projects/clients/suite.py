"""What every client has to be able to do, written down once for all of them."""

import re
import secrets
import time
import traceback

#: The columns of the report, in this order. Every tool that publishes and downloads has them all.
COLUMNS = {
    "publish": "publish",
    "refused": "publish again, ALLOW_ONCE",
    "replaced": "publish again, ALLOW",
    "hosted": "from hosted",
    "proxy": "from proxy",
    "group": "from group",
    "login": "wrong password",
    "reader": "read-only account",
    "guest-on": "guests on",
    "guest-off": "guests off",
    "permissions": "permissions per repository",
}


def case(column, title=None):
    """Marks a method as a case, in a column of the report or, with a title, below the table."""
    def mark(method):
        method.case = (column, title or COLUMNS[column])
        return method
    return mark


class Failure(AssertionError):
    pass


def check(condition, message, *evidence):
    if not condition:
        raise Failure("\n".join([message, *map(str, evidence)]))


def says(result, pattern, what):
    """A refusal has to say why, in what the client prints. Returns that line for the report."""
    line = result.line(pattern)
    check(line, f"{what}: the output does not say why, expected /{pattern}/", result)
    return line


class Outcome:

    def __init__(self, suite, column, title, status, seconds, note):
        self.suite = suite
        self.column = column
        self.title = title
        self.status = status
        self.seconds = seconds
        self.note = note


class Suite:
    """The cases of one tool. They run one after the other; the suites run at the same time."""

    #: How the tool is called in the report and on the command line.
    name = None
    #: The format of the repositories it uses, or None.
    format = None
    #: Which jobs of the CI there are, see .github/workflows/ci.yml.
    job = None
    #: Names of images in the Dockerfile.
    images = ()
    #: Only with --thorough, or if it is named.
    weekly = False

    def __init__(self, world):
        self.world = world
        self.containers = world.containers
        self.version = "?"

    @property
    def open(self):
        return self.world.instances["open"]

    @property
    def closed(self):
        return self.world.instances["closed"]

    @property
    def upstreams(self):
        return self.world.upstreams

    def registries(self):
        """Host names under which nginx offers a single Docker repository, see docs/nginx-docker-proxy.md."""
        return {}

    def set_up(self):
        """Repositories, accounts and containers."""

    def tear_down(self):
        """Removes the containers of this tool. At the end of a run all of them go anyway."""
        own = f"{self.containers.prefix}-{self.name}"
        self.containers.remove(own, own + "-local")

    def cases(self):
        found = {}
        for base in reversed(type(self).__mro__):
            for name, member in vars(base).items():
                if hasattr(member, "case"):
                    found.setdefault(name)
                elif member is None:
                    found.pop(name, None)  # the tool leaves this case out
        return [getattr(self, name) for name in found]

    def run(self, only=None):
        """Yields an outcome for each case."""
        start = time.monotonic()
        try:
            self.set_up()
        except Exception:
            yield Outcome(self.name, "set-up", "set-up", "FAIL", time.monotonic() - start, traceback.format_exc())
            return
        for method in self.cases():
            column, title = method.case
            if only and only not in (column, method.__name__):
                continue
            start = time.monotonic()
            try:
                status, note = "ok", method()
            except Failure as failure:
                status, note = "FAIL", str(failure)
            except Exception:
                status, note = "FAIL", traceback.format_exc()
            yield Outcome(self.name, column, title, status, time.monotonic() - start, note)


class PackageClient(Suite):
    """
    The cases that make sense for every client that publishes and downloads.

    A tool says how it does the two, in `publish` and `fetch`, and which words of its output
    explain a refusal. Everything goes through nginx with TLS, as it does for users.
    """

    #: What the output has to contain when ...
    SAYS_VERSION_EXISTS = r"does not allow updating"
    SAYS_NOT_LOGGED_IN = r"\b401\b|unauthorized"
    SAYS_MAY_NOT_PUBLISH = r"permission 'add'"
    #: Neither reading nor publishing. None: as when it may not publish.
    SAYS_MAY_NOT_USE = None
    SAYS_MAY_NOT_READ = r"permission 'read'|\b403\b|forbidden"
    #: Many clients have no login to send then, and say so without asking the server. None: as above.
    SAYS_GUEST_MAY_NOT_PUBLISH = None

    #: Whether publishing a version again is refused also where the write policy is ALLOW.
    ALWAYS_ONCE = False

    def publish(self, server, repository, account, name, version, marker):
        raise NotImplementedError

    def fetch(self, server, repository, account, name, version):
        """The result of the command, and the marker in what it has downloaded or None."""
        raise NotImplementedError

    def publish_upstream(self, name, version, marker):
        """Something for the proxies to fetch."""
        self.upstreams.publish(self.format, name, version, marker)

    def repository(self, kind):
        return f"{self.name}-{kind}"

    def package(self, case):
        return f"{self.name}-{case}"

    def set_up(self):
        for server in (self.open, self.closed):
            self.create_repositories(server)
        self.publisher = self.accounts["publisher"]
        self.reader = self.accounts["reader"]
        self.start()
        self.version = self.find_version()

    def create_repositories(self, server):
        once, again, other, proxy, group = map(self.repository, ("once", "again", "other", "remote", "all"))
        server.hosted(once, self.format, "ALLOW_ONCE")
        server.hosted(again, self.format, "ALLOW")
        server.hosted(other, self.format, "ALLOW")
        server.proxy(proxy, self.format, self.upstreams.url[self.format])
        server.group(group, self.format, [once, again, proxy], writable=once)
        used = (once, again, proxy, group)
        self.accounts = {
            "publisher": server.account(f"{self.name}-publisher", self.format,
                                        {repository: "browse read add edit" for repository in used}),
            "reader": server.account(f"{self.name}-reader", self.format,
                                     {repository: "browse read" for repository in used})}

    def start(self):
        """Starts the container with the tool."""

    def find_version(self):
        """What the tool says about itself."""
        return "?"

    # ── The cases ────────────────────────────────────────────────────────

    def published(self, server, kind, account, name, version, marker):
        result = self.publish(server, self.repository(kind), account, name, version, marker)
        check(result.ok, f"Publishing {name} {version} to {kind} failed", result)
        return result

    def fetched(self, server, kind, account, name, version, marker):
        result, found = self.fetch(server, self.repository(kind), account, name, version)
        check(result.ok, f"Downloading {name} {version} from {kind} failed", result)
        check(found == marker, f"Downloaded {name} {version} from {kind}: expected '{marker}', got '{found}'", result)
        return result

    @case("publish")
    def publishes(self):
        self.published(self.closed, "once", self.publisher, self.package("app"), "1.0.0", "first")

    @case("hosted")
    def downloads_from_hosted(self):
        self.fetched(self.closed, "once", self.publisher, self.package("app"), "1.0.0", "first")

    @case("refused")
    def does_not_replace_a_version(self):
        name = self.package("app")
        result = self.publish(self.closed, self.repository("once"), self.publisher, name, "1.0.0", "second")
        check(not result.ok, "A version that exists was accepted again", result)
        self.fetched(self.closed, "once", self.publisher, name, "1.0.0", "first")
        return says(result, self.SAYS_VERSION_EXISTS, "Publishing a version again")

    @case("replaced")
    def replaces_a_version_where_allowed(self):
        name = self.package("again")
        self.published(self.closed, "again", self.publisher, name, "1.0.0", "first")
        result = self.publish(self.closed, self.repository("again"), self.publisher, name, "1.0.0", "second")
        if self.ALWAYS_ONCE:
            check(not result.ok, "A version that exists was accepted again", result)
            self.fetched(self.closed, "again", self.publisher, name, "1.0.0", "first")
            return says(result, self.SAYS_VERSION_EXISTS, "Publishing a version again")
        check(result.ok, "Replacing a version was refused", result)
        self.fetched(self.closed, "again", self.publisher, name, "1.0.0", "second")

    @case("proxy")
    def downloads_from_a_proxy(self):
        name = self.package("upstream")
        self.publish_upstream(name, "1.0.0", "upstream")
        self.fetched(self.closed, "remote", self.publisher, name, "1.0.0", "upstream")

    @case("group")
    def downloads_from_a_group(self):
        """What a member has, what only the upstream has, and the hosted one where both have it."""
        both = self.package("both")
        upstream = self.package("grouped")
        self.publish_upstream(both, "1.0.0", "wrong")
        self.publish_upstream(upstream, "1.0.0", "upstream")
        self.published(self.closed, "once", self.publisher, both, "1.0.0", "ours")
        self.fetched(self.closed, "all", self.publisher, both, "1.0.0", "ours")
        self.fetched(self.closed, "all", self.publisher, upstream, "1.0.0", "upstream")

    @case("login")
    def says_that_the_password_is_wrong(self):
        name = self.package("app")
        wrong = self.publisher.with_wrong_password()
        result = self.publish(self.closed, self.repository("once"), wrong, name, "2.0.0", "wrong")
        check(not result.ok, "Published with a wrong password", result)
        line = says(result, self.SAYS_NOT_LOGGED_IN, "Publishing with a wrong password")
        result, _ = self.fetch(self.closed, self.repository("once"), wrong, name, "1.0.0")
        check(not result.ok, "Downloaded with a wrong password", result)
        says(result, self.SAYS_NOT_LOGGED_IN, "Downloading with a wrong password")
        return line

    @case("reader")
    def lets_a_reader_download_only(self):
        name = self.package("app")
        self.fetched(self.closed, "once", self.reader, name, "1.0.0", "first")
        result = self.publish(self.closed, self.repository("once"), self.reader, name, "2.0.0", "reader")
        check(not result.ok, "Published with a read-only account", result)
        return says(result, self.SAYS_MAY_NOT_PUBLISH, "Publishing with a read-only account")

    @case("guest-on")
    def lets_guests_download_only(self):
        name = self.package("app")
        self.published(self.open, "once", self.publisher, name, "1.0.0", "first")
        self.fetched(self.open, "all", None, name, "1.0.0", "first")
        result = self.publish(self.open, self.repository("once"), None, name, "2.0.0", "guest")
        check(not result.ok, "A guest has published", result)
        return says(result, self.SAYS_GUEST_MAY_NOT_PUBLISH or self.SAYS_NOT_LOGGED_IN, "Publishing as a guest")

    @case("guest-off")
    def turns_guests_away(self):
        result, _ = self.fetch(self.closed, self.repository("once"), None, self.package("app"), "1.0.0")
        check(not result.ok, "A guest has downloaded although guests may not", result)
        return says(result, self.SAYS_NOT_LOGGED_IN, "Downloading as a guest")

    @case("permissions")
    def keeps_to_the_permissions_of_the_account(self):
        """The account may use its own repositories, and neither publish to another nor read it."""
        name = self.package("other")
        result = self.publish(self.closed, self.repository("other"), self.publisher, name, "1.0.0", "other")
        check(not result.ok, "Published to a repository without a permission for it", result)
        line = says(result, self.SAYS_MAY_NOT_USE or self.SAYS_MAY_NOT_PUBLISH, "Publishing without a permission")
        self.store(self.closed, "other", name, "1.0.0", "other")
        result, _ = self.fetch(self.closed, self.repository("other"), self.publisher, name, "1.0.0")
        check(not result.ok, "Downloaded from a repository without a permission for it", result)
        says(result, self.SAYS_MAY_NOT_READ, "Downloading without a permission")
        return line

    #: Whether the tool can publish over plain http, with the configuration that `publish` writes.
    PUBLISHES_OVER_HTTP = True

    @case("large", "a large package, refused")
    def says_why_for_a_large_package_too(self):
        """
        The refusal comes while the client is still sending. If the server just hangs up then, all
        there is to see is a broken connection. With nginx in between, and without.
        """
        marker = secrets.token_hex(12_000_000)
        servers = [self.closed, self.closed.without_nginx()] if self.PUBLISHES_OVER_HTTP else [self.closed]
        for number, server in enumerate(servers):
            name = self.package(f"large-{number}")
            result = self.publish(server, self.repository("once"), self.publisher.with_wrong_password(), name, "1.0.0", marker)
            check(not result.ok, "Published with a wrong password", result)
            says(result, self.SAYS_NOT_LOGGED_IN, f"Publishing a large package to {server.url_inside} with a wrong password")
            self.published(server, "once", self.publisher, name, "1.0.0", marker)
            result = self.publish(server, self.repository("once"), self.publisher, name, "1.0.0", "second" + marker)
            check(not result.ok, "A version that exists was accepted again", result)
            says(result, self.SAYS_VERSION_EXISTS, f"Publishing a large package to {server.url_inside} again")

    # ── The lines to copy, from the web UI and from the documentation ────

    #: The two addresses under which people open the web UI: plain http, and https behind nginx.
    def origins(self, server):
        return [f"http://{server.name}:8080", server.url_inside]

    def ui_lines(self, kind, origin, repository, type="hosted", **more):
        """See World.ui_lines. For the account that publishes, with its password filled in."""
        tools = self.world.ui_lines(kind, origin, self.publisher.name, {
            "name": self.repository(repository), "format": self.format, "type": type, "members": []}, **more)
        return {tool: {title: code.replace("YOUR_PASSWORD", self.publisher.password) for title, code in lines.items()}
                for tool, lines in tools.items()}

    def beside(self, image, **others):
        """
        A second container of the tool, where localhost:8080 is MegaRepo. The README is written for
        somebody who tries it on their own machine.
        """
        return self.containers.run_idle(f"{self.name}-local", self.world.images[image],
                                        network=f"container:{self.open.container.name}", **others)

    def store(self, server, kind, name, version, marker):
        """Publishes as administrator, who may do everything."""
        from servers import PASSWORD, Account
        self.published(server, kind, Account("admin", PASSWORD), name, version, marker)


def strip_colors(text):
    return re.sub(r"\x1b\[[0-9;]*[A-Za-z]", "", text)


def find(lines, title):
    """The snippet whose title begins like this."""
    found = [code for name, code in lines.items() if name.startswith(title)]
    check(len(found) == 1, f"The web UI has {len(found)} snippets '{title}…', only: {list(lines)}")
    return found[0]


def must(result):
    """For steps that are not what is tested."""
    if not result.ok:
        raise RuntimeError(str(result))
    return result
