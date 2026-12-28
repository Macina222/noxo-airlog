# State controls, pairing and paired phones: implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to
> implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** control the purifier from the State tab, pair the phone from the app, and manage the paired phones in Settings.

**Architecture:** the collector gets `airflow` and `/api/phones`. In the app, `PurifierControl` (network, key) stays as it is and
grows; `data/ControlRules.kt` holds the rules and texts without Android; `ControlModel` holds what the screens show and
sends the commands; the composables only draw it.

**Tech stack:** Python standard library on the collector; Kotlin, Compose, Material 3 1.5.0 in the app. No new dependency.

**Spec:** `docs/superpowers/specs/2026-12-28-state-controls-design.md` (screens), on top of
`docs/superpowers/specs/2026-12-27-purifier-control-design.md` (commands, keys, errors). Read both.

## Global constraints

- `API_VERSION` stays 2 and `MIN_COLLECTOR_API` stays 1.
- Nothing in `control.py` may raise into `logger.on_message`, and no command sends `REQUEST-CURRENT-STATE`.
- The key, "Don't pair" and the last choices live in `control.xml`, never in `settings.xml` (the Google backup).
- A shown value changes only after the purifier confirms it. Demo mode sends nothing.
- UI texts and code are in English. The product name never contains "Dyson".
- Commits: `git -c user.name="Maciej Zych" commit`, messages like `app: …` / `collector: …`, no other names or trailers.
  No push without the user's word.
- Collector tests: `python -m unittest discover collector`. App tests, from `android/`:
  `./gradlew testDebugUnitTest`, one class with `--tests '*ControlRulesTest'`.

## Review focus

Each line has its test in the task named.

- "Power off" right after a tap on + : the delayed fan command must not turn the purifier back on (task 4).
- Rotating the phone after "Pair later" must not bring the card back (task 6).
- A short connection loss while waiting for the remote must not end the pairing (task 6).
- − at speed 7 in night mode goes down to 4 without the "limits the fan" note; + at 7 sends nothing (task 3).
- Two phones that change the list of keys at the same time: no key is lost or comes back (task 1).

## Files

| File | Holds |
|---|---|
| `collector/control.py`, `collector/api.py` | `airflow`, named keys, `/api/phones` |
| `data/Control.kt` | `Setting.Airflow`, phones, "Don't pair", last choices |
| `data/ControlRules.kt` (new) | night limit, steps, timer, ranges, card texts, error sentences |
| `ControlModel.kt` (new) | state for the screens, sending |
| `StateControls.kt` (new) | the five cards |
| `Pairing.kt` (new) | `PairingFlow`, the card on State, the sheet |
| `PairedPhones.kt` (new) | the card in Settings |
| `PowerPill.kt`, `StateScreen.kt`, `NowScreen.kt`, `SettingsScreen.kt`, `MainActivity.kt` | changed to use them |
| `src/test/…/FakeCollector.kt` (new) | the server and preferences now inside `ControlTest` |

App paths are under `android/app/src/main/java/pl/mzych/noxoairlog/`.

---

### Task 1: Collector: airflow and the list of phones

**Files:** `collector/control.py`, `collector/api.py`, `collector/test_control.py`, `collector/test_api.py`

**Produces:** `{"airflow": "front" | "back"}` as a command and in `state` (null when not known); `"name"` in `POST /api/pair` with
`"method"`; `GET /api/phones`; `POST /api/phones` with `{"remove": id}`. In Python: `Control.phones(key) -> dict`,
`Control.remove_phone(key, body) -> dict`, both returning `{"phones": [{"id", "name", "paired", "this"}]}`.

- [ ] **Step 1: Failing tests.** In `test_control.py`:
  - add `"fdir": "ON"` to `START`, `"airflow": "front"` to the expected state in
    `test_answers_with_the_confirmed_state_in_the_form_of_the_commands`, and to `test_every_setting`
    `({"airflow": "front"}, {"fdir": "ON"})`, `({"airflow": "back"}, {"fdir": "OFF"})`; refused: `"left"`, `True`, `[]`
  - `ControlCase.paired_key(self, name="Phone")` passes `name` to `start("code", name=name)`
  - new class `PhonesTest(ControlCase)` (needs `import threading, time`):

