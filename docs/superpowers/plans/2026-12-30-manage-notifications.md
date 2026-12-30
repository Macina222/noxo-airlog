# Manage notifications Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Choose in the app which push notifications the collector sends, and its quiet hours.

**Architecture:** The settings live in `~/airlog_notifications.json` on the collector. `control.py` checks and writes them, `notify.py` puts them over `notify_config.json`. The app reads them in `/api/control`, writes with `POST /api/notifications`, and keeps no copy on disk.

**Tech Stack:** Python stdlib (collector), Kotlin + Jetpack Compose Material 3 (app). No new dependencies.

**Spec:** `docs/superpowers/specs/2026-12-30-manage-notifications-design.md`

## Global Constraints

- Work on branch `2.1`. Commits have no mention of Claude and no co-author line.
- `collector/` stays stdlib-only. App texts are in English and never use "Dyson" as the product name.
- `API_VERSION` stays 3 (2.0 shipped with 2, so 3 is not released yet); only its comment changes. `MIN_COLLECTOR_API` stays 1.
- The ntfy topic is never sent to the app.
- `new_phone` can't be turned off: not from the app, and no longer in `notify_config.json`.
- Two phones changing settings at the same moment: the last change wins.

## Review Focus

1. Hand-written `notify_config.json` with wrong types (`"enabled": true`, `"quiet_hours": "23-7"`): `/api/control` still answers, with defaults for that part (Task 1).
2. Damaged `airlog_notifications.json`: the hand-written settings apply and alerts keep going (Task 1).
3. Two quick taps on different switches: both are saved (Task 2).
4. Tapping a switch and leaving the screen at once: the change is still sent (Task 2).
5. Quiet hours turned off and on again: the chosen hours come back (Tasks 1 and 2).

---

### Task 1: Collector

**Files:**
- Modify: `collector/control.py`, `collector/notify.py`, `collector/api.py` (POST path list, `API_VERSION` comment)
- Test: `collector/test_control.py`, `collector/test_api.py`

**Interfaces:**
- Produces, in `/api/control` for a paired phone:
  `"notifications": {"quiet": bool, "quiet_hours": [int, int], "enabled": {13 keys: bool}, "topic_set": bool, "location_set": bool}`
- Produces: `POST /api/notifications` with `{"quiet", "quiet_hours", "enabled"}`, answer `{"notifications": <as above>}`; 401 not paired, 400 wrong body.
- `control.py`: `NOTIFICATIONS_FILE`, `NOTIFICATIONS: tuple[str, ...]`, `load_notifications() -> dict | None`, `clean_notifications(v) -> dict`, `Control.set_notifications(key, body) -> dict`
- `notify.py`: `app_settings() -> dict` (the object above)

- [ ] **Step 1: Write the failing tests**

In `ControlCase.setUp` also patch `control.NOTIFICATIONS_FILE` and `notify.CONFIG_FILE` (a `Path`) to files in `d.name`, so no test reads the real home folder. Next to `test_limits`:

```python
def test_notifications(self):
    body = {"quiet": True, "quiet_hours": [22, 6], "enabled": {**dict.fromkeys(control.NOTIFICATIONS, True), "filter": False}}
    self.assertEqual(self.call("POST", "/api/notifications", json.dumps(body))[0], 401)
    self.assertNotIn("notifications", self.call("GET", "/api/control")[1])
    auth = {"Authorization": f"Bearer {self.paired_key()}"}
    first = self.call("GET", "/api/control", **auth)[1]["notifications"]
    self.assertEqual((first["quiet"], first["quiet_hours"], first["topic_set"], first["location_set"]), (True, [23, 7], False, False))
    self.assertEqual(first["enabled"], dict.fromkeys(control.NOTIFICATIONS, True))
    status, answer = self.call("POST", "/api/notifications", json.dumps(body), **auth)
    self.assertEqual((status, answer), (200, {"notifications": {**body, "topic_set": False, "location_set": False}}))
    self.assertEqual(self.call("GET", "/api/control", **auth)[1]["notifications"], answer["notifications"])
    for wrong in ([], {}, {**body, "x": 1}, {**body, "quiet": 1}, {**body, "quiet_hours": [7, 7]}, {**body, "quiet_hours": [23, 24]},
                  {**body, "quiet_hours": [True, 7]}, {**body, "quiet_hours": [23]}, {**body, "enabled": {}},
                  {**body, "enabled": {**body["enabled"], "new_phone": False}}, {**body, "enabled": {**body["enabled"], "filter": 0}}):
        self.assertEqual(self.call("POST", "/api/notifications", json.dumps(wrong), **auth)[0], 400, wrong)

def test_notification_keys_match_the_rules(self):
    self.assertEqual({*control.NOTIFICATIONS, "new_phone"}, set(notify.DEFAULT_CONFIG["enabled"]))
```

