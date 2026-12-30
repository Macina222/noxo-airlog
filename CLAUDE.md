# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Overview

**Noxo AirLog** (formerly Dyson Extended; Android package `pl.mzych.noxoairlog`, GitHub repo `noxo-airlog`): an Android app for a Dyson PH2 purifier (Purifier Humidify+Cool Formaldehyde). Never use "Dyson" in the product name; descriptions may say it works with Dyson purifiers. The parts run on different machines and share no code:

- **Collector** (`collector/`): runs under Termux on an always-on Android phone (SSH alias `xperia-collector`, Tailscale host `xperia-5-iii`). It talks to the purifier over local MQTT and appends one row per minute to `env.csv`.
- **Android app** (`android/`): the product. Reads the collector API over Tailscale.

The desktop Streamlit dashboard (`legacy/`) was removed on 11 Dec 2026; code comments that name `app.py` or "the dashboard" say where a port came from (see git history). Syncthing is no longer used: `~/Dyson/env.csv` on the computer is an old copy (last row 14 Dec 2026), and the only live history is on the collector until a backup feature exists (see `android/ROADMAP.md`).

There is no linter config or packaging. Dependencies are installed by hand (see below). Tests: `python -m unittest discover collector` (collector paging, CSV tail reads, notify quiet hours / failed sends, logger saving / header migration, autostart files) and the Android unit tests under `android/app/src/test`.

## Commands

```bash
# Deploy the collector: scp logger.py, control.py, schedules.py, transfer.py, api.py, notify.py, setup.py, start.sh to the phone's ~/, then run ~/start.sh there
./deploy.sh
```

`collector/setup.py` is the one-time purifier setup (Dyson account login with an e-mailed code via `libdyson_rest`, pick the purifier, its IP, local MQTT check under its own client ID) and writes `~/.dyson_local.json`, which `logger.py` reads; `logger.py` exits with a hint when that file is missing. `--ip` changes only the IP, `--check` only tests, `--notify` (also offered after the first setup) picks a random ntfy topic (`noxo-airlog-…`), merges it into `~/notify_config.json` (keeps the other keys) and sends a test push. The Dyson password/token is never stored.

Off the phone (Raspberry Pi, Linux/Windows/macOS computer) the collector runs via `collector/run.py`: a stdlib supervisor that keeps `logger.py`, `api.py` and `notify.py` going (restart delays 10/10/30 s, logs in `<data dir>/logs`), and `--install` / `--uninstall` set up autostart (systemd user unit, Windows Task Scheduler, launchd; `--dry-run` prints the steps). The data folder is `$DYSON_DATA_DIR` (set by `run.py --data-dir`, default `~/DysonData`); `logger.py` falls back to `~/storage/shared/DysonData` when `~/storage/shared` exists (Termux), and `api.py`'s `CANDIDATES` list both. On non-Termux devices `read_battery` reads a Linux laptop battery from sysfs or reports "no battery on this collector".

`deploy.sh` copies `logger.py`, `control.py`, `schedules.py`, `transfer.py`, `api.py`, `notify.py`, `setup.py` and `start.sh` to the phone, then runs `~/start.sh` there (which restarts all three loops). On the phone, `~/.termux/boot/start-dyson.sh` runs `start.sh` at boot. The old `dyson.sh` boot script was disabled (renamed `.disabled`) because it started a second `logger.py`: two MQTT clients with the same ID keep kicking each other off the purifier.

## Releases

The About screen's "Check for updates" (`android/.../data/Updates.kt`) reads GitHub's `releases/latest` and compares its tag with `versionName`. So every GitHub Release tag must be `v` + `versionName` from `android/app/build.gradle.kts` (e.g. `v1.1`), published as a full release (not draft/pre-release, which `latest` skips), and `versionCode` goes up by 1 each release.

The release description is also the app's "What's changed" sheet (`WhatsChanged.kt`; first start after an update, and Settings → About), so have it ready when the APK is published. The sheet lists every version up to the installed one (newest open) and understands only `**bold**`, whole `_italic_` lines, `- ` lists and `[text](https://…)` links.