```python
def test_list_marks_the_caller(self):
    a, b = self.paired_key("Pixel 11 Pro"), self.paired_key("Xperia 1 VI")
    phones = self.control.phones(b)["phones"]
    self.assertEqual([(p["name"], p["this"]) for p in phones], [("Pixel 11 Pro", False), ("Xperia 1 VI", True)])
    self.assertEqual(set(phones[0]), {"id", "name", "paired", "this"})
    self.assertAlmostEqual(phones[0]["paired"], time.time(), delta=5)

def test_removed_phone_is_out_and_the_others_stay(self):
    a, b = self.paired_key("A"), self.paired_key("B")
    first = self.control.phones(b)["phones"][0]["id"]
    self.assertEqual([p["name"] for p in self.control.remove_phone(b, {"remove": first})["phones"]], ["B"])
    self.fails(401, self.control.phones, a)
    self.assertTrue(self.control.paired(b))
    self.assertEqual(len(self.control.remove_phone(b, {"remove": first})["phones"]), 1)   # already gone: no error

def test_phone_can_remove_itself(self):
    a = self.paired_key()
    self.assertEqual(self.control.remove_phone(a, {"remove": self.control.phones(a)["phones"][0]["id"]}), {"phones": []})
    self.fails(401, self.control.phones, a)

def test_needs_a_key_but_not_the_purifier(self):
    a = self.paired_key()
    self.purifier.connected = False
    self.assertEqual(len(self.control.phones(a)["phones"]), 1)
    for key in ("", "wrong"):
        self.fails(401, self.control.phones, key)
        self.fails(401, self.control.remove_phone, key, {"remove": "x"})
    for body in (None, {}, {"remove": 1}, {"remove": "x", "y": 1}):
        self.fails(400, self.control.remove_phone, a, body)

def test_names_are_cleaned(self):
    for sent, shown in (("x" * 60, "x" * 40), ("a\n\u202eb", "ab"), ("  ", "Phone"), (None, "Phone"), (5, "Phone")):
        with self.subTest(sent):
            key = self.paired_key(sent)
            self.assertEqual(self.control.phones(key)["phones"][-1]["name"], shown)

def test_pairing_and_removing_at_once_lose_nothing(self):
    keys = [self.paired_key(str(i)) for i in range(5)]
    ids = [p["id"] for p in self.control.phones(keys[0])["phones"]]
    pid, code = self.start("code", name="new"), self.shown_code()
    jobs = [threading.Thread(target=self.control.remove_phone, args=(keys[0], {"remove": i})) for i in ids[1:]]
    jobs.append(threading.Thread(target=self.control.pair, args=({"id": pid, "code": code},)))
    for j in jobs: j.start()
    for j in jobs: j.join()
    self.assertEqual(sorted(p["name"] for p in self.control.phones(keys[0])["phones"]), ["0", "new"])
```

  In `test_api.py`, add `("GET", "/api/phones", None)` and `("POST", "/api/phones", "{}")` to the 403 test, and one request of
  each kind to the test that they pass unchanged.
- [ ] **Step 2:** run the collector tests. Expected: the new ones fail (`phones` missing, `airflow` refused), the rest pass.
- [ ] **Step 3: `control.py`.** `command_data` and `app_state` get `airflow`. Entries in `KEYS_FILE` become
  `{"sha": str, "name": str, "paired": int}`; `_load_keys() -> list[dict]` keeps only dicts whose `sha` and `name` are strings
  and `paired` is an int. `_start_pairing` takes the name and keeps it in `self._pairing`;
  `_clean_name(name) -> str`: printable characters, cut to 40, stripped, else `"Phone"`. The id is `sha[:12]`.
  `remove_phone` checks the key and rewrites the file inside one `with self._cond`, the lock `_finish_pairing` already holds
  while it writes. A body other than one string `remove` is 400. `Handler` serves `/api/phones` for GET and POST.
