# Schedules (2.0): design

Date: 28 December 2026 · Status: approach approved by the user the same day ("do it, we'll correct it if needed")

Builds on `2026-12-27-purifier-control-design.md` and `2026-12-28-state-controls-design.md`. Those call schedules "1.4"; they are now
part of 2.0, which replaces 1.3.

## Why

Night mode goes on and off by hand every day: between 23:27 and 1:53 in the evening, and between 6:15 and 11:28 in the morning
(1–14 December). A schedule does it alone, also when the phone is off. The morning varies too much for a fixed hour, so a schedule
can end at the phone's alarm.

## Approaches

- **A period (chosen):** "from – to, use these settings, then go back to the earlier ones". One entry per night.
- Single commands ("at 23:30 night mode on"): more freedom, but two entries per night, and a forgotten second one leaves night mode
  on all day.
- Running on the phone: no collector change, but Android delays background work, and the phone would have to be on and connected.

## A schedule

- **Days** it starts on; it can end the next day.
- **Start:** a time or sunset. **End:** a time, sunrise or the phone's alarm.
- **Alarm:** the first alarm after the start counts when it is within 12 hours of the start, or before the fallback time. Without
  such an alarm the schedule ends at the fallback time. The alarm belongs to the phone that saved the schedule,
  and it stops counting when that phone is removed from the paired ones.
- **Settings**, each one optional: power, night mode, fan, humidifier, oscillation. "Power off" goes alone, because fan and
  oscillation commands turn the purifier on.
- Sunset and sunrise are for the home location in Settings, saved with the schedule.

## Rules

1. At the start the collector notes the current values, then sends the schedule's settings.
2. At the end it puts back each value that is still as the schedule set it. **A manual change wins:** it is not undone during the
   period or at its end. So night mode that was already on before the start stays on after the end.
3. A purifier that is off stays off, unless the schedule turns it on. The settings are applied when it is turned on.
4. A command that fails is repeated about every 30 seconds: at the start until the period ends, at the end until it works.
5. Two schedules with the same setting: the later one wins, and at its end the value from before both comes back.
6. Turning off, deleting or changing a schedule while it runs ends it first, as in 2.

## Collector

`collector/schedules.py`, a thread in `logger.py` that sends through `Control.apply`, the same path as commands from the app. All of
it is in `~/airlog_schedules.json`: schedules, alarms, and the running periods with the earlier values, so a restart loses nothing.
A file that can't be read is kept as `airlog_schedules.json.broken`.

- `GET /api/control` also has `schedules` and `alarm` (the one this phone sent) for a paired phone. An older collector does not have
  them, so the app hides the section.
- `POST /api/schedules` with one of `{"save": schedule}`, `{"delete": id}`, `{"alarm": epoch seconds or null}`; answers
  `{"schedules": [...], "alarm": ...}`. One schedule at a time, so two phones do not overwrite each other's lists. At most 20.
- Every schedule in an answer also has `active`, `next` (start and end, the running period or the next one), `note` (what it is
  waiting for, or why the last period failed) and `alarm_phone`.

`API_VERSION` stays 2, which has not been released yet.

## App

- State gets a "Schedules" section between the controls and Maintenance: one card per schedule with its times, days, settings, when
  it runs next and a switch; a tap opens the editor. "Add schedule" is below.
- The app sends the next alarm (`AlarmManager.getNextAlarmClock`, no permission) when Android says it changed and when State opens.
  Only a paired phone does it, only to the collector, and only when a schedule uses it.

## Left out

Names for schedules, airflow direction and custom oscillation ranges in them, start at the alarm, pushes about the start and the end.

Added on 29 December: `notify.py`'s `rule_schedule_missed` sends one push after a period that ended without all its settings
(`missed`), not when the purifier was just off.