Changelogs follow the 1.2 one: in English, for users (what they can do now, no code terms), one `- ` line per change, in up to two categories, `**What's new in X**` and `**Fixed in X**` (leave out an empty one). Always end by saying whether the collector must be updated; it must when `MIN_COLLECTOR_API` went up, and say so too when only a collector fix needs it:

```markdown
**What's new in 2.1**
- Charts: pick your own date range.

**Fixed in 2.1**
- Old readings no longer look current.

**Update your collector too** (see [Update the collector](https://github.com/Macina222/noxo-airlog/blob/main/docs/collector-setup.md#update-the-collector)): <why>.
```

or, when it isn't needed: `Your collector needs no update if it already works with 2.0.` plus the same link for older versions.

## Data contract: `env.csv`

`collector/logger.py` defines the schema in `COLS`: `timestamp_utc`, `temp_c`, `humidity_pct`, smoothed `pm25`/`pm10`, `pm25_raw`/`pm10_raw`, `voc`, `nox`, `hcho`, `hcho_raw`, followed by the device-state keys in `STATE_KEYS` (`fpwr fnsp auto hume humt hflr haut rect msta wacd cltr nmod wath cdrr clcr fdir oson osal osau ancp oscs faults`), stored as raw Dyson MQTT strings. This PH04 reports the deep-clean stage as `clcr` (older code used `clsc`; `load_data` and `api.parse_row` alias it). `fdir` ON = front/cooling jet, OFF = back/diffused; `ancp` is the oscillation preset (`0045`/`0090`/`0180`/`0350`/`CUST`/`BRZE` = Breeze). The logger also dumps the full latest product-state to `~/dyson_state.json` on the phone for discovering further keys.

