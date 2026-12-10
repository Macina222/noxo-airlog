# Spike cause notes Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** On the selected spike in Charts, confirm the guessed cause or pick another from 9 icon rows; the note goes to the collector.

**Architecture:** Collector allowlist grows (`PHONE_EVENT_TYPES`). Kotlin: cause table (type → label, icon) in `data/Spikes.kt`, `postUserNote` in `DysonApi.kt` (generalizes `postTankAnswer`), `NotesStore.save`, buttons + `ModalBottomSheet` in `SpikesCard.kt`, state in `ChartsScreen.kt`.

**Tech Stack:** Python stdlib (collector), Kotlin + Jetpack Compose Material 3, JUnit.

**Spec:** `docs/superpowers/specs/2026-12-10-spike-cause-notes-design.md`

## Global Constraints

- Note types exactly: `cooking cleaning window spray candles smoking shower pets other`.
- Icons/labels exactly as the spec table (`Restaurant`, `CleaningServices`, `Window`, `Sanitizer`, `LocalFireDepartment`, `SmokingRooms`, `Shower`, `Pets`, `MoreHoriz`).
- Guess → type: COOKING→cooking, CLEANING→cleaning, WINDOW→window, CHEMICAL→spray.
- UI copy in English. No commits: the user commits (give the commands at the end).
- Unknown note types from elsewhere still read "Other".

## Review Focus

- Second note for the same spike at the same `t` → the later one wins (Task 2 test `laterNoteSameTimeWins`).
- Spike started > 7 days ago → no buttons (collector would refuse) (Task 2 test `notesAllowedOnlyWithinWeek`).
- Old collector (404/405/501) → "Update the collector…" message, nothing saved locally.
- Demo mode → no buttons.
- Collector unreachable → error text, row keeps its old cause.

---

### Task 1: Collector accepts spike cause notes

**Files:** Modify `collector/api.py:251`, `collector/test_api.py:168-178`, `CLAUDE.md` (the `/api/events` sentence: types now also the 9 spike causes).

- [ ] Step 1: In `test_add_phone_event_rejects`, replace the `"cooking"` bad body with `"type": "dance"`; add `test_add_phone_event_spike_cause`: `api.add_phone_event(json.dumps({"t": self.now - 60, "type": "smoking"}).encode())` returns `{"t": self.now - 60, "type": "smoking"}`.
- [ ] Step 2: `cd collector && python -m unittest test_api` → new test FAILS (ValueError).
- [ ] Step 3: `PHONE_EVENT_TYPES = {"refill", "tank_checked", "cooking", "cleaning", "window", "spray", "candles", "smoking", "shower", "pets", "other"}`; docstring of `add_phone_event` says "answer or spike note".
- [ ] Step 4: `python -m unittest discover collector` → all PASS.

### Task 2: Cause table and rules in `data/Spikes.kt`

**Files:** Modify `android/app/src/main/java/pl/mzych/noxoairlog/data/Spikes.kt`, test `android/app/src/test/java/pl/mzych/noxoairlog/SpikesTest.kt`.

**Produces:**
- `val NOTE_CAUSES: List<String>` = the 9 types in spec order; `fun noteLabel(type: String): String` (unknown → "Other").
- `fun SpikeCause.confirmType(): String?` (guess → type, NOTE/UNKNOWN → null).
- `fun canNote(e: SpikeEvent, nowT: Long): Boolean` = `e.start >= nowT - 7 * 86400 + 600` (10 min margin for the POST).
- `assignCause` picks `filter{…}.lastOrNull()` of notes sorted by `t` (stable) instead of `maxByOrNull`; `spikeTimeline` callers already pass t-sorted notes, keep a `sortedBy { it.t }` inside `assignCause` to be safe.
- Icons stay in UI code (Task 4), not in `data/`.

