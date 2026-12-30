"""Stands between MegaRepo and PostgreSQL, and hangs up when it is told to.

CONTROL_DIRECTORY/dbproxy.json:

    {"cut_commits": 5}   passes every fifth COMMIT on to the database, and drops the connection
                         before the answer. The transaction is committed, and MegaRepo cannot know

Without that it copies bytes.
"""

import asyncio
import json
import os
import re
import sys

DATABASE = os.environ.get("DATABASE", "127.0.0.1:5432")
PORT = int(os.environ.get("PORT", "15432"))

# The JDBC driver prepares COMMIT once per connection (message "Parse", with a name for the
# statement) and then only refers to that name (message "Bind").
PARSE_COMMIT = re.compile(rb"P....([^\x00]*)\x00COMMIT\x00", re.DOTALL)
BIND = re.compile(rb"B....\x00([^\x00]*)\x00", re.DOTALL)


class State:
    cut_every = 0
    seen = 0
    cut = 0


async def watch(path):
    while True:
        try:
            with open(path, encoding="utf-8") as file:
                State.cut_every = json.load(file).get("cut_commits", 0)
        except (OSError, ValueError):
            State.cut_every = 0
        await asyncio.sleep(0.5)


class Session:
    """One connection of MegaRepo."""

    def __init__(self):
        self.commit_statements = set()

    def is_commit_to_cut(self, data):
        self.commit_statements.update(PARSE_COMMIT.findall(data))
        if not State.cut_every or not any(name in self.commit_statements for name in BIND.findall(data)):
            return False
        State.seen += 1
        if State.seen % State.cut_every:
            return False
        State.cut += 1
        print(f"cut the connection after a COMMIT ({State.cut})", flush=True)
        return True


async def copy(reader, writer, is_last=lambda data: False):
    """@return whether it ended because of is_last"""
    try:
        while data := await reader.read(65536):
            last = is_last(data)
            writer.write(data)
            await writer.drain()
            if last:
                return True
    except ConnectionError:
        pass
    return False


async def serve(client_reader, client_writer):
    host, port = DATABASE.split(":")
    try:
        db_reader, db_writer = await asyncio.open_connection(host, int(port))
    except OSError:
        client_writer.close()
        return
    answers = asyncio.create_task(copy(db_reader, client_writer))
    requests = asyncio.create_task(copy(client_reader, db_writer, Session().is_commit_to_cut))
    done, _ = await asyncio.wait({answers, requests}, return_when=asyncio.FIRST_COMPLETED)
    if requests in done and requests.result():
        client_writer.transport.abort()
        await asyncio.sleep(1)  # The database gets the time to carry it out.
    for task in (answers, requests):
        task.cancel()
    for writer in (client_writer, db_writer):
        writer.close()


async def main(directory):
    watcher = asyncio.create_task(watch(os.path.join(directory, "dbproxy.json")))
    server = await asyncio.start_server(serve, "127.0.0.1", PORT)
    async with server:
        await asyncio.gather(server.serve_forever(), watcher)


if __name__ == "__main__":
    asyncio.run(main(sys.argv[1]))