- [ ] **Step 4: `api.py`.** `do_GET` and the path list in `do_POST` pass `/api/phones` on like `/api/control`.
- [ ] **Step 5:** run the collector tests. Expected: all pass.
- [ ] **Step 6:** commit `collector: airflow and the list of paired phones`.

### Task 2: App client

**Files:** `data/Control.kt`; tests `FakeCollector.kt` (new), `ControlTest.kt`

**Consumes:** the requests from task 1.

**Produces:**

```kotlin
data class Airflow(val front: Boolean) : Setting            // in Setting; ControlState gets airflowFront: Boolean?
data class PairedPhone(val id: String, val name: String, val pairedAt: Long, val thisPhone: Boolean)
class PurifierControl internal constructor(prefs, collectorUrl, demo, private val phoneName: String)  // Build.MODEL in the app
    suspend fun startPairing(method: PairMethod): Pairing   // `replaces` goes away
    suspend fun phones(): List<PairedPhone>
    suspend fun removePhone(phone: PairedPhone): List<PairedPhone>
    var pairingDeclined: Boolean
    fun remember(before: ControlState?, sent: Setting)
    val lastFan: Int; val lastHumidity: Int; val lastOscillation: Oscillation   // 4, 50, Preset(90) when nothing is saved
```

- [ ] **Step 1:** move the server and the fake preferences from `ControlTest` into `FakeCollector` (`status`, `answer`, `duringRequest`,
  `requests`, `saved`, `prefs`, `url`, `close()`), without changing any test. Run `ControlTest`: 20 pass.
- [ ] **Step 2: Failing tests** in `ControlTest`:
  - `{"airflow":"front"}` / `"back"` as bodies; `airflow` read as true / false, and null for `{}`
  - `pairingSendsTheModelName`: body has `"name": "Pixel 11 Pro"`
  - `newPairingReplacesThisPhonesLastOne`: a second `startPairing` sends the `id` of the first (replaces `codeCanReplaceTheRemote`);
    the first one sends no `id`
  - `phonesAreRead`: `{"phones": [{"id":"a1","name":"Xperia 1 VI","paired":1798700000,"this":true}]}`
  - `removingAnotherPhoneKeepsTheKey`: sends `{"remove":"a1"}`, key stays, `pairingDeclined` stays false
  - `removingThisPhoneDropsTheKeyAndAsksNoMore`: key gone, `pairingDeclined` true; with status 503 both stay as they were
  - `pairingClearsDeclined`
  - `lastChoices`: defaults 4, 50, `Preset(90)`; after `remember(state, Fan(Fixed(6)))` → 6; `Fan(Auto)` keeps 6; turning
    oscillation off while the state says `Breeze` → `Breeze`; `Range(5, 355)` survives a new `PurifierControl` on the same preferences
- [ ] **Step 3:** run `ControlTest`. Expected: does not compile, then the new tests fail.
- [ ] **Step 4:** implement. Save each last choice as `setting.toJson().toString()` under `last_fan`, `last_humidity`,
  `last_oscillation`, and read it with `parseControlState`. The last pairing id is a preference too, so that it survives a rotation (changed after the final review).
- [ ] **Step 5:** run `ControlTest`. Expected: all pass. Commit `app: airflow, paired phones and last choices in the control client`.

### Task 3: Rules and texts

**Files:** `data/ControlRules.kt` (new), test `ControlRulesTest.kt` (new)

**Consumes:** `ControlState`, `Level`, `Oscillation`, `ControlException`, `NowData`.

**Produces:**

```kotlin
const val NIGHT_MAX = 4
val TIMER_STEPS = listOf(0, 15, 30, 45, 60, 90, 120, 180, 240, 300, 360, 420, 480, 540)
val HALF = Oscillation.Range(90, 270); val FULL = Oscillation.Range(5, 355)
data class FanChoice(val speed: Int?, val askNight: Boolean)          // speed null = send nothing
fun fanStep(shown: Level?, last: Int, delta: Int, night: Boolean): FanChoice
fun fanDrag(wanted: Int, night: Boolean): FanChoice
fun humidityStep(shown: Level?, on: Boolean, last: Int, delta: Int): Int
fun timerIndex(minutes: Int): Int                                     // the first step that is not shorter
fun customRange(from: Float, to: Float): Oscillation.Range?           // on the 10° grid from 5°; null when under 30° wide
data class CardTexts(val power: Boolean?, val fan: String, val night: String, val humidifier: String, val oscillation: String,
    val timer: String?, val airflow: String?)
fun cardTexts(s: ControlState): CardTexts
fun cardTexts(d: NowData): CardTexts                                  // timer = null: /api/now does not have it
fun controlMessage(e: ControlException): String
```

