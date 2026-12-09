# Water tank "filled?" question — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** After an ambiguous tank-out/in the app asks "Water tank filled?", a ntfy push leads there, the answer is stored on the collector, and the tank model uses clean refill times.

**Architecture:** One "tank event" definition (alerts < 30 min apart = one event) implemented twice: `collector/api.py` (used by `notify.py`) and `android/.../data/TankEvents.kt` (used by `Predictions.kt` and the State card). Answers go through a new `POST /api/events` into `~/dyson_phone_events.json`; `GET /api/events` merges both files.

**Tech Stack:** Python stdlib (collector), Kotlin + Jetpack Compose (app), ntfy JSON API (`click` field).

**Spec:** `docs/superpowers/specs/2026-12-08-tank-refill-question-design.md`

## Global Constraints

- Collector stays stdlib-only (runs on Termux).
- Event types: `refill` ("Yes, new full tank"), `tank_checked` ("No, just checking"); time = the tank event's end.
- Merge gap 30 min; push after the tank has been back 5 min; question / push expire 24 h after the event end.
- Events containing `TNKE` are refills without a question. Unanswered ambiguous events count as refills.
- UI copy English: card title "Water tank filled?", buttons "Yes, new full tank" / "No, just checking"; push title "Water tank back in — filled?", message "Tap to answer in Noxo AirLog.", priority 3, click `noxoairlog://state`.
- No card in demo mode. No phone-only storage of answers.
- Never `git commit` — the user commits at the end (memory rule). Work on branch `v1.1`.

## Review Focus

1. Tank pulled out again 10 min after answering → same (merged) event gets a new end; the old answer is > 30 min from the new end only if the second pull lasted long — expected: if the old answer is within 30 min of the new end, no new question. Test in Task 3 (`answerNearNewEndStillCounts`).
2. Malformed / hostile POST (non-JSON, wrong type, huge body, `t` far in future) → 400, file untouched. Tests in Task 1.
3. Collector unreachable when tapping an answer → card stays, message shown, no crash. Manual check in Task 4.
4. Push during quiet hours → sent after they end if still unanswered and < 24 h. Test in Task 2 (`test_tank_question_held_in_quiet_hours`).
5. History with no `wacd` at all (old CSV rows) → no events, no question, no crash. Test in Task 3 (`noWacdNoEvents`).

---

### Task 1: Collector — tank events + POST /api/events

**Files:**
- Modify: `collector/api.py` (near `EVENTS_FILE` ~l.246 and `Handler` ~l.496)
- Test: `collector/test_api.py` (new `class EventsTest`)

**Interfaces:**
- Produces: `TANK_MERGE_S = 30 * 60`; `tank_events(points: list[tuple[int, str]]) -> list[dict]` — `points` = (epoch s, wacd) oldest first, blank wacd skipped; returns `[{"start": int, "end": int | None, "first_empty": int | None}]` (`end` None = alert still on; `first_empty` = first `TNKE` row time). `PHONE_EVENTS_FILE = Path.home() / "dyson_phone_events.json"`; `add_phone_event(body: bytes) -> dict` raises `ValueError` on bad input; `build_events_payload()` merges both files.

- [ ] **Step 1: Write failing tests** in `EventsTest` (patch `api.EVENTS_FILE`, `api.PHONE_EVENTS_FILE` to a tempdir):
  - `test_flicker_is_one_event`: points 6 Dec 14:00 TNKE, 14:01 NONE, 14:02 TNKE, 14:16 NONE, 14:17 TNKP, 14:19 NONE, 15:00 NONE → one event, `end` = 14:19, `first_empty` = 14:00.
  - `test_events_split_after_30_min`: TNKP 10:00, NONE 10:02, TNKP 10:40, NONE 10:41 → two events, both `first_empty` None.
  - `test_ongoing_alert_has_no_end`: last point TNKP → last event `end` None.
  - `test_add_phone_event_stores_and_merges`: `add_phone_event(b'{"t": now-60, "type": "tank_checked"}')`, then `build_events_payload()["events"]` contains `{"t": now-60, "type": "tank_checked"}` plus the dashboard file's events, sorted.
  - `test_add_phone_event_rejects`: each of `b'nope'`, `{"type": "cooking"}`, `t` = now + 3600, `t` = now − 8 days, body of 2000 bytes → `ValueError`, file not created.
  - `test_phone_events_capped`: 505 adds → file holds 500, oldest dropped.
- [ ] **Step 2:** `python -m unittest discover collector` → new tests FAIL (names undefined).
- [ ] **Step 3: Implement** in `api.py`: allowlist `PHONE_EVENT_TYPES = {"refill", "tank_checked"}`; limits: body ≤ 1024 B, `now − 7 d ≤ t ≤ now + 300`; store `{"ts": iso local, "type"}` (same format as the dashboard file so `build_events_payload` parses both), atomic tmp + `replace`, keep last 500. Add `do_POST` to `Handler`: path `/api/events` reads `Content-Length` (missing/over 1024 → 400 without reading), `ValueError` → 400 `{"error": msg}`, success 200 with the stored event `{"t", "type"}`; other paths 404.
- [ ] **Step 4:** `python -m unittest discover collector` → all PASS.