- [ ] Step 1: Tests: `laterNoteSameTimeWins` (notes `[UserNote(1000,"cooking"), UserNote(1000,"smoking")]` → NOTE `smoking`); `confirmTypeMapping` (CHEMICAL→"spray", COOKING→"cooking", UNKNOWN→null, NOTE→null); `noteLabels` (`noteLabel("pets")=="Animals"`, `noteLabel("xyz")=="Other"`, `NOTE_CAUSES.size==9`); `notesAllowedOnlyWithinWeek` (start = now−6 d → true, now−7 d → false); `newNoteTypeIsACause` (`UserNote(1200,"shower")` → NOTE).
- [ ] Step 2: `cd android && ./gradlew --no-daemon -q testDebugUnitTest --tests '*SpikesTest'` → FAIL (unresolved).
- [ ] Step 3: Implement; `SpikeCause.text` for NOTE = "You noted: ${noteLabel(noteType)}".
- [ ] Step 4: Same command → PASS.

### Task 3: Write path — `postUserNote` + `NotesStore.save`

**Files:** Modify `data/DysonApi.kt`, `data/NotesStore.kt`, `NowScreen.kt` (caller of `postTankAnswer`).

**Produces:** `suspend fun postUserNote(t: Long, type: String, baseUrl: String = AppSettings.collectorUrl)` (body of today's `postTankAnswer`, same errors incl. `CollectorTooOld`); `postTankAnswer(t, filled)` becomes a one-line call to it. `suspend fun NotesStore.save(context: Context, notes: List<UserNote>)` (the existing write block moved out of `refresh`, which calls it; no-op in demo mode).

- [ ] Step 1: Refactor; no behaviour change.
- [ ] Step 2: `./gradlew --no-daemon -q testDebugUnitTest` → PASS.

### Task 4: UI — buttons on the selected row + bottom sheet

**Files:** Modify `SpikesCard.kt`, `ChartsScreen.kt`.

**Consumes:** Task 2 and Task 3 interfaces.

- `SpikesCard` gets `onNote: suspend (CausedSpike, String) -> String?` (returns error text or null) and `notesEnabled: Boolean` (`!AppSettings.demoMode`).
- In `SpikeRow`, when `selected && notesEnabled && canNote(e, now)`: a row of buttons under the cause line — guessed: `FilledTonalButton("✓ Confirm")` (calls `onNote(s, confirmType)`) + `OutlinedButton("Something else")`; UNKNOWN: `OutlinedButton("Add cause")`; NOTE: `OutlinedButton("Change")`. While posting: buttons disabled. Error text in `error` colour under the buttons.
- Sheet: `ModalBottomSheet`, title "What caused this spike?", 9 `ListItem`s (leading icon + `noteLabel`), current note marked with a check; tap → close + `onNote`.
- `causeIcon` for NOTE uses the type's icon via one `noteIcon(type): ImageVector` map in `SpikesCard.kt` (unknown → `MoreHoriz`).
- `ChartsScreen`: `onNote` = `postUserNote(s.event.start, type)`; on success `notes = (notes + UserNote(s.event.start, type)).sortedBy { it.t }` and `NotesStore.save(context, notes)`; map `CollectorTooOld` → "Update the collector to add notes: copy the new collector files to it (setup guide).", other errors → "Couldn't reach the collector — try again."; `CancellationException` rethrown. Keep `pinned` pointing at the same event (match by `event.start` after the timeline recomputes).

- [ ] Step 1: Implement.
- [ ] Step 2: Build: `./gradlew --no-daemon -q assembleDebug` → BUILD OK; all unit tests PASS.
- [ ] Step 3: Emulator (Pixel_8) against a local `api.py` serving sample data: tap spike → Confirm → row turns "You noted: …" with the type icon; Change → sheet → Smoking → row updates; demo mode → no buttons. Screenshot each.

### Task 5: Docs + handoff

- [ ] ROADMAP: 3b ✅ with date; point 2 (Now recompute every 10 min) ✅.
- [ ] Give the user the `git add/commit` commands and the deploy step (`./deploy.sh`).
