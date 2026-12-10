# Spike causes from the phone: "Confirm" / "Something else" (v1.1)

Date: 10 Dec 2026. ROADMAP "⚠️ WAŻNE w wersji 1.1" point 3b. Reuses the write path of
`2026-12-08-tank-refill-question-design.md` (`POST /api/events`, `~/dyson_phone_events.json`).

## Why

Each spike in Charts gets a guessed cause ("Likely cooking"). The user knows the real one. Notes typed on the
phone go to the collector, so every device sees them, and the spike then says "You noted: …".

## Goals / non-goals

- Goal: confirm the guessed cause in one tap, or pick another one from a fixed list.
- Goal: every cause in the list has its own icon, in the picker and in the spike row.
- Non-goal: free-text notes (would need a new field on the collector; the list is enough, user decision).
- Non-goal: deleting notes, notes not tied to a spike, the legacy dashboard (unmaintained).

## The list (user decision)

| Icon (`Icons.Rounded.*`) | Label | Note type |
|---|---|---|
| `Restaurant` | Cooking | `cooking` |
| `CleaningServices` | Cleaning / vacuuming | `cleaning` |
| `Window` | Window opened | `window` |
| `Sanitizer` | Spray / cosmetics / chemicals | `spray` (new) |
| `LocalFireDepartment` | Candles / incense | `candles` (no candle icon in the library) |
| `SmokingRooms` | Smoking | `smoking` (new) |
| `Shower` | Showering | `shower` (new) |
| `Pets` | Animals | `pets` (new) |
| `MoreHoriz` | Other | `other` |

Guessed cause → note type for "Confirm": COOKING → `cooking`, CLEANING → `cleaning`, WINDOW → `window`,
CHEMICAL → `spray`.

## Approaches (picker for "Something else")

- **A. Bottom sheet (picked):** `ModalBottomSheet`, "What caused this spike?", 9 rows icon + label. Big touch
  targets, standard Material 3, closes with back.
- B. Chips inside the spike row: no extra screen, but 9 labelled chips take 3–4 rows and make the list jump.
- C. Dropdown menu: smallest, but small targets and looks poor next to the rest of the app.

## Design

**Where the buttons are.** Only on the selected spike row (the tap that already pins its peak on the chart),
under the cause line, so a list of 10 spikes stays calm:
- guessed cause (COOKING/CLEANING/WINDOW/CHEMICAL): `[✓ Confirm]  [Something else]`
- UNKNOWN: `[Add cause]` (opens the sheet)
- NOTE (already noted): `[Change]` (opens the sheet)

Hidden in demo mode, and for spikes that started more than 7 days ago (the collector refuses older `t`).

**Writing.** `POST /api/events {"t": <spike start>, "type": <note type>}`. `t = start` falls inside
`assignCause`'s note window (start − 30 min … lead peak). On success the note is added to Charts' `notes`
(and NotesStore's saved copy), so the row turns into "You noted: …" at once. Errors as with the tank answer:
`CollectorTooOld` → "Update the collector to …", otherwise "Couldn't reach the collector — try again"
(snackbar or text under the buttons, builder's call).

**A change wins.** Several notes in one spike's window: the latest added wins. `assignCause` takes the last
matching note of the time-sorted list (stable sort keeps file order: dashboard notes, then phone notes in the
order sent) instead of `maxByOrNull { it.t }`, so a "Change" at the same `t` replaces the earlier note.

**Spike row.** A NOTE cause shows its type's icon (not `EditNote`) and "You noted: <label>". `NOTE_LABELS` and
the icon map hold the 9 types; unknown types from elsewhere still read "Other".

**Collector.** `PHONE_EVENT_TYPES` gains `cooking cleaning window spray candles smoking shower pets other`. One
test in `collector/test_api.py`: a cause type is accepted, an unknown type refused. Deploy with `./deploy.sh`
before the release (an old collector answers `CollectorTooOld`).

## Left to the builder

Exact button styles (Material 3 Expressive, like the tank card), the error display, sheet layout details,
tests for the new `assignCause` tie rule and the cause → type mapping, a CLAUDE.md line about the new
phone event types.