### Task 2: notify.py — `tank_question` push

**Files:**
- Modify: `collector/notify.py` (`DEFAULT_CONFIG["enabled"]`, `send`, `evaluate`, `run_once`, new rule after `rule_water_tank`)
- Test: `collector/test_api.py` (`NotifyTest`)

**Interfaces:**
- Consumes: `api.tank_events`, `api.build_events_payload`, `api.TANK_MERGE_S` (import alongside `load_rows`).
- Produces: `rule_tank_question(rows: list[dict], now: datetime, cfg: dict, state: dict, answers: list[int]) -> dict | None`; `send(..., click: str | None = None)`.

- [ ] **Step 1: Write failing tests** (rows = dicts with `ts` aware datetime + `wacd`, one per minute):
  - `test_tank_question_fires_once`: TNKP 10:00–10:02, NONE from 10:03; at 10:09 → `firing` True with `click == "noxoairlog://state"`; call `on_sent()`, evaluate again at 10:12 → `firing` False.
  - `test_tank_question_waits_5_min`: same rows, now = 10:06 → `firing` False.
  - `test_tank_question_not_after_answer`: answers = [10:03 epoch] → `firing` False.
  - `test_tank_question_not_after_empty`: TNKE 10:00–10:02 then NONE → `firing` False.
  - `test_tank_question_held_in_quiet_hours`: `run_once` with quiet hours covering now, rule firing (patch `evaluate`) → no `send`; later round outside quiet hours → `send` called with `click`.
  - `test_tank_question_expires`: now = event end + 25 h → `firing` False.
- [ ] **Step 2:** run tests → FAIL.
- [ ] **Step 3: Implement.** `"tank_question": True` in `enabled`. `send` puts `body["click"] = click` when given; `run_once` passes `res.get("click")`. Rule: events from `[(int(r["ts"].timestamp()), r["wacd"].upper()) for r in rows]`; take the last event; fire when `end` set, `first_empty` None, last row wacd `NONE`, `5 min ≤ now − end < 24 h`, no answer within `TANK_MERGE_S` of `end`, and `state.get("_tank_question") != end`; `on_sent` sets `state["_tank_question"] = end`; `clear` = not firing; `recovery` None. In `evaluate`: `load_rows(max_rows=1500)` (24 h + margin; other rules only look at the tail), answers = times of `refill`/`tank_checked` events from `build_events_payload()` (errors → `[]`).
- [ ] **Step 4:** `python -m unittest discover collector` → all PASS; `python collector/notify.py --dry-run` against `~/Dyson/env.csv` (copy as `CANDIDATES` path, or run on the phone after deploy) prints no traceback.

### Task 3: Android — tank events, notes, model

**Files:**
- Create: `android/app/src/main/java/pl/mzych/noxoairlog/data/TankEvents.kt`
- Modify: `data/Predictions.kt` (`TankNotes`, `predictWaterTank`), `data/DysonApi.kt` (`fetchTankNotes`, new POST)
- Test: `android/app/src/test/java/pl/mzych/noxoairlog/TankEventsTest.kt`

**Interfaces:**
- Produces: `data class TankEvent(val start: Long, val end: Long?, val firstEmpty: Long?)`; `const val TANK_MERGE_S = 30 * 60L`; `fun tankEvents(rows: List<Reading>): List<TankEvent>` (same rules as Task 1); `fun pendingTankQuestion(rows: List<Reading>, notes: TankNotes, now: Long): TankEvent?` (last event, `end` set, `firstEmpty` null, last row wacd `NONE`, `now − end < 24 h`, no refill/check note within 30 min of end); `TankNotes(refills, empties, checks: List<Long> = emptyList())`; `suspend fun postTankAnswer(t: Long, filled: Boolean)` (POST `/api/events`, type `refill`/`tank_checked`, throws on non-200).

- [ ] **Step 1: Write failing tests** (build `Reading`s with a helper, one per minute):
  - `flickerIsOneEvent` — the 6 Dec sequence from Task 1 → one event, end 14:19, firstEmpty 14:00.
  - `noWacdNoEvents` — all `wacd = ""` → empty list, `pendingTankQuestion` null.
  - `questionForTankOutOnly` — TNKP 10:00–10:02, NONE after, now 11:00 → event returned; same with TNKE → null; now = end + 25 h → null; last row TNKP → null.
  - `answerNearNewEndStillCounts` — check note at 10:03, tank out again 10:20–10:21 (merged, end 10:22) → null (note within 30 min).
  - `checkedRefillIsNotARefill` — run `predictMaintenance` on rows with misting all day and an ambiguous event mid-day: with `checks = [end]` the water ring's `usedMist` spans the whole day (headline/how text says "No refill seen yet" or the earlier refill); without the note, it counts from the event.
  - `flickerGivesACalibratedCycle` — refill (TNKP event), 6 h misting, TNKE flicker as on 6 Dec → `how` METHOD line says "average of 1 full refill → empty cycle".
