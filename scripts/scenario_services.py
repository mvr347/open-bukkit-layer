# SPDX-License-Identifier: Apache-2.0
"""Services a scenario's plugins need besides the server (scenario key "services"): a Redis and a
MariaDB server per side, in the side's folder on free local ports (HuskSync needs both). The
scenario's files name the ports as {redis_port} and {mysql_port}; MariaDB has the database
"scenario", user root without a password. The programs (redis-server, mariadbd,
mariadb-install-db) must be installed: a missing one makes the scenario broken, never skipped.
"""

import getpass
import os
import shutil
import socket
import subprocess
import tempfile
import time

KNOWN = ("redis", "mariadb")


def free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


class Services:
    def __init__(self, names, work):
        unknown = [n for n in names if n not in KNOWN]
        if unknown:
            raise ValueError(f"unknown services {unknown}")
        self.names, self.dir = names, os.path.abspath(os.path.join(work, "services"))
        self.ports = {f"{'mysql' if n == 'mariadb' else n}_port": free_port() for n in names}
        self.procs = []
        self.temp = None

    def fill(self, text):
        """A scenario file's text with the ports put in."""
        for key, port in self.ports.items():
            text = text.replace("{" + key + "}", str(port))
        return text

    def start(self):
        """Starts every service and waits until it answers; raises when one does not."""
        os.makedirs(self.dir, exist_ok=True)
        for name in self.names:
            program = "redis-server" if name == "redis" else "mariadbd"
            if not shutil.which(program) and not os.path.exists("/usr/sbin/" + program):
                raise RuntimeError(f"service {name}: {program} is not installed")
            getattr(self, name)()

    def spawn(self, name, cmd):
        log = open(os.path.join(self.dir, name + ".log"), "w")
        self.procs.append(subprocess.Popen(cmd, stdout=log, stderr=subprocess.STDOUT))

    def redis(self):
        port = self.ports["redis_port"]
        self.spawn("redis", ["redis-server", "--port", str(port), "--bind", "127.0.0.1", "--save", "",
                             "--appendonly", "no", "--dir", self.dir])
        self.wait("redis", lambda: self.answers(port, b"PING\r\n", b"+PONG"))

    def mariadb(self):
        # A Unix socket path has at most 107 bytes: the socket lives in a short folder of its own.
        self.temp = tempfile.mkdtemp(prefix="mariadb-")
        data, sock = os.path.join(self.dir, "mariadb"), os.path.join(self.temp, "sock")
        user = getpass.getuser()
        # A starting MariaDB deletes every "#sql*" file in its temporary folder, also those of
        # another one that is being set up there: each gets a folder of its own.
        tmp = os.path.join(self.temp, "tmp")
        os.mkdir(tmp)
        made = subprocess.run(["mariadb-install-db", "--no-defaults", f"--datadir={data}", f"--user={user}",
                               f"--tmpdir={tmp}",
                               "--auth-root-authentication-method=normal", "--skip-test-db"],
                              stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors="replace")
        if made.returncode:
            # The cause stands above the general help it ends with.
            lines = [x for x in made.stdout.splitlines() if "ERROR" in x or "rror:" in x] or made.stdout.splitlines()
            raise RuntimeError(f"service mariadb: mariadb-install-db: exit {made.returncode}: {' | '.join(lines[:8])}")
        mariadbd = shutil.which("mariadbd") or "/usr/sbin/mariadbd"
        self.spawn("mariadb", [mariadbd, "--no-defaults", f"--datadir={data}", f"--socket={sock}", f"--tmpdir={tmp}",
                               f"--port={self.ports['mysql_port']}", "--bind-address=127.0.0.1",
                               f"--user={user}", f"--pid-file={data}/mariadbd.pid", "--skip-name-resolve",
                               "--performance-schema=OFF", "--innodb-buffer-pool-size=16M"])
        create = ["mariadb", "--no-defaults", f"--socket={sock}", "-uroot", "-e", "CREATE DATABASE scenario"]
        self.wait("mariadb", lambda: subprocess.run(create, capture_output=True).returncode == 0)

    @staticmethod
    def answers(port, ask, want):
        try:
            with socket.create_connection(("127.0.0.1", port), timeout=1) as s:
                s.sendall(ask)
                return s.recv(64).startswith(want)
        except OSError:
            return False

    def wait(self, name, ok, limit=60):
        end = time.time() + limit
        while time.time() < end:
            if ok():
                return
            if self.procs[-1].poll() is not None:
                break
            time.sleep(0.3)
        raise RuntimeError(f"service {name} did not start (see services/{name}.log)")

    def stop(self):
        for p in self.procs:
            if p.poll() is None:
                p.terminate()
        for p in self.procs:
            try:
                p.wait(timeout=20)
            except subprocess.TimeoutExpired:
                p.kill()
        if self.temp:
            shutil.rmtree(self.temp, ignore_errors=True)