- [ ] **Step 1: Failing tests**, with these values:

| Call | Result |
|---|---|
| `fanStep(Fixed(3), 4, +1, night = true)` | 4, no note |
| `fanStep(Fixed(4), 4, +1, true)` / `(Fixed(7), 4, +1, true)` | null, note |
| `fanStep(Fixed(7), 4, -1, true)` | 4, no note |
| `fanStep(Fixed(10), 4, +1, false)` / `(Fixed(1), 4, -1, false)` | null, no note |
| `fanStep(Auto, 6, +1, false)` / `(Auto, 6, -1, true)` | 6 / 4, no note |
| `fanDrag(8, true)` / `fanDrag(8, false)` / `fanDrag(4, true)` | 4 + note / 8 / 4 |
| `humidityStep(Fixed(50), true, 60, +1)` / `(Fixed(70), true, 60, +1)` | 55 / 70 |
| `humidityStep(Auto, true, 60, +1)` / `(Fixed(50), false, 60, -1)` | 60 / 60 |
| `timerIndex(0)`, `(14)`, `(119)`, `(540)` | 0, 1, 6, 13 |
| `customRange(95f, 215f)` / `(90f, 270f)` / `(95f, 115f)` | `Range(95, 215)` / `Range(95, 275)` / null |

  Texts: fan `Auto`, `4`, `—` (also from `"0004"` and `"AUTO"` in `/api/now`); night `On`, `Off`, `—`; humidifier `Off`, `Auto`, `50%`;
  oscillation `Off`, `Breeze`, `45°`, `180°` for `HALF`, `350°` for `FULL`, `95–215°`, `Facing 150°` for equal ends, and `120°` for
  `"custom 120°"` in `/api/now`; timer `Off`, `45 min`, `1 h`, `1 h 59 min`; airflow `Front`, `Back`, null.
  In `cardTexts(d: NowData)` a night mode that was never reported is `—`.

  `controlMessage` for every `ControlProblem`:

| Problem | Text |
|---|---|
| `COLLECTOR_AWAY` | Can't reach the collector. Check that Tailscale is on. |
| `NO_TAILSCALE` | Control works only over Tailscale. Set the collector's Tailscale address in Settings. |
| `PURIFIER_AWAY` | The collector can't reach the purifier right now. |
| `NOT_CONFIRMED` | The purifier didn't confirm the change. |
| `NOT_PAIRED` | This phone is no longer paired. |
| `PAIRING_EXPIRED` | The time ran out. |
| `COLLECTOR_TOO_OLD` | Update the collector to control the purifier. |
| `DEMO` | Demo mode has no purifier to control. |
| `FAILED` | Something went wrong on the collector. |
| `CANT_PAIR_NOW`, `TOO_MANY`, `REFUSED` | the collector's own message, first letter upper case, with a full stop |

- [ ] **Step 2:** run `ControlRulesTest`, see it fail; implement; run again, all pass.
- [ ] **Step 3:** commit `app: rules and texts for the State controls`.

### Task 4: ControlModel

**Files:** `ControlModel.kt` (new), test `ControlModelTest.kt` (new, with `FakeCollector`, `runBlocking` as the scope and `stepDelayMs = 50`)

**Produces:**

