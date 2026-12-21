"""AIES MySQL 8.0: consistent snapshot and offline replay preparation. Never imports SQL."""
import argparse
import datetime as dt
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess as sp
import tempfile

ROOT = Path(os.environ["LOCALAPPDATA"]) / "AIES" / "recovery"
DOCKER = ["docker", "exec", "aies-dev-mysql-1"]
AUTH = 'export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"; exec '
DB = "ai_evaluate"
POS = re.compile(rb"^-- CHANGE (?:REPLICATION SOURCE|MASTER) TO (?:SOURCE|MASTER)_LOG_FILE='(binlog\.\d+)', (?:SOURCE|MASTER)_LOG_POS=(\d+);")
NAME = re.compile(r"binlog\.\d{6,}")


def query(sql):
    result = sp.check_output(DOCKER + ["sh", "-c", AUTH + 'mysql -uroot -N -B -e "$1"', "mysql", sql])
    return [line.split("\t") for line in result.decode().splitlines()]


def digest(file):
    with file.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def snapshot():
    info = query("SELECT @@server_uuid,@@gtid_mode,@@log_bin,@@binlog_format,@@binlog_row_image")[0]
    if info[1:] != ["OFF", "1", "ROW", "FULL"]:
        raise RuntimeError("Unexpected GTID/binlog configuration")
    count = int(query("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='ai_evaluate'"
                      " AND table_type='BASE TABLE' AND engine='InnoDB'")[0][0])
    path = ROOT / dt.datetime.now().strftime("%Y%m%d-%H%M%S-%f")
    path.mkdir(parents=True)
    file = path / "full.sql"
    command = AUTH + ("mysqldump -uroot --single-transaction --source-data=2 --quick --hex-blob "
                      "--no-tablespaces --set-gtid-purged=OFF --routines --events --triggers ai_evaluate")
    with file.open("xb") as stream:
        sp.run(DOCKER + ["sh", "-c", command], stdout=stream, check=True)
    return inspect_snapshot(path, info, count)


def inspect_snapshot(path, info, count):
    file = path / "full.sql"
    point = None
    tables = 0
    completed = False
    with file.open("rb") as stream:
        for line in stream:
            match = POS.match(line)
            if match:
                point = [match[1].decode(), int(match[2])]
            tables += int(line.startswith(b"CREATE TABLE "))
            completed |= line.startswith(b"-- Dump completed on")
    if not completed or not point or tables != count or count == 0:
        raise RuntimeError("Incomplete snapshot, non-InnoDB tables or missing coordinates")
    meta = dict(server=info[0], database=DB, start=point, tables=tables, sha256=digest(file))
    (path / "manifest.json").write_text(json.dumps(meta, indent=2), encoding="utf8")
    print("Snapshot:", path, tables, "tables", point, flush=True)
    return path


def verify(folder):
    meta = json.loads((folder / "manifest.json").read_text(encoding="utf8"))
    if meta["database"] != DB or digest(folder / "full.sql") != meta["sha256"]:
        raise RuntimeError("Snapshot checksum or database mismatch")
    return meta


def prepare(folder, stop):
    meta = verify(folder)
    if query("SELECT @@server_uuid")[0][0] != meta["server"]:
        raise RuntimeError("Different server UUID")
    start, pos = meta["start"]
    head = query("SHOW MASTER STATUS")[0]
    end, last = stop.split(":") if stop else head[:2]
    last = int(last)
    logs = {name: int(size) for name, size, *_ in query("SHOW BINARY LOGS")}
    if start not in logs or end not in logs:
        raise ValueError("Unknown or expired log coordinates")
    if not NAME.fullmatch(start) or not NAME.fullmatch(end) or end < start:
        raise ValueError("Invalid file range")
    names = [name for name in logs if start <= name <= end]
    if len(names) != int(end[7:]) - int(start[7:]) + 1 or not all(NAME.fullmatch(n) for n in names):
        raise ValueError("Binlog gap")
    if not all(name in logs for name in names) or not 4 <= pos <= logs[start]:
        raise ValueError("Missing or purged log")
    if not 4 <= last <= logs[end] or (end == start and last < pos):
        raise ValueError("Invalid stop coordinate")
    if stop and [end, str(last)] != head[:2] and [end, last] != meta["start"]:
        # Use only a verified transaction boundary. Never accept a position inside a transaction.
        events = query("SHOW BINLOG EVENTS IN '%s' FROM %d LIMIT 1" % (end, last))
        if not events or events[0][2] not in ("Anonymous_Gtid", "Gtid"):
            raise ValueError("Select the starting position of the first excluded transaction")
    target = folder / ("until-%s-%d" % (end, last))
    target.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=folder) as tmp:
        paths = []
        for name in names:
            file = Path(tmp) / name
            size = last if name == end else logs[name]
            with file.open("xb") as stream:
                sp.run(DOCKER + ["head", "-c", str(size), "/var/lib/mysql/" + name], stdout=stream, check=True)
            if file.stat().st_size != size:
                raise RuntimeError("Binlog length mismatch")
            paths.append(str(file))
        output = Path(tmp) / "changes.sql"
        with output.open("xb") as stream:
            sp.run(["mysqlbinlog", "--no-defaults", "--verify-binlog-checksum", "--force-if-open",
                    "--skip-gtids", "--database=" + DB, "--start-position=" + str(pos),
                    "--stop-position=" + str(last), *paths], stdout=stream, check=True)
        if not output.stat().st_size:
            raise RuntimeError("No mysqlbinlog output")
        replay = target / "changes.sql"
        output.replace(replay)
    check = dict(start=meta["start"], stop=[end, last], sha256=digest(replay), full=meta["sha256"])
    (target / "checks.json").write_text(json.dumps(check, indent=2), encoding="utf8")
    print("Verified replay material:", target, "No SQL imported.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=["backup", "verify", "prepare", "due"])
    parser.add_argument("--snapshot")
    parser.add_argument("--stop", help="binlog.000123:456, first excluded transaction")
    args = parser.parse_args()
    if args.action in ("backup", "due"):
        if args.action == "due":
            for existing in sorted(ROOT.glob(dt.date.today().strftime("%Y%m%d") + "-*/manifest.json")):
                verify(existing.parent)
                print("Verified today's existing snapshot")
                raise SystemExit(0)
        path = snapshot()
        verify(path)
        if args.action == "due":
            cutoff = dt.datetime.now().timestamp() - 30 * 86400
            old = [p.parent.name for p in ROOT.glob("*/manifest.json") if p.stat().st_mtime < cutoff]
            print("Review for archival (>30 days, no automatic deletion):", old)
    else:
        if not args.snapshot or not re.fullmatch(r"\d{8}-\d{6}-\d{6}", args.snapshot):
            parser.error("Provide --snapshot YYYYMMDD-HHMMSS-ffffff")
        path = ROOT / args.snapshot
        if args.action == "verify":
            print("Verified", verify(path)["tables"], "tables")
        else:
            prepare(path, args.stop)
