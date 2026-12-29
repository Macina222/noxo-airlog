# Export and import of the history: design

Date: 29 December 2026 · Status: approved by the user the same day (readings and notes; schedules are set again by hand)

## Why

The full history exists only on the collector. Moving to another collector (e.g. from the old phone to a Raspberry Pi) must not lose
it, and must not need `scp`. The app must take only its own export, not any CSV.

## Approaches

- **A file through the app (chosen):** Export from the old collector, change the address, Import into the new one. Also a backup.
- Collector to collector: fewer taps, but both must run at once and no copy is left.
- A plain CSV with a mark in its header: simplest, but Excel breaks it easily, and the notes don't fit in.

## The file

`noxo-airlog-YYYY-MM-DD.zip`:

- `airlog.json`: `{"format": "noxo-airlog-export", "version": 1, "created", "readings", "first", "last", "notes", "sha256"}`;
  `first` / `last` are epoch seconds, `sha256` is that of `env.csv`
- `env.csv`: every column of the collector's file, in time order, one row per timestamp (the last one, as in `/api/rows`)
- `notes.json`: `[{"t", "type"}]`, spike causes and water tank answers

Never in it: the purifier's password, the phones' keys, the ntfy topic, schedules (they hold the home location).

`version` goes up only when an older app or collector could not read the file. A new column in `env.csv` does not need that: a
collector that doesn't know a column refuses the file and says to update it.

## Rules

1. The app checks the format, the version and the checksum, and shows the number of readings and the dates before it sends anything.
2. The collector checks all of that again, and every row: known columns, a time, numbers where numbers belong, not in the future.
   One bad row refuses the whole file. Nothing is changed then.
3. Readings are added, never replaced: for the same time the collector keeps its own. So an import can be repeated, and a second
   export just before the old collector is switched off fills the gap.
4. The merge runs in `logger.py`, the only program that writes `env.csv`. Readings saved during the merge are kept. The file from
   before is left as `env.csv.before-import`.
5. Import only from a paired phone over Tailscale, like control. Export needs no pairing, like `/api/rows`.
6. After an import the app downloads the history again and adds it to its own copy. Readings that only the phone has stay: with an
   old export and a dead collector they may be the only copy. (The first version of this design replaced the phone's copy.)

## Collector

`collector/transfer.py` (stdlib): `write_export`, `unpack`, `merge`. `API_VERSION` 3; `MIN_COLLECTOR_API` stays 1.

- `GET /api/export`: the ZIP
- `GET /api/import`: 200 when this phone may import. Asked first, because the answer to an upload refused halfway gets lost
- `POST /api/import` (`application/zip`, at most 100 MB): answers `{"added", "readings", "notes"}`. `api.py` unpacks the file to
  `~/airlog_import.csv` and asks `logger.py` (`POST /api/import` on 127.0.0.1:8001) to merge it
- Imported notes go to `~/dyson_events.json`, which nothing else writes and which has no limit of 500 notes

## App

`data/HistoryTransfer.kt` (download, check, upload) and the History card in Settings, above Advanced (`TransferCard.kt`).
It is hidden in demo mode and without a collector.

## Left out

Automatic or cloud backups, export from the phone's own shorter copy, undo in the app.

## Build order

1. `transfer.py` with tests: round trip, repeated import, damaged / foreign / newer file, bad row, duplicate and unordered rows
2. `logger.py`, `control.py`, `api.py`: endpoints with tests; `deploy.sh`
3. App: `HistoryTransfer.kt` with tests, then the card
4. Both ends together with the real `env.csv`; docs and `CLAUDE.md`