In `ConfigTest` (patch both files as `test_limits_from_the_app_win` does):

- `test_notifications_from_the_app_win`: config `{"topic": "t", "quiet_hours": [21, 8], "enabled": {"filter": false, "new_phone": false}}`. Without the app's file, `load_config()` has `quiet_hours == [21, 8]`, `filter` False, `new_phone` True. With `{"quiet": false, "quiet_hours": [22, 6], "enabled": {all 13 True}}` it has `quiet_hours == [0, 0]` and `filter` True, and `app_settings()` has `quiet is False`, `quiet_hours == [22, 6]`, `topic_set is True`.
- `test_damaged_notifications_file_keeps_the_config`: the app's file is `{`; `load_config()["quiet_hours"] == [21, 8]`.
- `test_quiet_hours_off_by_hand`: config `quiet_hours: [0, 0]`, no app file; `app_settings()` has `quiet is False`, `quiet_hours == [23, 7]`.
- `test_wrong_types_in_config`: config `{"enabled": true, "quiet_hours": "23-7"}`; `app_settings()` equals the one for an empty config.

- [ ] **Step 2: Run them**

Run: `python -m unittest discover collector`
Expected: the new tests fail, the others pass.

- [ ] **Step 3: Implement**

- `control.py`: `NOTIFICATIONS_FILE = ~/airlog_notifications.json`. `NOTIFICATIONS` holds the 13 keys of the spec. `load_notifications` works like `load_limits`, but returns `None` for a missing or damaged file. `clean_notifications` raises `ControlError(400, "wrong notification settings")`; hours are two different ints 0–23, never bools.
- `Control.set_notifications` like `set_limits`, answering with `notify.app_settings()`. `info` adds `notifications` next to `limits`. Both import `notify` inside the function, because `notify.py` imports `control.py`. Route in `Handler.do_POST`.
- `notify.load_config`: replace a non-dict `enabled` and a `quiet_hours` that is not two ints 0–23 with the defaults. Then apply `load_notifications()`: `quiet_hours` becomes `[0, 0]` when `quiet` is false, `enabled` is updated. Last, always set `enabled["new_phone"] = True`.
- `notify.app_settings`: the hours come from the saved file; without it from the config, and equal hours there mean `quiet: False` with `[23, 7]`. `location_set` = both `lat` and `lon` are set.
- `api.py`: add `/api/notifications` to the POST list; the version 3 comment also names notification settings.

- [ ] **Step 4: Run the tests**

Run: `python -m unittest discover collector`
Expected: OK.

- [ ] **Step 5: Commit**

```bash
git add collector && git commit -m "collector: notification settings from the app"
```

### Task 2: App data and model

**Files:**
- Create: `android/app/src/main/java/pl/mzych/noxoairlog/data/Notifications.kt`
- Modify: `data/Control.kt`, `ControlModel.kt`
- Test: create `android/app/src/test/java/pl/mzych/noxoairlog/NotificationsTest.kt`; modify `ControlModelTest.kt`

**Interfaces:**
- Consumes: the JSON of Task 1.
- Produces, in `data/Notifications.kt`:

