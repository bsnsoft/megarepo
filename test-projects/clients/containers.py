"""The docker command line, as far as the tests need it. Python standard library only."""

import os
import re
import subprocess
import threading
import time


class Result:
    """What a command has printed, and whether it succeeded."""

    def __init__(self, command, code, output, seconds):
        self.command = command
        self.code = code
        self.output = output
        self.seconds = seconds

    @property
    def ok(self):
        return self.code == 0

    def line(self, pattern):
        """The first line that matches, for the report."""
        for line in self.output.splitlines():
            if re.search(pattern, line, re.IGNORECASE):
                return re.sub(r"\x1b\[[0-9;]*[A-Za-z]", "", line).strip()
        return None

    def __str__(self):
        output = self.output if len(self.output) < 6000 else self.output[:2000] + "\n[...]\n" + self.output[-4000:]
        return f"$ {self.command}\n{output}\n[exit code {self.code}, {self.seconds:.1f} s]"


def execute(arguments, stdin=None, timeout=300, shown=None):
    """Runs a program on this machine. A timeout is a failure like any other, with what was printed."""
    if isinstance(stdin, str):
        stdin = stdin.encode()
    start = time.monotonic()
    process = subprocess.Popen(
        arguments, stdin=subprocess.PIPE if stdin is not None else subprocess.DEVNULL,
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    try:
        output, _ = process.communicate(stdin, timeout=timeout)
        code = process.returncode
    except subprocess.TimeoutExpired:
        process.kill()
        output, _ = process.communicate()
        output += f"\n[gave up after {timeout} s]".encode()
        code = 124
    return Result(shown or " ".join(arguments), code, output.decode(errors="replace"), time.monotonic() - start)


class Containers:
    """The containers, the network and the volumes of one run. They share a prefix and end with it."""

    def __init__(self, prefix):
        self.prefix = prefix
        self.network = prefix
        self.created = []
        self.pulled_from = {}
        self.lock = threading.Lock()

    def docker(self, *arguments, stdin=None, timeout=300, check=True):
        result = execute(["docker", *arguments], stdin, timeout)
        if check and not result.ok:
            raise RuntimeError(str(result))
        return result

    def has(self, image):
        return self.docker("image", "inspect", image, check=False).ok

    def pull(self, image):
        """
        Fetches an image. The registries on the internet are not what is tested, so a hiccup of
        one of them must not fail the run. All images are pinned by digest: that is what makes it
        safe to take them from a mirror.
        """
        if self.has(image):
            return
        sources = [image]
        if "." not in image.split("/")[0]:
            sources.append("mirror.gcr.io/" + (image if "/" in image else "library/" + image))
        for attempt in range(6):
            source = sources[attempt % len(sources)]
            result = self.docker("pull", "--quiet", source, timeout=600, check=False)
            if result.ok:
                self.pulled_from[image] = source
                return
            print(f"Pulling {source} failed, trying again: {result.output.strip()[-300:]}", flush=True)
            time.sleep(5 * attempt)
        raise RuntimeError(f"Could not pull {image}")

    def local_name(self, image):
        """What `docker` knows the image as. Another name if it is from the mirror."""
        return self.pulled_from.get(image, image)

    def remove_images(self, images):
        """Those that `pull` has fetched. Others were there before."""
        found = [self.pulled_from.pop(image) for image in images if image in self.pulled_from]
        if found:
            self.docker("rmi", *found, check=False)

    def create_network(self):
        self.docker("network", "create", self.network)

    def subnets(self):
        return self.docker("network", "inspect", self.network, "--format",
                           "{{range .IPAM.Config}}{{.Subnet}} {{end}}").output.split()

    def run(self, name, image, *command, options=(), env=None, aliases=(), network=None):
        """Starts a container in the background."""
        container = Container(self, f"{self.prefix}-{name}")
        with self.lock:
            self.created.append(container.name)
        arguments = ["run", "--detach", "--name", container.name, "--label", self.prefix,
                     "--network", network or self.network]
        for alias in aliases:
            arguments += ["--network-alias", alias]
        for key, value in (env or {}).items():
            arguments += ["--env", f"{key}={value}"]
        self.docker(*arguments, *options, self.local_name(image), *command)
        return container

    def run_idle(self, name, image, options=(), shell="/bin/sh", **others):
        """Starts a container that does nothing, to run the commands of a test in."""
        return self.run(name, image, "-c", "trap 'exit 0' TERM; while :; do sleep 1; done",
                        options=("--entrypoint", shell, *options), **others)

    def remove(self, *names):
        with self.lock:
            self.created = [name for name in self.created if name not in names]
        self.docker("rm", "--force", "--volumes", *names, check=False)

    def remove_all(self):
        with self.lock:
            names, self.created = self.created, []
        if names:
            self.docker("rm", "--force", "--volumes", *reversed(names), check=False)
        self.docker("network", "rm", self.network, check=False)


class Container:

    def __init__(self, containers, name):
        self.containers = containers
        self.name = name

    def sh(self, script, *arguments, env=None, cwd=None, timeout=180, shell="sh", stdin=None):
        """Runs a script in the container. `arguments` are $1, $2, ... in it."""
        command = ["docker", "exec"] + (["--interactive"] if stdin is not None else [])
        for key, value in (env or {}).items():
            command += ["--env", f"{key}={value}"]
        if cwd:
            command += ["--workdir", cwd]
        return execute([*command, self.name, shell, "-c", script, shell, *map(str, arguments)],
                       stdin, timeout, shown=script + "".join(f" {a!r}" for a in arguments))

    def write(self, path, content):
        result = self.sh('mkdir -p "$(dirname "$1")" && cat > "$1"', path, stdin=content)
        if not result.ok:
            raise RuntimeError(str(result))

    def unpack(self, path, archive):
        """Unpacks the bytes of a tar file into a directory."""
        result = self.sh('mkdir -p "$1" && tar -xf - -C "$1"', path, stdin=archive)
        if not result.ok:
            raise RuntimeError(str(result))

    def publish(self, path, archive):
        """
        Adds the files of a tar file to a directory that others add the same ones to, or read, at the
        same time. So every file appears at once and complete, which tar itself does not do.
        """
        result = self.sh("""
            set -e
            mkdir -p "$1"
            unpacked=$(mktemp -d "$1.XXXXXX")
            tar -xf - -C "$unpacked"
            cd "$unpacked"
            find . -type d -exec mkdir -p "$1/{}" \\;
            find . -type f -exec mv -f "{}" "$1/{}" \\;
            test -z "$(find . -type f)"
            rm -rf "$unpacked"
            """, path, stdin=archive)
        if not result.ok:
            raise RuntimeError(str(result))

    def port(self, port):
        """The address on this machine that leads to a published port."""
        return self.containers.docker("port", self.name, str(port)).output.split("\n")[0].strip()

    def logs(self, *arguments):
        return self.containers.docker("logs", *arguments, self.name, check=False).output

    def wait_for(self, condition, what, seconds=300):
        """Waits until `condition` returns something true, and returns that."""
        deadline = time.monotonic() + seconds
        while time.monotonic() < deadline:
            answer = condition()
            if answer:
                return answer
            time.sleep(0.5)
        logs = [line for line in self.logs("--tail", "300").splitlines() if not line.startswith("ACCESS|")]
        raise RuntimeError("\n".join([f"{self.name}: gave up waiting for {what}", *logs[-40:]]))


def pinned_images(dockerfile):
    """The images by the name after AS."""
    with open(dockerfile, encoding="utf-8") as file:
        return dict(reversed(pair) for pair in re.findall(r"^FROM (\S+) AS (\S+)$", file.read(), re.MULTILINE))


def on_ci():
    return os.environ.get("GITHUB_ACTIONS") == "true"
