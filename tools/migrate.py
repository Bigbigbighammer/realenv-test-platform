"""One-time H2 backup import using the two drivers packaged by Maven."""

import os
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

from postgres import database

root = Path(__file__).resolve().parents[1]
backup = root / ".local" / "archive-h2" / "realenv.mv.db"
if not backup.is_file() or (root / ".local" / "review.token").exists():
    sys.exit("Stop the workbench and copy realenv.mv.db into .local/archive-h2 first")
with (
    tempfile.TemporaryDirectory() as temp,
    zipfile.ZipFile(root / "control/target/control-0.1.0.jar") as jar,
):
    drivers = [
        jar.extract(p, temp)
        for p in jar.namelist()
        if p.startswith(("BOOT-INF/lib/postgresql-", "BOOT-INF/lib/h2-"))
        and p.endswith(".jar")
    ]
    if len(drivers) != 2:
        sys.exit("Build the application with both JDBC drivers before importing")
    subprocess.run(
        [
            "java",
            "-cp",
            os.pathsep.join(drivers),
            "tools/MigrateH2.java",
            str(backup)[:-6],
        ],
        cwd=root,
        env={**os.environ, **database()},
        check=True,
        timeout=300,
    )