```kotlin
enum class PushGroup(val label: String) { AIR("Air at home"), PURIFIER("Purifier"), OUTSIDE("Outside"), COLLECTOR("Collector") }

enum class PushRule(val key: String, val label: String, val group: PushGroup) {
    PM25("indoor_pm25", "PM2.5 high", PushGroup.AIR),
    VOC("indoor_voc", "VOC high", PushGroup.AIR),
    HCHO("indoor_hcho", "Formaldehyde high", PushGroup.AIR),
    TANK("water_tank", "Water tank empty or out", PushGroup.PURIFIER),
    TANK_QUESTION("tank_question", "\"Water tank filled?\" question", PushGroup.PURIFIER),
    FILTER("filter", "Filter running low", PushGroup.PURIFIER),
    SCHEDULE("schedule_missed", "Schedule didn't work", PushGroup.PURIFIER),
    STORM("forecast_storm", "Thunderstorm", PushGroup.OUTSIDE),
    GUSTS("forecast_gusts", "Strong gusts", PushGroup.OUTSIDE),
    SMOG("forecast_smog", "Smog rising", PushGroup.OUTSIDE),
    AIRING("forecast_airing", "Good time to air", PushGroup.OUTSIDE),
    STALE("collector_stale", "No data from the purifier", PushGroup.COLLECTOR),
    POWER("collector_power", "Collector unplugged or low", PushGroup.COLLECTOR),
}

data class NotificationSettings(
    val quiet: Boolean, val from: Int, val to: Int, val enabled: Map<String, Boolean>,
    val topicSet: Boolean, val locationSet: Boolean,
)
internal fun parseNotifications(json: JSONObject): NotificationSettings
internal fun NotificationSettings.toJson(): JSONObject   // only quiet, quiet_hours, enabled
fun NotificationSettings.summary(): String
```

- `ControlInfo.notifications: NotificationSettings? = null`; `PurifierControl.sendNotifications(s: NotificationSettings): NotificationSettings`
- `ControlModel.notifications: NotificationSettings?` (with changes on their way applied), `ControlModel.notificationsError: String?`, `ControlModel.changeNotifications(change: (NotificationSettings) -> NotificationSettings)`

- [ ] **Step 1: Write the failing tests**

`NotificationsTest`:
- `parsesAndSendsBack`: parse → `toJson` gives the same `quiet`, `quiet_hours` and `enabled`, and neither `topic_set` nor `location_set`.
- `summary`: two rules off gives `"11 of 13 on · Quiet 23:00–7:00"`; `quiet = false` gives `"11 of 13 on · No quiet hours"`; without a location the Outside rules are left out: all on gives `"9 of 9 on · …"`.
- `rulesMatchTheCollector`: read `collector/control.py` the way `CollectorVersionTest` reads `api.py`; the quoted names in its `NOTIFICATIONS = (…)` equal `PushRule.entries.map { it.key }`.

`ControlModelTest` (the server keeps the last posted settings):
- `notificationSwitchShowsAtOnceAndIsSaved`: during the request `model.notifications` already has the new value; after `settle()` it still does and `notificationsError` is null.
- `failedNotificationChangeGoesBack`: status 500; after `settle()` the old value is back and `notificationsError == "Something went wrong on the collector."`
- `quickNotificationTapsAreBothSaved`: two `changeNotifications` calls in a row on different keys; the last body has both changes.
- `notificationsStayWhenTheCollectorIsAway`: after a failed `refresh()`, `info` is null and `notifications` keeps its value.
- `quietHoursSurviveTurningOff`: turn quiet off, then on; the last body has the same hours.
- `olderCollectorHasNoNotifications`: an answer without the field gives null.

- [ ] **Step 2: Run them**

Run: `cd android && ./gradlew testDebugUnitTest --tests '*NotificationsTest' --tests '*ControlModelTest'`
Expected: does not compile yet (unresolved names).

- [ ] **Step 3: Implement**

`ControlModel` keeps the last confirmed settings (set by every successful `refresh`, null when unpaired) and a list of changes on their way; `notifications` applies those in order. `changeNotifications` clears the error, adds the change at once, then in `scope.launch` under `oneRequest` and `NonCancellable`, as `send` does, posts the change applied to the confirmed settings. On success the answer becomes the confirmed settings. The change leaves the list either way. `NOT_PAIRED` calls `unpaired()`, other problems go through `controlMessage`.

- [ ] **Step 4: Run the tests**

Run: `cd android && ./gradlew testDebugUnitTest`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 5: Commit**

```bash
git add android && git commit -m "app: notification settings from the collector"
```

### Task 3: Card and screen

**Files:**
- Create: `android/app/src/main/java/pl/mzych/noxoairlog/NotificationsScreen.kt`
- Modify: `SettingsScreen.kt`, `MainActivity.kt`