```kotlin
enum class ControlKey { POWER, FAN, AIRFLOW, NIGHT, HUMIDIFIER, OSCILLATION, TIMER }
class ControlModel(val control: PurifierControl, private val scope: CoroutineScope, val stepDelayMs: Long = 600) {
    val info: ControlInfo?                       // null = not known or not reachable
    val pending: Map<ControlKey, Setting>        // sent or about to be, not confirmed yet
    val failures: Map<ControlKey, String>        // cleared by the next command on that key
    val state: ControlState?                     // info.state, only when supported, connected and paired; else read-only cards
    suspend fun refresh()
    fun send(key: ControlKey, setting: Setting, delayMs: Long = 0)
}
@Composable fun rememberControlModel(): ControlModel   // in DysonApp, next to rememberNowModel()
```

- [ ] **Step 1: Failing tests**
  - `confirmedStateReplacesTheOldOne`: `pending` holds the setting during the request, `state` changes only after the answer
  - `failureKeepsTheConfirmedValueAndSaysWhy`: 504 → old state, `failures[NIGHT]` = "The purifier didn't confirm the change."
  - `lastTapWins`: three `send(FAN, …, stepDelayMs)` in a row → one request, with the last speed
  - `powerOffDropsWhatIsWaiting`: `send(FAN, …, stepDelayMs)`, then `send(POWER, Power(false))` → only the power request
  - `humidifierOffReplacesAWaitingTarget`: the same with `HUMIDIFIER`
  - `refusedKeyMeansNotPaired`: 401 → `info.paired` false, `state` null
  - `awayMeansReadOnly`: a failed `refresh()` → `info` null; the next good one brings the controls back
  - `confirmedChoiceIsRemembered`: after `Fan(Fixed(6))`, `control.lastFan` is 6; after a 504 it is not
- [ ] **Step 2:** see them fail, then implement: one `Job` per key, a new command cancels the key's previous job;
  `Power(false)` cancels all of them. One `Mutex` around every request, also `refresh()`, so an older answer cannot
  overwrite a newer state. A cancelled command reports nothing.
- [ ] **Step 3:** all tests pass. Commit `app: model for the State controls`.

### Task 5: Cards on State

**Files:** `StateControls.kt` (new), `PowerPill.kt`, `StateScreen.kt`, `NowScreen.kt` (`Pill` becomes `internal`), `MainActivity.kt`

**Consumes:** `ControlModel`, everything from task 3, `Pill`, `SegmentedChoice`.

**Produces:** `@Composable fun ControlCards(now: NowData?, model: ControlModel, open: String?, onToggle: (String) -> Unit)`;
`StateScreen(model: NowModel, controls: ControlModel, visible: Boolean, onOpenSettings, …)`; `PowerPill(data, model)`.

- [ ] **Step 1: Refresh.** In `StateScreen`, while `visible` (`pager.currentPage == page`; the pager also keeps the neighbours
  composed), call `controls.refresh()` at once and every 30 s. Restart on `model.retryCount`, `AppSettings.collectorUrl` and
  `AppSettings.demoMode`.
- [ ] **Step 2: Power.** The pill keeps "Power" and ON / OFF and loses the badges, "Auto purify" and the code only they used. Its round
  icon is a `FilledIconToggleButton` when `model.state != null`, else the plain icon as today.
- [ ] **Step 3: Cards**, in the order Fan speed, Night mode, Humidifier, Oscillation, Sleep timer, replacing the grid, `StateItem`,
  `StateCard`, `stateItems`, `oscillationText` and `PLACEHOLDER_ITEMS`. While `/api/now` loads, the values shimmer. One card is open at
  a time together with the maintenance cards (the same `open` value). Controls as in the spec's table; layout as in the
  approved sketch: icon, label over the value, quick control on the right, arrow.
  - Values come from `cardTexts(state)`, or `cardTexts(now)` when `state` is null; then there are no controls and no timer card.
  - Waiting: the header adds "→ 6" and a small `LoadingIndicator`; the slider stays at the wanted value until the answer.
  - A failure is one line in the error colour under the header's row, visible also when the card is closed.
  - Sliders: `Slider(steps = 8)` for 1–10, `steps = 7` for 30–70, `TIMER_STEPS.size - 2` for the timer; `RangeSlider` 5–355 with
    `steps = 34`. They send in `onValueChangeFinished`; − and + use `delayMs = stepDelayMs` and count from the pending value.
  - Night note in the fan card, from `FanChoice.askNight`, with the spec's text and button; + also opens the card. It goes away when
    night mode is off, or the card closes.
  - In night mode the slider never stands above 4, even when the header says 7. A drag sends nothing when the speed stays the same.
  - "Manual" sends `lastFan` (at most 4 in night mode) or `lastHumidity`; the oscillation switch turns on `lastOscillation`.
  - Custom shows the slider at the current range, else 95–265°, and sends only when a thumb is released.
  - While the state says power off, every control but the power button is disabled.
  - The fan card has `estimateAch` when the room's volume is known, in read-only mode also "Airflow: Front". The humidifier card has
    "Target 45% · misting now" / "not misting now" from `/api/now`, because the old grid showed it.
  - − and + have the descriptions "Slower" / "Faster" and "Lower target" / "Higher target"; switches and sliders carry the card's name.
