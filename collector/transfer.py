"""Export and import of the history, to move it to another collector. api.py makes and unpacks the file; logger.py, the only
program that writes env.csv, merges it.

Design: docs/superpowers/specs/2026-12-29-history-export-import-design.md
"""
import csv
import hashlib
import heapq
import io
import json
import os
import re
import shutil
import time
import zipfile
import zlib
from datetime import datetime, timezone

FORMAT = "noxo-airlog-export"   # mirrored by the app's data/HistoryTransfer.kt, like VERSION and the names in the ZIP
VERSION = 1                     # raise only when older apps or collectors can't read the file
MAX_ZIP = 100 * 1024 * 1024     # about 30 years of readings
MAX_CSV = 2 ** 31 - 1           # what a ZIP holds without its 64-bit extension
MAX_JSON = 10 * 1024 * 1024
# In the home folder, because api.py and logger.py both know it.
IMPORT_FILE = os.path.join(os.path.expanduser("~"), "airlog_import.csv")

NUMBERS = {"temp_c", "humidity_pct", "pm25", "pm10", "pm25_raw", "pm10_raw", "voc", "nox", "hcho", "hcho_raw"}
AHEAD_S = 3600                  # the clocks may differ; a reading from far ahead would stop the app's sync until that day
OFFSET_BITS = 40

NOT_OURS = "this is not a Noxo AirLog export"
DAMAGED = "this export is damaged"
NEWER = "this export was made by a newer version, update the collector first"


def _columns(header: bytes) -> list[str]:
    columns = header.decode("utf-8", "replace").strip().split(",")
    if columns[0] != "timestamp_utc" or len(set(columns)) != len(columns):
        raise ValueError(DAMAGED)
    return columns


def _full_row(columns: list[str]) -> re.Pattern:
    fields = (rb"(-?\d{1,6}(\.\d{1,6})?)?" if c in NUMBERS else rb'([^,"\r\n]{0,200}|"[^"\r\n]{0,200}")' for c in columns[1:])
    return re.compile(b",".join([rb"20[2-9]\d-\d\d-\d\dT\d\d:\d\d:\d\dZ", *fields]) + rb"\r?\n")


ANY_ROW = re.compile(rb"\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ,.*", re.DOTALL)   # as much as the readers of env.csv need


def _index(f, pattern: re.Pattern, end: int | None = None, until: float = float("inf")) -> tuple[list[int], int]:
    """(time << OFFSET_BITS | offset of the line) of every row before `end` that fits, in time order, and the number of the others.
    One number per row, because a year has half a million."""
    keys, bad, offset = [], 0, f.tell()
    for line in f:
        if end is not None and offset >= end:
            break
        t = None
        if pattern.fullmatch(line):
            try:
                t = int(datetime.fromisoformat(line[:19].decode() + "+00:00").timestamp())
            except ValueError:   # e.g. 30 February
                pass
        if t is not None and t <= until:
            keys.append(t << OFFSET_BITS | offset)
        else:
            bad += 1
        offset += len(line)
    keys.sort()
    # A time logged twice: the last one counts, as in api.py's build_rows_payload.
    return [k for k, following in zip(keys, keys[1:] + [-1]) if k >> OFFSET_BITS != following >> OFFSET_BITS], bad


def _rows(f, keys: list[int]):
    for k in keys:
        f.seek(k & (1 << OFFSET_BITS) - 1)
        yield k >> OFFSET_BITS, f.readline()


# ── export (api.py) ──

def write_export(csv_path, notes: list[dict], out) -> None:
    """Writes the ZIP to `out`. Lines that were cut off (the power went out) are left out: an import would refuse them."""
    with open(csv_path, "rb") as f, zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
        header = f.readline()
        keys, _ = _index(f, _full_row(_columns(header)), until=time.time() + AHEAD_S)
        if not keys:
            raise ValueError("there are no readings to export yet")
        digest = hashlib.sha256(header)
        entry = zipfile.ZipInfo("env.csv", time.localtime()[:6])
        entry.compress_type = zipfile.ZIP_DEFLATED
        with z.open(entry, "w") as dst:
            dst.write(header)
            for _, line in _rows(f, keys):
                digest.update(line)
                dst.write(line)
        z.writestr("notes.json", json.dumps(notes))
        z.writestr("airlog.json", json.dumps({
            "format": FORMAT, "version": VERSION,
            "created": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
            "readings": len(keys), "first": keys[0] >> OFFSET_BITS, "last": keys[-1] >> OFFSET_BITS,
            "notes": len(notes), "sha256": digest.hexdigest()}))


# ── import: the file (api.py) ──

def _json(z: zipfile.ZipFile, name: str):
    if z.getinfo(name).file_size > MAX_JSON:
        raise ValueError(DAMAGED)
    return json.loads(z.read(name))


def _is_note(n) -> bool:
    return (isinstance(n, dict) and type(n.get("t")) is int and 0 <= n["t"] <= time.time() + AHEAD_S
            and isinstance(n.get("type"), str) and re.fullmatch(r"[\w -]{1,40}", n["type"]) is not None)