- [ ] **Step 2:** `cd android && ./gradlew testDebugUnitTest --tests '*TankEventsTest*'` → FAIL (compile).
- [ ] **Step 3: Implement.** `tankEvents` iterates `rows` with non-blank wacd, using `timeAt`. `predictWaterTank`: `autoRefills = tankEvents(rows).mapNotNull { it.end }.filter { r -> notes.checks.none { abs(it − r) <= TANK_MERGE_S } }`, `autoEmpties = events.mapNotNull { it.firstEmpty }`; rest unchanged. `fetchTankNotes` also reads `checks = times("tank_checked")`. `postTankAnswer` mirrors `getJson` (5 s / 8 s timeouts, `Content-Type: application/json`). Update the file's header comment: the Kotlin model now groups flicker and reads `tank_checked`, ahead of `legacy/app.py`.
- [ ] **Step 4:** `./gradlew testDebugUnitTest` → all PASS (incl. `PredictionsParityTest`, `QuickLookTest`).

### Task 4: Android — question card + deep link

**Files:**
- Modify: `NowScreen.kt` (`NowModel`), `StateScreen.kt`, `MainActivity.kt`, `android/app/src/main/AndroidManifest.xml`

**Interfaces:**
- Consumes: `pendingTankQuestion`, `postTankAnswer`, `fetchTankNotes` (Task 3).
- Produces: `NowModel.tankQuestion: TankEvent?` (state), `suspend fun NowModel.answerTank(filled: Boolean): Boolean` (posts, then `retry()`; false on failure).

- [ ] **Step 1:** `NowModel` computes `tankQuestion = if (AppSettings.demoMode) null else pendingTankQuestion(rows, notes, nowEpoch)` next to `maintenance`, only when `fetchTankNotes` succeeded (unknown answers → no card).
- [ ] **Step 2:** `StateScreen`: `TankQuestionCard(event, onAnswer)` above `QuickLookPill` — 💧 `Icons.Rounded.WaterDrop`, "Water tank filled?", "The tank was out HH:mm–HH:mm." (local time, `REPORT_ZONE`), two buttons; buttons disabled while posting; on failure show "Couldn't reach the collector — try again." inside the card.
- [ ] **Step 3:** Manifest: second `<intent-filter>` on `MainActivity` with `VIEW`, `DEFAULT`, `BROWSABLE`, `<data android:scheme="noxoairlog" android:host="state" />`; `launchMode="singleTop"`. `MainActivity` reads `intent.data` in `onCreate` and `onNewIntent` into a state the pager observes → `pager.slideTo(AppTab.STATE.ordinal)`.
- [ ] **Step 4: Verify on emulator-5554 only** (never the user's phone): local collector `python collector/api.py` with a test CSV ending in an ambiguous event, app pointed at it → card shows; "No, just checking" → card gone, water ring unchanged, `~/dyson_phone_events.json` has `tank_checked`; stop api.py, answer → error text, card stays. `adb -s emulator-5554 shell am start -a android.intent.action.VIEW -d noxoairlog://state` → State tab, both cold and warm. Demo mode → no card. `./gradlew lint` no new errors.

### Task 5: Docs, sync notes, deploy

**Files:**
- Modify: `CLAUDE.md` (gitignored), `docs/collector-setup.md` (~l.156), `data/Onboarding.kt` (~l.184 notify step text), `android/ROADMAP.md` (gitignored)

- [ ] **Step 1:** CLAUDE.md "Duplicated logic": tank events `api.tank_events` ↔ `data/TankEvents.kt` (30 min merge, TNKE = no question); `/api/events` POST + `~/dyson_phone_events.json` in the API paragraph; note `predict_water_tank` in Kotlin is ahead of app.py.
- [ ] **Step 2:** Notification lists in `docs/collector-setup.md` and `Onboarding.kt`: add "a question after the tank goes back in". `./gradlew testDebugUnitTest --tests '*OnboardingTest*'` PASS.
- [ ] **Step 3:** ROADMAP point 3: tank question done, spike buttons next.
- [ ] **Step 4:** Ask the user before running `./deploy.sh` (outward action on their collector phone); after deploy, `ssh xperia-collector 'python ~/notify.py --dry-run'` shows no traceback.
- [ ] **Step 5:** Give the user the `git add` / `git commit` commands; don't run them.
