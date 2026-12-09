# Water tank: "Water tank filled?" question + better tank model (v1.1)

Date: 8 Dec 2026. Part of ROADMAP "⚠️ WAŻNE w wersji 1.1" point 3 (phone notes); the spike
"Confirm suspicion / Something else" buttons are a separate design that reuses the write path built here.

## Why

The water-tank prediction treats every "tank alert cleared" as a refill. Taking the tank out just to look
resets it to 100 %, and the purifier's alerts flicker: on 6 Dec 2026 one real refill (14:01–14:19) produced
empty → OK → empty → OK → out → OK, i.e. three "refills", and the only refill → empty cycle was 1 minute long.
So after 10 days the model still has no calibrated cycle and runs on the assumed 24 h of misting per tank.
The model already averages full refill → empty cycles; it needs clean refill times to average.

The user answers the ambiguous case themselves: after the tank goes back in, the app asks
**"Water tank filled?"** → **"Yes, new full tank"** / **"No, just checking"**, and a push notification
brings them to the question.

## Goals

- Every tank-out/in that might or might not be a refill gets one question (in the app and as a push).
- The answer reaches the collector, so every device and the prediction see it.
- Flickering alerts count as one event.
- The tank prediction calibrates from real cycles (average of full refill → empty cycles, as today).

## Non-goals

- Spike notes ("Confirm suspicion / Something else"): next design, same `POST /api/events`.
- Native Android notifications (ROADMAP: far future). Push goes only through the existing ntfy setup.
- Changing the legacy dashboard.
- Asking how much water was added (a top-up makes the tank full: "Yes").

## Anti-goals

- Asking more than once per tank event, or asking when the answer is obvious.
- Losing an answer (e.g. overwritten by another writer).
- Sending the collector's address through the public ntfy.sh server.

## Approaches (user picked A)

- **A. ntfy push from the collector; tapping opens the app on the question.** Reuses notify.py; works with
  the app closed; no collector address in the public message. One extra tap. ← chosen
- B. ntfy push with Yes/No action buttons POSTing straight to the collector: the collector's Tailscale
  address would go through ntfy.sh, the collector doesn't easily know its own address, and a tap fails
  silently when the phone is off the tailnet.
- C. Native Android notifications from the app: background polling (≥15 min on Android), battery,
  notification permission, much more code; deferred in ROADMAP.

## Decided by the user

- Unanswered = counted as a refill.
- Push notification whenever there is a tank decision to make, i.e. after the tank goes back in.
- Approach A.

## Design

### Tank event (shared definition, app and notify.py)

- An *alert* is `wacd != NONE` (`TNKE` empty or `TNKP` out; `effective_wacd` already folds faults in).
- Alerts separated by less than **30 min** of `NONE` are one **tank event**. Its *end* = the last
  alert → `NONE` transition; its *start* = the first alert.
- A tank event that contained `TNKE` (the tank was empty) ends in a refill without asking: putting water
  back is the only way the empty warning clears for good. *(My call: the only ambiguous case is a tank
  taken out while not empty; asking after an empty tank would be noise. Correct me if you want it asked too.)*
- A tank event with only `TNKP` is **ambiguous** → question.

### Notes on the collector

- New `POST /api/events` in `api.py`, JSON body `{"t": <epoch s>, "type": "refill" | "tank_checked"}`.
  Validation (trust boundary, no auth beyond Tailscale like the GETs): type from that allowlist, `t` within
  7 days of now and not in the future (+5 min slack), body ≤ 1 KB. 400 on bad input, 200 + the stored event.
- Stored in a **separate file `~/dyson_phone_events.json`** (same `[{"ts": iso, "type"}]` format), written
  atomically (tmp + rename), last 500 kept. *(My call: the legacy dashboard's `push_user_events` overwrites
  `~/dyson_events.json` whole, so phone answers there could be wiped.)*
- `GET /api/events` returns both files merged and sorted.
- "Yes, new full tank" → `refill` at the event's end time (the existing dashboard note type).
  "No, just checking" → `tank_checked` at the event's end time.

### Tank model (`Predictions.kt` `predictWaterTank`)

- Auto refills = ends of tank events (flicker merged, one per event), not every alert clearing.
- Auto empties = first `TNKE` of each tank event (unchanged meaning, merged).
- A `tank_checked` note within 30 min of an auto refill removes that refill (the counter keeps running).
- `refill` notes keep working as today (merged within 30 min).
- Unanswered ambiguous events count as refills (user decision), i.e. no change until "No" is answered.
- Calibration unchanged: average misting hours of full refill → empty cycles ≥ 4 h; 24 h baseline until one
  exists. With clean refills, the 6 Dec data gives cycles that actually count.
- "How it works" lines mention answered checks where relevant.
- `TankNotes` gains `checks: List<Long>`; `fetchTankNotes` reads type `tank_checked`.
- **Parity:** `legacy/app.py` is unmaintained, so `PredictionsParityTest` will differ for flickering data;
  document that the Kotlin model is now ahead of the dashboard.

### The question in the app (State tab)

- A card at the top of State (above the Quick look pill), shown when the latest tank event is ambiguous,
  ended less than 24 h ago, the tank is in right now (`wacd == NONE`), and there is no `refill` /
  `tank_checked` note within 30 min of its end. After 24 h it disappears and stays counted as a refill.

```
┌──────────────────────────────────────────────┐
│ 💧 Water tank filled?                         │
│ The tank was out 14:17–14:19.                │
│ [ Yes, new full tank ]  [ No, just checking ]│
└──────────────────────────────────────────────┘
```

- Tapping posts the note, refreshes notes and the prediction, hides the card. If the collector can't be
  reached: the card stays and a short message says so (nothing stored on the phone only).
- Not shown in demo mode (nothing to post to).

### Push (notify.py)

- New rule `tank_question` in `DEFAULT_CONFIG["enabled"]` (on by default), using the same tank-event
  definition on the recent rows.
- Fires once per ambiguous tank event, when the tank has been back in for **5 min** (absorbs flicker) and
  no answer note exists. Title "Water tank back in — filled?", message "Tap to answer in Noxo AirLog.",
  priority 3, ntfy `click` = `noxoairlog://state`.
- Quiet hours: held like other rules and sent after they end if still unanswered and < 24 h old.
- One push per event: state keyed by the event's end time in `~/notify_state.json`.

### Opening the app from the push

- `MainActivity` gets an intent filter for `noxoairlog://state`; opening it (cold start or `onNewIntent`)
  selects the State tab. No other deep links.

## Tests

- Collector (`python -m unittest discover collector`): POST validation and storage (bad type, bad time,
  oversize, merge in GET), `tank_question` firing once, after 5 min, not after an answer, not for a `TNKE` event.
- Android: tank-event grouping and model (6 Dec flicker → one refill; `tank_checked` removes a refill;
  `TNKE` event not ambiguous), question visibility rules.

## Docs / sync

- CLAUDE.md "Duplicated logic": tank-event definition in `notify.py` ↔ `Predictions.kt`.
- `docs/collector-setup.md` / onboarding notify text: mention the tank question push if notifications are listed.
- `deploy.sh` to the phone after the collector changes (api.py, notify.py).

## Left to the builder

Card styling within the State tab's existing look; wording of the "How it works" lines; how the
deep-link tab selection plugs into the current navigation.