**Faults / water tank.** This model never sets `wacd` (always `NONE`). Warnings arrive as `CURRENT-FAULTS` on the separate `status/faults` topic (the purifier's broker rejects wildcard subscriptions, so `logger.py` subscribes to `status/current` and `status/faults` explicitly and sends `REQUEST-CURRENT-FAULTS` every minute). `faults` holds the non-OK entries, `;`-joined (e.g. `tnke=FAIL;ui02=FAIL`); `ui02=FAIL` seems permanent and harmless. Product warnings: `tnke` tank empty, `tnkp` tank present, `fltr` filter, `cldu` clean due. `api.effective_wacd` folds `tnke`/`tnkp` into `wacd` as `TNKE`/`TNKP`, so every `wacd != NONE` consumer works unchanged. The full latest payload is in `~/dyson_faults.json` and the message types seen are in `~/dyson_msgtypes.json`.

- When you add a column, append it to `STATE_KEYS`/`COLS`. `migrate_csv_header()` rewrites an existing CSV's header on startup. Older rows can lack the newer columns, so consumers must accept missing columns.
- The "app" values, meaning the numbers shown in the MyDyson app, are derived from raw fields with this scaling:
  - `pm25_app = pm25_raw`
  - `pm10_app = pm10_raw`
  - `voc_app = voc / 10`
  - `nox_app = nox / 10`
  - `hcho_app = hcho_raw / 1000` (mg/m³)

  The API and the app use these `*_app` values everywhere. The unscaled `pm25`/`pm10`/`hcho` columns are the device's internal smoothed values.
- Timestamps are stored in UTC and displayed in the local time zone (the phone's in the app, the collector's in `api.py`/`notify.py`).

## Duplicated logic to keep in sync

`collector/api.py` is deliberately stdlib-only (it runs on Termux). These pairs must stay in sync:

- The tier names and colors (`TIERS`) and the per-pollutant cutoffs: `CUTOFFS` in api.py ↔ `DYSON_CUTOFFS` in `android/.../data/Severity.kt`
- The raw→app scaling described above
- The supported models: `SUPPORTED` in `collector/setup.py` (by MQTT product type, e.g. `358K`) ↔ `SUPPORTED_PURIFIERS` in `data/Onboarding.kt` ↔ the table in `docs/collector-setup.md`. `setup.py --report` (also offered after setting up an unsupported model) writes a redacted `~/dyson_report.json` and prints a link to the `.github/ISSUE_TEMPLATE/new_purifier.yml` form
- The collector version: `API_VERSION` in `collector/api.py` (sent as `api_version` in `/api/now`) ↔ `MIN_COLLECTOR_API` in `data/DysonApi.kt`. Raise `API_VERSION` by 1 when the collector offers the app something new, and `MIN_COLLECTOR_API` only when the app can't do without it; older collectors get the "Update the collector" pop-up (`CollectorVersionTest` checks the app never needs more than `api.py` has)
- The collector setup guide: `android/.../data/Onboarding.kt` (steps, commands, `GUIDE_ANCHORS`) ↔ `docs/collector-setup.md` (same steps; `OnboardingTest` checks every anchor is a `##` heading) ↔ the actual commands of `collector/setup.py`, `run.py`, `start.sh`
- The tank events (water alerts < 30 min apart = one event; `TNKE` in it = refill without asking; only tank-out events get the "Water tank filled?" question, unanswered = refill, expires after 24 h): `tank_events` / `TANK_MERGE_S` in `collector/api.py` (used by `notify.py`'s `rule_tank_question`, push 5 min after the tank is back, click `noxoairlog://state`) ↔ `android/.../data/TankEvents.kt` (`tankEvents`, `pendingTankQuestion`; used by `Predictions.kt` and the State card).
- The stale-data limit and advice: `STALE_MIN` / `rule_collector_stale` in `collector/notify.py` ↔ `data/DataAge.kt` and `DataAgeHeader` in `NowScreen.kt`
- Purifier control: `command_data` / `app_state`, the list of phones and the error statuses in `collector/control.py` ↔ `Setting` / `ControlState` / `PairedPhone` / `ControlProblem` in `data/Control.kt`. The app sends the key only to Tailscale addresses and keeps it in `control.xml`, outside the Google backup
- Alert limits: `LIMITS` / `clean_limits` in `collector/control.py` ↔ the keys of `DEFAULT_THRESHOLDS` in `data/AppSettings.kt`. The paired phones share them (`~/airlog_limits.json`, `POST /api/limits`, `limits` in `/api/control`; the last change wins, `limitsStep` in `data/ControlRules.kt`), and `notify.load_config` puts them over `thresholds` in `notify_config.json`
- Notification settings: `NOTIFICATIONS` / `clean_notifications` in `collector/control.py` ↔ `PushRule` in `data/Notifications.kt` ↔ `DEFAULT_CONFIG["enabled"]` in `notify.py` (tests check all three). A paired phone reads them in `/api/control` and writes them with `POST /api/notifications` to `~/airlog_notifications.json`, which `notify.load_config` puts over `notify_config.json`; the app keeps no copy. `new_phone` can't be turned off. The alerts named under the quiet hours in `NotificationsScreen.kt` are `QUIET_BYPASS` in `notify.py`
- When Auto is offered during a spike: `rule_pollutant` in `collector/notify.py` ↔ `manualFan` in `data/ControlRules.kt` (manual speed below 10, purifier on)
- Schedules: the fields and checks in `clean` / `_info` in `collector/schedules.py` ↔ `Schedule.toJson` / `parseSchedule` in `data/Schedules.kt`
- The export file: the names in the ZIP, `FORMAT` and `VERSION` in `collector/transfer.py` ↔ `readExport` in `data/HistoryTransfer.kt`. A new number column in `COLS` also goes into `NUMBERS` in `transfer.py`
- The demo mode data: `android/app/src/main/assets/demo/` (read by `data/Demo.kt`) is made by `tools/make_demo_data.py` (needs pandas, from `~/Dyson/env.csv`) through `api.py`'s own `build_rows_payload` / `build_now_payload` / `build_history_payload`. Re-run it after changing those payloads, `SYNC_COLUMNS` or `HistoryStore`'s CSV format; `DemoTest` checks the assets parse
- `AirScale` in `data/AirScale.kt` (Polish IJP / European / US AQI, by the home's country, or chosen in Settings) colours the Outside tab and the reports; the European and US bands cover only PM. `data/Outlook.kt` is the outdoor outlook (`notify.py` has a subset: `STORM_CODE`, `GUST_KMH`, `WET_PROB`, `AIRING_HOURS`); `OutlookParityTest` checks its texts against the fixtures in `android/app/src/test/resources/outlook/` (GIOŚ responses repeat `@context`; `giosRows` renames those keys first)

**The last reading** (`data/NowCache.kt`): `NowModel` starts with the collector's last `/api/now` and `/api/history` answers from `last_now.json`, never in demo mode or for another address. Until the first real answer `NowModel.live` is false: whatever needs current data ("All good", the Auto offer, the stale warning) must check it. Errors shown to the user come from `data/ConnectionText.kt` (what to do), not from `e.message`; technical details belong in Diagnose setup.

**Home screen widgets** (`android/.../widget/`, Jetpack Glance): one WorkManager job (`WidgetWorker`, every 30 min, the widget's refresh button, or opening the app: `MainActivity.onStart`) saves a `WidgetSnapshot` to `widgets.json` in app storage and all four widgets only draw it; `NowModel` saves the same snapshot after its 10-min recompute. The history is loaded only when a widget other than Right now is placed. Never enqueue one-off work from a receiver's `onUpdate` (it can set off another `onUpdate`). Widgets must look like the app's cards: text, icons, rings and charts are tinted pictures from `WidgetArt.kt` (Glance can't use the app's font). Report texts shared with the Reports tab are in `data/DayTakeaways.kt`.

**Healthy humidity** (`AppSettings.optimalHumidity`, `data/Humidity.kt`): a dew point of 7–12 °C, but in the cold only as much as keeps the air on a weak corner (fRsi 0.7) under 80 %, for the average outdoor temperature of the next 24 h. `rememberTipsModel` saves that average; the widgets use it too, and after a day without a new one the limit is off. `optimal_humidity` in `api.py` (the web page) doesn't know the weather.

api.py serves `/api/now`, `/api/history`, and a mobile HTML status page at `/`. It looks for `env.csv` in the paths listed in `CANDIDATES`. `/api/now` also carries `collector` (phone battery via Termux:API `termux-battery-status`, cached 60 s). Each pollutant has `good_below` (first `CUTOFFS` edge) and `climate` has `temp_comfort_range` (`TEMP_COMFORT`, mirrors the dashboard's default temp comfort) for clients such as the Android app (`android/`), which reads `/api/now`, `/api/history` and `/api/rows` over Tailscale. `/api/events` (old dashboard notes still in `~/dyson_events.json`, merged with the app's answers to "Water tank filled?" and its spike causes (Charts "Confirm" / "Something else"): `POST /api/events` `{"t", "type"}`, type in `PHONE_EVENT_TYPES` (`refill`/`tank_checked` + the 9 causes `cooking cleaning window spray candles smoking shower pets other`, mirrored by `NOTE_CAUSES` in `data/Spikes.kt`), validated by `add_phone_event`, stored in the separate `~/dyson_phone_events.json` apart from the old notes) and `/api/rows?since=<epoch s>&limit=<≤10000>` returns every reading after `since` as compact arrays (`columns` = `SYNC_COLUMNS`, `rows`, `more`, `next_since`); the app keeps a local copy (`android/.../data/HistoryStore.kt`, `readings.csv` in app storage) and only fetches new rows. If you change `SYNC_COLUMNS`, keep `HistoryStore.rowToReading` in sync.

**Purifier control** (`collector/control.py`, stdlib; design in `docs/superpowers/specs/2026-12-27-purifier-control-design.md`) runs inside `logger.py`, which owns the only MQTT connection, and listens on `127.0.0.1:8001`. `api.py` passes `/api/control`, `/api/pair` and `/api/phones` (list and remove paired phones) to it, only for Tailscale addresses. A phone pairs with night mode on the purifier's remote (`mode-reason` `PRC`) or a 6-digit code (Termux notification, `setup.py --code`) and gets a key; `~/airlog_keys.json` holds the hash, model name and date per phone, and deleting it unpairs all phones; a file that can't be read is an error (500), never an empty list. Pairing by remote can be started 5 times an hour, and `notify.py`'s `rule_new_phone` sends a push about every new phone, also in quiet hours, so nobody can catch a press unnoticed. The app sends the key only while this phone has Tailscale's own IPv6 address (`onlyOverTailscale`), because mobile operators use 100.64.0.0/10 too; the emulator is exempt. `logger.on_disconnect` drops the known state: until the next `CURRENT-STATE` the purifier counts as not connected. A command succeeds only when the purifier confirms it in `STATE-CHANGE`. Commands must not send `REQUEST-CURRENT-STATE` (it adds rows to `env.csv`; only `logger.py` does, after connecting and once a minute while the state is missing), and nothing in `control.py` may raise into `logger.on_message`, which ends the process on an exception.

**Tailscale on and off with the app** (`Tailscale.kt`, two switches in Settings → Advanced, off by default): `MainActivity.onStart` / `onStop` send Tailscale's own `CONNECT_VPN` / `DISCONNECT_VPN` broadcasts. It is turned off a minute after closing (WorkManager), and only if AirLog turned it on (`tailscaleStarted`). Not its `AutomationActivity`: that opens Tailscale over AirLog when it can't connect. `WhenNetworkConnects` refreshes the data as soon as a VPN, Wi-Fi or mobile data comes up.

**Export and import** (`collector/transfer.py`, stdlib; design in `docs/superpowers/specs/2026-12-29-history-export-import-design.md`): `GET /api/export` sends a ZIP (`airlog.json`, `env.csv`, `notes.json`), `POST /api/import` takes one from a paired phone. `api.py` checks and unpacks it, but only `logger.py` writes `env.csv`, so it does the merge, under `file_lock`. Own readings win over imported ones, and one wrong row refuses the whole file. After an import the app merges the collector's history into its copy (`HistoryStore.addOlder`), because readings that only the phone has may be the only copy.

**Schedules** (`collector/schedules.py`, a thread in `logger.py`; design in `docs/superpowers/specs/2026-12-28-schedules-design.md`): a period sets values and puts the earlier ones back at its end, unless they were changed by hand. The earlier values are in `~/airlog_schedules.json`, so a restart in the middle loses nothing; a file that can't be read is kept as `.broken`. Commands go through `Control.apply`. A period that failed is in `missed`, and `notify.py`'s `rule_schedule_missed` sends one push about it (not when the purifier was only off). The app shows them on State (`Schedules.kt`, texts in `data/Schedules.kt`) and sends the phone's next alarm (`AlarmSync.kt`), only when a schedule ends with one.

In the app (design in `docs/superpowers/specs/2026-12-28-state-controls-design.md`): `ControlModel` sends the commands and holds what State and Settings show, `data/ControlRules.kt` has the rules and texts, `StateControls.kt` the cards, `Pairing.kt` the pairing card and sheet, `PairedPhones.kt` the list. Without control the same cards show `/api/now`. `AutoOffer` on Now proposes Auto during a spike (`ongoingSpike`). Quick Tiles in `TileGroup.CONTROLS` (`data/QuickTiles.kt`) switch the purifier from Now through the same `ControlModel`; they are offered and shown only on a paired phone (`hasControls`), but stay saved. `NIGHT_MAX` (fan 4 in night mode) is the app's own rule: the purifier accepts more. Fan and oscillation commands turn the purifier on, so "Power off" cancels commands that are still waiting.

`collector/notify.py` (stdlib; imports `load_rows`/`read_battery` from `api.py`) sends ntfy push notifications with per-episode hysteresis (`~/notify_state.json`). Its config `~/notify_config.json` gets its topic from `setup.py --notify`; the location is edited there by hand; the alert limits, quiet hours and which alerts are on come from a paired phone. Run `python ~/notify.py --dry-run` on the phone to see what it would send.