**Interfaces:**
- Consumes: everything from Task 2; `SettingsCard`, `RefreshControls`, `Problem`, `ScreenTitle`.
- Produces: `NotificationsCard(model: ControlModel, onManage: () -> Unit, onSetUp: () -> Unit)`, `NotificationsScreen(model: ControlModel, onBack: () -> Unit, modifier: Modifier = Modifier)`; `SettingsScreen` gets `onManageNotifications: () -> Unit`.

- [ ] **Step 1: Card**

Between the "Reset to defaults" button and `ControlCard`. Icon `Icons.Rounded.Notifications`, title "Notifications", subtitle "Push notifications from your collector, in the ntfy app." First match wins:

| When | Content |
|---|---|
| Demo mode, no collector address, or an unsupported purifier that isn't paired | no card |
| `problem` is `COLLECTOR_TOO_OLD`, or paired without `notifications` | "Update the collector to manage notifications here." |
| `info.paired == false` | "Pair this phone (Control, below) to manage notifications here." |
| `topicSet == false` | Button "Set up notifications" → `onSetUp` = `onOpenGuideStep(StepId.NOTIFY)` |
| `notifications != null` | `summary()` and a button "Manage notifications" |
| Otherwise | `controlMessage(problem)`, or a `LoadingIndicator` while it is not known |

- [ ] **Step 2: Screen**

Title "Manage notifications", first line "Shared by all paired phones. Changes work within about 2 minutes." While open, `RefreshControls(model, true, 0)`. Cards in this order:

1. "Quiet hours": the switch. While on, two buttons "From 23:00" and "To 7:00", each opening a `DropdownMenu` of the full hours without the other button's hour. Text: "Water tank, storm, collector power and new phone alerts still come through."
2. One card per `PushGroup`, one `SwitchRow` per rule. Outside without a location: switches disabled, text "Needs your home's location on the collector: run python ~/setup.py --notify there." Air at home: text "Uses your alert thresholds."
3. In the Collector card, last: "New phone paired" with "Always on" instead of a switch, and "So nobody can pair unnoticed."

All controls are disabled while `model.info` is null, with `controlMessage(model.problem)` at the top. `notificationsError` shows there too. If `model.notifications` becomes null (unpaired elsewhere), the screen calls `onBack`. `SwitchRow` becomes `internal` with `enabled: Boolean = true`, which also goes to `toggleable`.

- [ ] **Step 3: Navigation**

In `MainActivity`, copy the Quick Tiles editor's pattern (saved open flag, `PredictiveBackHandler`, `AnimatedVisibility` above Settings). Back returns to Settings at the same scroll position, so Settings' own back handler must be off while this screen is open.

- [ ] **Step 4: Verify**

Run: `cd android && ./gradlew testDebugUnitTest assembleDebug`
Expected: BUILD SUCCESSFUL.

Then on the emulator, against a test collector with a temporary home folder (never the real one): change a switch and the hours, restart the app and see them kept; stop the collector and see the switches disabled; check large font, dark theme and TalkBack labels.

- [ ] **Step 5: Commit**

```bash
git add android && git commit -m "app: Manage notifications in Settings"
```

### Task 4: Docs

**Files:**
- Modify: `CLAUDE.md`, `README.md`, `docs/collector-setup.md`

- [ ] **Step 1: Update**

- `CLAUDE.md`, "Duplicated logic": `NOTIFICATIONS` / `clean_notifications` in `collector/control.py` ↔ `PushRule` in `data/Notifications.kt` ↔ `DEFAULT_CONFIG["enabled"]` in `notify.py`; the file name, that it wins over `notify_config.json`, and that `new_phone` is always on. Correct the last paragraph: quiet hours are no longer only edited by hand.
- `README.md`: the push notifications line says you choose them in Settings → Notifications.
- `docs/collector-setup.md`: quiet hours and the choice of alerts are in the app on a paired phone; `notify_config.json` counts for them only until the first change there. Location stays in `setup.py --notify`.

- [ ] **Step 2: Verify and commit**

Run: `cd android && ./gradlew testDebugUnitTest --tests '*OnboardingTest'`
Expected: BUILD SUCCESSFUL (the guide's headings still match).

```bash
git add CLAUDE.md README.md docs && git commit -m "docs: notification settings in the app"
```

Not part of this plan: `./deploy.sh` to the real collector. Ask first.
