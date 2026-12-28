# Purifier control and pairing (1.3): design

Date: 27 December 2026 · Status: approved by the user the same day; trial done, results below

Covers the collector and the app's connection code. The screens (controls, pairing) get their own design later
(user decision). Schedules come in 1.4.

## Why

Control the purifier from AirLog, locally and without the Dyson cloud. The user's main goal is what comes next:
schedules (fixed hours, the phone's alarm, sunset to sunrise). They will use the same commands, so this part comes first.

## Goals

- Set: power, fan speed or AUTO, humidifier and target humidity or AUTO, oscillation including a chosen range or a
  fixed direction, sleep timer, night mode.
- A command counts as done only when the purifier reports the new state.
- Pairing by pressing a button on the purifier's remote. A 6-digit code is the fallback.
- Nobody can control the purifier without pairing. Reading data stays as it is today.

## Not included

- Screens and wording (separate design), schedules (1.4), filter reset, models other than PH04.
- Display brightness (user decision): `bril` accepts 1–3, but the purifier manages the display itself.
- Control outside Tailscale. The setup guide already requires Tailscale.

## Must not happen

- A second MQTT client that disconnects the logger, or a control error that stops the readings.
- A button that shows a state the purifier never confirmed.
- Raw fields passed from the network to the purifier.

## What we know

**Checked on the user's PH04 (27 December 2026):**

- Every setting in the table works over local MQTT, each confirmed by `STATE-CHANGE` in under 1 s (usually 0.3–0.5 s).
- Night mode pressed on the remote arrives as `STATE-CHANGE` with `mode-reason: PRC` (seen three times); commands sent by
  the scripts arrive as `LAPP`. Switching night mode back right after the press works. MyDyson's value was not checked.
- A value the purifier does not know gets no reply at all, so the collector must refuse it itself.
- Presets and Breeze ignore `osal`/`osau`: to change the angles, `ancp=CUST` has to go with them.
- Turning humidity AUTO back on (`haut=ON`) does not bring back the earlier `humt`; the last target stays stored.
- Extra readings land in `env.csv` when `REQUEST-CURRENT-STATE` is sent, so a command must not send one.
- The purifier left the network for over a minute between two scripts and came back by itself; the cause is not known.
  The history has 80 gaps of about 2 minutes or more, so commands must survive this (503 or 504), and schedules (1.4) must retry.
- The collector sees Tailscale clients as `100.x`.

The limits in the table (timer range, humidity steps, angles) come from other projects, mainly a driver tested on the same
model, 358K (`rtuzakli/dyson-smartthings-edge`). The ends of the fan, humidity and timer limits and the widest range were
confirmed in step 4; the 30° minimum was not tried.

| Setting | Values the API accepts | Sent to the purifier |
|---|---|---|
| `power` | `true` / `false` | `fpwr` |
| `fan` | 1–10 or `"auto"` | `fpwr=ON auto=OFF fnsp=0004` / `fpwr=ON auto=ON` |
| `night` | `true` / `false` | `nmod` |
| `humidifier` | `true` / `false` | `hume=HUMD` / `OFF` |
| `humidity` | 30–70 in steps of 5, or `"auto"` | `hume=HUMD haut=OFF humt=0050` / `hume=HUMD haut=ON` |
| `oscillation` | `"off"`, `45`, `90`, `"breeze"`, `[from, to]` | `oson=OFF` / `fpwr=ON oson=ON ancp=…`, a range adds `osal osau` with `ancp=CUST` |
| `timer` | 0 (off) or 15–540 minutes | `sltm=OFF` / `sltm=0120` |

A range has both ends within 5–355° and at least 30° apart. Equal ends mean a fixed direction. 180° and 350° are not presets
on this model; the app can offer them as ranges.

## Approaches

**Path of a command**
1. **App → `api.py` → `logger.py` → purifier (chosen).** The logger's existing connection sends it and sees the reply.
2. `api.py` connects to the purifier itself: a second connection to look after, and `api.py` would need paho.
3. The app connects to the purifier: works only at home, and the purifier's password would be on the phone.

**Pairing** (user decision: 1, with 2 as the fallback)
1. **Button on the remote.** Nothing to type, works with every collector, proves that the person is at the purifier.
2. **6-digit code.** Works without the remote, but the person must get to the collector.

**Protecting commands**
1. **A long random key, sent only over Tailscale (chosen).** Tailscale already encrypts the traffic.
2. Signing every command (the roadmap's HMAC): needed only for plain Wi-Fi, which control does not support.

## Design

### Collector

New file `collector/control.py`, standard library only: checking values, building the `STATE-SET` data, pairing, keys, and
a small HTTP server on `127.0.0.1:8001`. `logger.py` starts it and gives it a way to publish and the incoming state messages.
An exception in it is logged and answered with 500; it never ends the logger. If the port is taken, the logger logs
it and keeps saving readings without control.

`api.py` passes `/api/control` and `/api/pair` to that port. It first checks that the client's address is in
`100.64.0.0/10`, otherwise 403. When the logger does not answer: 503. The logger's server checks the key itself, so other
programs on the collector cannot skip pairing.

| Request | Answer |
|---|---|
| `GET /api/control` | `{"supported", "connected", "paired", "state"}`; `state` only with a valid key |
| `POST /api/control` with one setting, e.g. `{"night": true}` | 200 with the confirmed `state` |
| `POST /api/pair` with `{"method": "remote"}` or `{"method": "code"}` | `{"id", "expires_in"}` |
| `POST /api/pair` with `{"id"}`, and `"code"` for the code method | 200 with `{"key"}` once, 202 while waiting for the remote, 400 with the tries left for a wrong code, 410 when it expired |

The key goes in the `Authorization: Bearer …` header. A web page opened on a phone or computer cannot send it here without
the browser asking the collector first, and the collector does not allow that.

**Errors:** 400 wrong value · 401 not paired · 403 not over Tailscale · 409 another pairing is running, or the purifier is off · 429 more than 30
commands a minute · 503 purifier or logger away · 504 the purifier did not confirm within 5 s.

**Confirmation.** One command at a time, sent with QoS 0: with QoS 1 `paho` would repeat it after a reconnect, long after the
app said that it failed. After publishing, wait until every field that was sent has the wanted value in
`STATE-CHANGE` or `CURRENT-STATE`. The timer counts down, so any running value confirms it. The collector counts the minutes since the last value
itself, because it was not checked whether the purifier reports them. If the purifier already has the
wanted values, answer 200 without sending; `oson=OION` (seen in the history) counts as on; a new timer is always sent. For a model other than PH04 (`358K`), `supported` is
false and commands and pairing are refused with 400.

### Pairing

1. **Remote:** the app starts pairing; the user presses night mode on the remote within 60 s. The logger accepts only a
   change of `nmod` whose `mode-reason` is the remote's (`PRC`), so MyDyson and AirLog cannot trigger it.
   The collector then switches night mode back itself, which also shows that control works. The purifier must be on;
   if it is off, the answer is 409 with that reason. At most 5 starts an hour (429), otherwise any device on Tailscale could
   wait all day for an ordinary press. `notify.py` sends a push about every new phone.
2. **Code:** valid for 2 minutes. After 5 wrong codes, pairing by code pauses for 15 minutes; a new code gives no new tries,
   otherwise the code could be guessed by starting over and over. A Termux collector shows it as a notification
   (`termux-notification`, from the Termux:API package that the guide already installs). Every collector also keeps it in a
   private file until it is used or expires, and `python setup.py --code` prints it.

One pairing runs at a time. The app can replace its own one, to go from the remote to the code: `{"method": "code", "id"}`. Each phone gets its own key of 32 random bytes. The collector stores only the SHA-256 of
the keys, in `~/airlog_keys.json` (private file). Deleting it unpairs all phones; the guide says so. A file that can't
be read answers 500 and is not written, because an empty list would unpair the phones.

### App (no screens yet)

- `data/Control.kt`: requests for the table above and one error type per case the user can act on (pair again, turn on
  Tailscale, purifier away, not confirmed).
- The key is stored in its own preferences file, not in `settings.xml`, which is the only file in the Google backup.
- The key is sent only to a Tailscale address, and only while this phone has an address from Tailscale's own IPv6 range: mobile
  operators use `100.64.0.0/10` too. The emulator, which uses its computer's Tailscale, is exempt.
- A changed collector address keeps the key. A 401 removes it, so the app offers pairing again.
- Demo mode never sends commands.
- `/api/now` can be a minute behind, so the controls show the state from `/api/control`.

### Versions and files to keep in sync

- `API_VERSION` becomes 2 and `MIN_COLLECTOR_API` stays 1: an older collector hides control, without the pop-up.
  `CollectorVersionTest` requires equal numbers today, so it changes to "the app never needs more than `api.py` has".
- `deploy.sh` copies `control.py` too. `CLAUDE.md`, `docs/collector-setup.md` (pairing, unpairing) and `setup.py --help`
  are updated. Others get the file through `git pull`, as now.

## Order of work

1. **Trial on the purifier: done** (results above).
2. `control.py` with tests, then `logger.py`, `api.py`, `setup.py --code`: **done**.
3. `data/Control.kt` with tests: **done**, not used by any screen yet.
4. Deploy, then pair and try every setting on the real purifier: **done** (27 December 2026), from a computer over
   Tailscale, not yet from the app. Pairing by code and by remote worked, and night mode was switched back after the press.
   23 commands covering every setting, with fan 1 and 10, humidity 30 and 70, a 5–355° range, a fixed direction and a
   timer of 15 and 540 minutes, were each confirmed in 0.3–1.2 s. The slowest was going back to fan AUTO.
5. The screens: separate design, `2026-12-28-state-controls-design.md`. It adds `airflow` and
   the list of paired phones to the API.

## Tests

- `collector/test_control.py`: every setting's data, wrong values, no key, wrong key, unconfirmed command, purifier away,
  pairing by remote (also a change from the app, which must not count), code used twice, expired, five wrong tries, two pairings at once.
- `collector/test_api.py`: a non-Tailscale address gets 403; logger away gives 503.
- Android unit tests: request bodies, error mapping, the version rule.

## Calls made by Claude (check while reading)

- Night mode is the button to press, because it is easy to see and to undo.
- Times and limits: 60 s, 2 min, 5 tries, 30 commands a minute, 5 s for confirmation.
- Humidifier on/off is a separate setting from the target humidity.
- One file unpairs all phones.
- Airflow direction and a list of paired phones were left out at first; the user added both on 28 December 2026 (see
  `2026-12-28-state-controls-design.md`, which also changes the format of `~/airlog_keys.json`).
