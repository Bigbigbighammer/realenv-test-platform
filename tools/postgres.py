"""Private loopback PostgreSQL cluster for the workbench. Never use a system data directory."""

import os
import secrets
import shutil
import subprocess
from pathlib import Path

BASE = Path(__file__).resolve().parents[1] / ".local" / "postgres"
DATA = BASE / "data"
PORT = 15432


def binary(name):
    folder = os.getenv("PG_BIN")
    config = BASE.parent / "pg-bin"
    if not folder and config.is_file():
        folder = config.read_text(encoding="utf8").strip()
    path = shutil.which(name, path=folder)
    if not path:
        raise RuntimeError(
            f"Set PG_BIN to the PostgreSQL bin directory containing {name}"
        )
    return path


def run(name, *args, **kwargs):
    return subprocess.run([binary(name), *args], check=True, timeout=80, **kwargs)


def password(name):
    path = BASE / name
    if not path.exists():
        if (DATA / "PG_VERSION").exists():
            raise RuntimeError(
                "Missing local database credential. Restore the project backup."
            )
        with open(path, "x", opener=lambda p, f: os.open(p, f, 0o600)) as output:
            output.write(secrets.token_hex(32))
    return path.read_text(encoding="ascii").strip()


def local():
    BASE.mkdir(parents=True, exist_ok=True, mode=0o700)
    admin = password("admin.key")
    secret = password("app.key")
    if not (DATA / "PG_VERSION").exists():
        run(
            "initdb",
            "-D",
            DATA,
            "-U",
            "workbench_admin",
            "--auth=scram-sha-256",
            "--encoding=UTF8",
            "--locale=C",
            "--pwfile",
            BASE / "admin.key",
        )
    if not running():
        run(
            "pg_ctl",
            "-D",
            DATA,
            "-l",
            BASE / "server.log",
            "-o",
            f"-h 127.0.0.1 -p {PORT} -c timezone=UTC",
            "-w",
            "start",
        )
    if not (BASE / "configured").exists():
        sql = f"""
        SELECT 'CREATE ROLE realenv LOGIN PASSWORD ''{secret}''' WHERE NOT EXISTS
          (SELECT 1 FROM pg_roles WHERE rolname = 'realenv') \\gexec
        SELECT 'CREATE DATABASE realenv OWNER realenv' WHERE NOT EXISTS
          (SELECT 1 FROM pg_database WHERE datname = 'realenv') \\gexec
        """
        run(
            "psql",
            "-X",
            "-w",
            "-h",
            "127.0.0.1",
            "-p",
            str(PORT),
            "-U",
            "workbench_admin",
            "-d",
            "postgres",
            "-v",
            "ON_ERROR_STOP=1",
            input=sql,
            text=True,
            env={**os.environ, "PGPASSWORD": admin},
        )
        (BASE / "configured").touch()
    return {
        "REALENV_DB_URL": f"jdbc:postgresql://127.0.0.1:{PORT}/realenv",
        "REALENV_DB_USER": "realenv",
        "REALENV_DB_PASSWORD": secret,
    }


def running():
    return (
        subprocess.run(
            [binary("pg_ctl"), "-D", DATA, "status"],
            check=False,
            stdout=subprocess.DEVNULL,
            timeout=5,
        ).returncode
        == 0
    )


def database():
    if "REALENV_DB_URL" not in os.environ:
        return local()
    url = os.environ["REALENV_DB_URL"]
    if not url.startswith("jdbc:postgresql://"):
        raise ValueError("REALENV_DB_URL must use PostgreSQL")
    return {
        k: os.environ[k]
        for k in ("REALENV_DB_URL", "REALENV_DB_USER", "REALENV_DB_PASSWORD")
    }


if __name__ == "__main__":
    import sys

    if sys.argv[1:] == ["stop"]:
        if (DATA / "PG_VERSION").exists() and running():
            run("pg_ctl", "-D", DATA, "-m", "fast", "-w", "stop")
    else:
        local()
        print(f"Local PostgreSQL ready on 127.0.0.1:{PORT}")