- [ ] **Step 4: Descriptions**, exactly:
  - Fan speed: Higher speeds clean the air faster, but are louder. In Auto the purifier picks the speed from the air quality. Front
    is a cooling jet, Back spreads the air without a draught.
  - Night mode: Runs quieter and dims the display. The fan stays at 4 or below.
  - Humidifier: Adds moisture until the room reaches the target. In Auto the purifier picks the target.
  - Oscillation: Turns the purifier from side to side. Breeze changes the airflow like a natural breeze.
  - Sleep timer: The purifier turns itself off when the time is up.
- [ ] **Step 5:** all unit tests and `./gradlew assembleDebug` pass.
- [ ] **Step 6: Look at it** on the emulator, light and dark, against a pretend collector (the real `control.py` with a fake purifier,
  never the real one): each card open, night note both ways, a failure, power off, demo mode, font size 200%.
- [ ] **Step 7:** commit `app: controls on the State tab`.

### Task 6: Pairing

**Files:** `Pairing.kt` (new), `ControlModel.kt`, `StateScreen.kt`, `MainActivity.kt`; tests `PairingTest.kt` (new), `ControlModelTest.kt`

**Produces:**

```kotlin
sealed interface PairStep {
    data object Starting : PairStep
    data class Waiting(val method: PairMethod, val endsAt: Long, val problem: String? = null) : PairStep   // endsAt: epoch ms
    data class Failed(val method: PairMethod, val message: String, val useRemote: Boolean) : PairStep
    data object Paired : PairStep
}
class PairingFlow(private val control: PurifierControl, private val pollMs: Long = 1_000) {
    val step: PairStep
    suspend fun start(method: PairMethod)   // for REMOTE also polls until it ends
    suspend fun enter(code: String)
}
// in ControlModel
val showPairCard: Boolean      // supported, connected, not paired, not declined, not "later"
fun pairLater(); fun declinePairing(); suspend fun paired()   // paired(): clears both and refreshes
@Composable fun PairCard(model: ControlModel, onPair: () -> Unit)
@Composable fun PairSheet(model: ControlModel, onClose: () -> Unit)
```

- [ ] **Step 1: Failing tests**
  - `PairingTest`: 202 then 200 → `Paired`; a lost connection between two polls → still `Waiting`, then `Paired`; 410 → `Failed` "The time
    ran out."; 409 → `Failed` with the collector's sentence; wrong code → `Waiting` with `problem` "Wrong code, tries left: 3."; 429 →
    `Failed` with `useRemote`; nothing polls after the coroutine is cancelled
  - `ControlModelTest`: the card shows for `{"supported": true, "connected": true, "paired": false}` and not when any of these is
    different, after a failed refresh, or in demo mode; `pairLater()` hides it also in a new `ControlModel` (rotation makes one) and
    writes nothing to the preferences; `declinePairing()` hides it and is saved; after a 401 on a paired phone it shows again
- [ ] **Step 2:** see them fail, then implement. "Later" is a variable of the process (`companion object`, reset in the test's
  `@After`). While polling, only `COLLECTOR_AWAY` is ignored, until `endsAt`.
