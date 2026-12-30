# Manage notifications: design

Approved 30 Dec 2026.

## Intent

Choose in the app which push notifications the collector sends, and when it stays quiet, instead of editing
`~/notify_config.json` on the collector by hand. The settings are stored on the collector.

## Goals

- A **Notifications** card in Settings, below "Alert thresholds" and "Reset to defaults" and above "Control". It shows a
  summary ("11 of 13 on · Quiet 23:00–7:00") and a "Manage notifications" button. "Reset to defaults" does not touch it.
- The button opens a full screen, like "Edit Quick Tiles", headed "Shared by all paired phones."
- Quiet hours: a switch, and From / To in full hours. Turning it off keeps the hours. The screen says which alerts still
  come through (water tank, storm, collector power).
- One switch per row, in four groups:
  - Air at home: PM2.5, VOC, formaldehyde (`indoor_pm25`, `indoor_voc`, `indoor_hcho`)
  - Purifier: water tank, "Water tank filled?" question, filter, schedule didn't work (`water_tank`, `tank_question`,
    `filter`, `schedule_missed`)
  - Outside: thunderstorm, gusts, smog, good time to air (`forecast_storm`, `forecast_gusts`, `forecast_smog`,
    `forecast_airing`)
  - Collector: no data, unplugged or low battery (`collector_stale`, `collector_power`)
- "New phone paired" (`new_phone`) is listed as "Always on": a stranger's phone must not be able to silence the warning
  about itself. The API does not accept it.
- A change saves at once. If it fails, the switch goes back and the screen says why.

## States

| State | What the user sees |
|---|---|
| Phone not paired | "Pair this phone" hint, no button |
| Collector without this feature | "Update the collector" hint, no button |
| No ntfy topic on the collector | "Set up notifications", opens the guide's notification step |
| No location on the collector | Outside switches disabled, with the reason |
| No connection | Last known values, read-only |

## How it works

- `~/airlog_notifications.json` on the collector: `{"quiet": bool, "quiet_hours": [start, end], "enabled": {13 keys}}`.
  `notify.load_config` puts it over `notify_config.json`, as it does with the alert limits. Until a phone sends something,
  the settings written by hand apply, and the app shows those.
- Read: `notifications` in `/api/control`, for paired phones only, together with whether a topic and a location are set.
  The topic itself is never sent.
- Write: `POST /api/notifications`, paired phones only, the whole object checked like the limits.
- `notify.py` reads its config every round, so a change works within about 2 minutes, without a restart.
- `MIN_COLLECTOR_API` stays: an older collector only lacks this screen.

## Approaches

1. **Own file, read through `/api/control`, no copy on the phone (chosen).** Only the collector uses these settings, so there
   is one source of truth and nothing to synchronise.
2. Edit `notify_config.json` from the app: could damage the file with the ntfy topic and the hand-written entries.
3. A copy on the phone, like the alert limits: needs conflict rules. The limits have a copy because charts draw them.

## Non-goals

- PM10 and NO₂ alerts (the collector has no rules for them).
- Settings per phone: all phones listen to one ntfy topic.
- Choosing which alerts break through quiet hours, minutes in quiet hours, `notify_recovery`.