def unpack(upload, csv_path) -> list[dict]:
    """Checks the file, writes its readings to csv_path and returns its notes. ValueError when it is not a whole export."""
    try:
        with zipfile.ZipFile(upload) as z:
            try:
                about = _json(z, "airlog.json")
            except (KeyError, ValueError):
                raise ValueError(NOT_OURS) from None
            if not isinstance(about, dict) or about.get("format") != FORMAT:
                raise ValueError(NOT_OURS)
            if type(about.get("version")) is not int or about["version"] > VERSION:
                raise ValueError(NEWER)
            notes = _json(z, "notes.json")
            if not isinstance(notes, list) or not all(map(_is_note, notes)) or z.getinfo("env.csv").file_size > MAX_CSV:
                raise ValueError(DAMAGED)
            digest = hashlib.sha256()
            with z.open("env.csv") as src, open(csv_path, "wb") as dst:
                while chunk := src.read(1 << 20):
                    digest.update(chunk)
                    dst.write(chunk)
            if digest.hexdigest() != about.get("sha256"):
                raise ValueError(DAMAGED)
            return [{"t": n["t"], "type": n["type"]} for n in notes]
    except zipfile.BadZipFile as e:   # also a wrong CRC inside a real ZIP
        raise ValueError(DAMAGED if "CRC" in str(e) else NOT_OURS) from None
    except (KeyError, json.JSONDecodeError, UnicodeDecodeError, RecursionError, EOFError, zlib.error, NotImplementedError,
            RuntimeError):   # RuntimeError: encrypted
        raise ValueError(DAMAGED) from None


# ── import: the readings (logger.py) ──

def merge(new_csv, csv_path, cols: list[str], lock) -> dict:
    """Adds the readings of new_csv to csv_path, whose header is `cols`. ValueError when any of them is wrong; then, and when the
    disk is full, csv_path stays as it was. `lock` is held by the logger while it appends a row."""
    csv_path = str(csv_path)
    tmp = csv_path + ".import.tmp"
    header = ",".join(cols).encode() + b"\r\n"
    try:
        with open(new_csv, "rb") as new, open(tmp, "wb") as out:
            columns = _columns(new.readline())
            if not set(columns) <= set(cols):
                raise ValueError(NEWER)
            new_keys, bad = _index(new, _full_row(columns), until=time.time() + AHEAD_S)
            if bad or not new_keys:
                raise ValueError(f"{DAMAGED}: {bad} wrong rows" if bad else "this export has no readings")

            def in_our_columns(line: bytes) -> bytes:
                if columns == cols:
                    return line
                row = dict(zip(columns, next(csv.reader([line.decode("utf-8", "replace")]))))
                text = io.StringIO()
                csv.writer(text).writerow([row.get(c, "") for c in cols])
                return text.getvalue().encode()

            out.write(header)
            with lock:
                end = os.path.getsize(csv_path) if os.path.exists(csv_path) else 0
            # A new collector may have no readings yet; its header is written above.
            with open(csv_path, "rb") if end else io.BytesIO() as old:
                old.readline()
                old_keys, _ = _index(old, ANY_ROW, end)
                ours = {k >> OFFSET_BITS for k in old_keys}
                new_keys = [k for k in new_keys if k >> OFFSET_BITS not in ours]
                kept = ((t, line.rstrip(b"\r\n") + b"\r\n") for t, line in _rows(old, old_keys))
                added = ((t, in_our_columns(line)) for t, line in _rows(new, new_keys))
                for _, line in heapq.merge(kept, added):
                    out.write(line)
            if end:
                shutil.copyfile(csv_path, csv_path + ".before-import")
            with lock:
                if os.path.exists(csv_path):   # saved in the meantime
                    with open(csv_path, "rb") as old:
                        old.seek(end or len(header))
                        shutil.copyfileobj(old, out)
                out.flush()
                os.fsync(out.fileno())
                out.close()   # Windows can't replace an open file
                os.replace(tmp, csv_path)
        return {"added": len(new_keys), "readings": len(old_keys) + len(new_keys)}
    finally:
        if os.path.exists(tmp):
            os.remove(tmp)


def add_notes(notes: list[dict], path) -> int:
    """Adds imported notes that are not in the file yet; returns their number. In this file they come before the phones' own
    (api.py's build_events_payload), so for the same time a newer answer still wins."""
    try:
        with open(path) as f:
            have = json.load(f)
    except FileNotFoundError:
        have = []
    if not isinstance(have, list):
        raise OSError(f"{path} can't be read")
    known = set()
    for e in have:
        try:
            known.add((int(datetime.fromisoformat(e["ts"]).timestamp()), e.get("type")))
        except (KeyError, ValueError, TypeError, AttributeError):
            continue
    fresh = [n for n in notes if (n["t"], n["type"]) not in known]
    if fresh:
        tmp = str(path) + ".tmp"
        with open(tmp, "w") as f:
            json.dump(have + [{"ts": datetime.fromtimestamp(n["t"]).astimezone().isoformat(), "type": n["type"]} for n in fresh], f, indent=1)
        os.replace(tmp, path)
    return len(fresh)