- [ ] **Step 3: UI.** The card sits right under `DataAgeHeader`, with the title "Control the purifier from this phone", the text "Pair it once to
  change the settings here. You can also do it later in Settings → Advanced." and the buttons "Pair now" (filled), "Pair later",
  "Don't pair" in a `FlowRow`. The sheet follows `WhatsChangedSheet`:
  - Remote: "Press night mode on the purifier's remote, once." with the seconds left, and the text button "No remote? Use a code".
  - Code: a 6-digit number field that sends by itself at the sixth digit, and "The code is in a notification on the collector phone.
    On any collector, `python setup.py --code` shows it."
  - Failed: the message and one button, "Try again", or "Use the remote" with `useRemote`. "No remote? Use a code" stays for the remote.
  - Paired: `model.paired()`, then the sheet closes.
- [ ] **Step 4:** all unit tests pass. On the emulator with the pretend collector: pair both ways, wrong code, purifier off, close and
  reopen the sheet, all three buttons, rotation, font size 200%.
- [ ] **Step 5:** commit `app: pairing from the State tab`.

### Task 7: Paired phones in Settings

**Files:** `PairedPhones.kt` (new), `SettingsScreen.kt` (`SettingsCard` becomes `internal`; the card goes between `CollectorSection` and
`DiagnoseSection`), `MainActivity.kt` (passes the `ControlModel`), `ControlModel.kt`; test `ControlModelTest.kt`

**Consumes:** `phones()`, `removePhone()`, `PairSheet`, `controlMessage`.

**Produces:** in `ControlModel`: `val phones: List<PairedPhone>?`, `suspend fun loadPhones(): String?` and
`suspend fun remove(phone: PairedPhone): String?`, both returning the problem to show or null;
`@Composable fun PairedPhonesCard(model: ControlModel)`.

- [ ] **Step 1: Failing tests:** `removingAnotherPhoneUpdatesTheList`; `removingThisPhoneEndsControl` (`info.paired` false, `phones` null,
  `showPairCard` false); `failedRemovalKeepsTheList` with 503; `listAfterRemovalByAnotherPhone` with 401 → `info.paired` false.
- [ ] **Step 2:** see them fail, implement, all pass.
- [ ] **Step 3: UI.** Title "Paired phones", subtitle "Phones that can control the purifier.". It refreshes when it appears.
  - Rows: name, " · this phone", "Paired 28 Dec 2026", button "Remove", described as "Remove <name>".
  - An `AlertDialog` asks "Remove <name>?" / "It won't be able to control the purifier until it's paired again." with "Remove" and "Cancel".
  - Not paired: only "Pair this phone", which opens `PairSheet`.
  - Hidden in demo mode, without a collector address, for `COLLECTOR_TOO_OLD` and for `supported = false`. Any other problem is shown
    as its sentence from `controlMessage`.
- [ ] **Step 4:** unit tests and `assembleDebug` pass; look at it on the emulator with 0, 1 and 3 phones.
- [ ] **Step 5:** commit `app: paired phones in Settings`.

### Task 8: Docs and the real purifier

**Files:** `CLAUDE.md`, `docs/collector-setup.md`, `android/ROADMAP.md`, both specs

- [ ] **Step 1: Docs.** `collector-setup.md` gets `## Control from the app` before `## Update the collector` (pairing by remote and by code,
  the list in Settings → Advanced, deleting `~/airlog_keys.json` unpairs all; the older design promised this section and it is
  missing). `CLAUDE.md`: `/api/phones`, `airflow`, the new files, and `NIGHT_MAX` as the app's own rule. Roadmap: 1.3 as it is now.
- [ ] **Step 2: Everything once more:** collector tests, all app tests, `./gradlew assembleRelease`.
- [ ] **Step 3: Ask the user** before deploying to the collector phone and before installing the app on their device. Back up the
  collector's files first, as in `~/before-1.3`.
- [ ] **Step 4: On the PH04, from the app:** pair by remote and by code, each card once, night mode limit, pull-to-refresh, unpair from
  a second phone or the emulator. Put the settings back. Check that `env.csv` still gets one row a minute.
- [ ] **Step 5:** write the results into the spec and commit `docs: State controls on the real purifier`.
