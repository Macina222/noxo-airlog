# Purifier controls on the State tab (1.3): design

Date: 28 December 2026 · Status: approved by the user the same day

Builds on `2026-12-27-purifier-control-design.md` (collector, keys, `data/Control.kt`), which left the screens for later.

## Why

Check and change the purifier in one place, without MyDyson or the remote. Schedules (1.4) will use the same settings.

## The cards

Under "Settings" on State, the grid of small cards becomes full-width cards like those on Right now, one open at a time.

| Card | Quick control | Opened |
|---|---|---|
| Power (big pill) | power button | does not open |
| Fan speed | − / + | Auto / Manual, slider 1–10, Airflow Front / Back, air changes per hour |
| Night mode | switch | description only |
| Humidifier | − / + (5%) | Off / Auto / Manual, slider 30–70% in steps of 5 |
| Oscillation | switch | 45° / 90° / 180° / 350°, Breeze / Custom; Custom has a two-ended slider, 5–355° in steps of 10° |
| Sleep timer | "Turn off", only while it runs | slider: Off, 15, 30, 45 min, 1, 1.5, 2, 3, 4, 5, 6, 7, 8, 9 h |

- Each opened card ends with one or two sentences on what the function does.
- Sliders are Material's `Slider` and `RangeSlider` with a dot on every step.
- The pill loses its small icons, because the cards show the same things.
- Quick look, "Water tank filled?" and the filter, water and deep-clean cards stay as they are.

### Night mode limits the fan

In night mode the fan slider keeps its 1–10 scale but stops at 4. Dragging further, or + at 4, opens a note in the card:
"Night mode limits the fan to 4. Turn it off to go higher." with the button "Turn off night mode". The button only turns
night mode off; the user then picks the speed. For +, the card opens so that the note is visible.

This limit is the app's own rule: the purifier takes a higher speed in night mode when it is sent one (see "Checked on the
purifier"). So when something else has set a speed above 4 in night mode, the header shows the real speed and the slider stays
at 4. Turning night mode off can raise the speed by itself, because the purifier goes back to the one from before.

### Auto

The purifier does not report a speed or a target in Auto, so the slider is hidden. Manual, − and + leave Auto with the last
value chosen in the app; the first time that is speed 4 or 50%.

### Oscillation

45°, 90° and Breeze are the purifier's own presets. 180° and 350° are not on this model, so they are sent as the ranges
90–270° and 5–355°, and those ranges are shown as "180°" and "350°". A custom range is at least 30° wide.
The switch turns oscillation on again with the last choice.

### Airflow

New in the control API, which left it out: `{"airflow": "front"}` / `"back"`, sent as `fdir=ON` / `OFF`, and `airflow` in the
state. The user changed it 9 times in the first month, so it sits inside the fan card and not on a card of its own.
`API_VERSION` stays 2, which has not been released yet.

## Sending and confirming

- A slider sends when the finger lifts. − and + send the final value 0.6 s after the last tap. This keeps clear of the
  limit of 30 commands a minute.
- The value in the card's header changes only when the purifier confirms it. Until then the card shows that it is waiting.
- When a command fails, the control goes back to the confirmed value and the card says why.
- While the purifier is off, only the power button works. Fan and oscillation commands would turn it on by themselves.
- The state comes from `/api/control`, when State opens and with the app's 30 s refresh.

## Pairing

### The card on State

A phone that is not paired sees the cards read-only, with this card at the top of the tab:

> **Control the purifier from this phone**
> Pair it once to change the settings here. You can also do it later in Settings → Advanced.
> [Pair now] [Pair later] [Don't pair]

- **Pair now** opens the pairing sheet.
- **Pair later** hides the card until the app is started again. This is kept in memory only.
- **Don't pair** hides the card for good. Pairing is then possible only from Settings. The choice is saved in `control.xml`,
  outside the Google backup, so a new phone asks again.
- The card shows only when pairing can work: not in the other read-only cases below.
- Tapping a read-only card opens it as usual and never starts pairing.
- Pairing clears "Don't pair". A phone removed from another phone therefore sees the card again. A phone that removes itself
  is treated as "Don't pair".

### The sheet

A bottom sheet like "What's changed", opened from the card or from Settings.

1. It starts pairing by remote at once: "Press night mode on the purifier's remote, once. Night mode goes back to how it was by itself." with a 60 s countdown,
   next to a simple drawing of the remote with the night mode button marked. The app
   asks the collector every second. The collector switches night mode back by itself.
2. "No remote? Use a code" replaces it with a field for the 6-digit code and a 2-minute countdown. The text says where the
   code is: in a notification on the collector phone, or from `python setup.py --code` on any collector.
3. Success shows a check mark in a circle for a moment, then the sheet closes, and the controls appear.
4. A problem is one sentence and one button: the purifier is off, another phone is pairing, the time ran out, a wrong code
   with the tries left, too many wrong codes. With the purifier off or away, the code is still offered.

Closing the sheet stops asking. Opening it again within the time replaces this phone's own unfinished pairing.

## Paired phones

(Since 29 December 2026 the card "Control", above History and Advanced.) A card in Settings → Advanced, right under "Collector": "Paired phones · Phones that can control the purifier." Each row has the phone's
name, the pairing date and "Remove"; this phone is marked "this phone". A phone that is not paired sees only the button
"Pair this phone", because the list needs a key. The card is hidden in demo mode, with a collector from before 1.3 and with a
model that control does not support.

- "Remove" asks first: "Remove Xperia 1 VI? It won't be able to control the purifier until it's paired again."
- Any paired phone can remove any other, otherwise a lost phone could not be cut off. The removed phone gets 401 on its next
  request and can come back only by pairing again.
- Removing this phone also deletes its key from the app.
- The name is the phone's model (`Build.MODEL`), not the name set in Android, which often has a person's name in it.

**Collector.** Each entry in `~/airlog_keys.json` becomes `{"sha", "name", "paired"}`. The old format (a list of hashes) needs no
migration: it was never released and no phone is paired. Deleting the file still unpairs all phones.

| Request | Answer |
|---|---|
| `POST /api/pair` with `"method"` | also takes `"name"`: printable characters only, cut to 40; "Phone" when nothing is left |
| `GET /api/phones` | `{"phones": [{"id", "name", "paired", "this"}]}` |
| `POST /api/phones` with `{"remove": id}` | the new list; an id that is already gone is not an error |

`id` is the first 12 characters of the hash, `paired` is epoch seconds. Both requests need a valid key (401 without it), and
`api.py` passes them on only for Tailscale addresses, like `/api/control`. They work while the purifier is away.
Pairing and removing change the file under the same lock, so neither can undo the other.

## Read-only

The same cards show the values from `/api/now` without controls on a phone that is not paired, in demo mode, with a
collector from before 1.3, with a purifier model that control does not support, and while the collector or the purifier is
away.

## Approaches

1. **Cards that open, like on Right now (chosen).** Known pattern, reuses the `Pill` component, quick changes take one tap.
2. A layout like the physical remote with the purifier drawn above it: the user preferred cards.
3. A 3D model or full-screen cards: a large library and an extra animation before every change.

A drawing of the purifier was tried in Compose in several versions and shelved.

**Starting to pair** (user decision: 1)
1. **A card at the top of State with "Pair now", "Pair later" and "Don't pair".** Says up front that control exists, and can be refused.
2. The first tap on any control opens the sheet: nothing extra on the screen, but the controls look ready when they are not.

## Not included

- Renaming phones, "Remove all", and when a phone was last used (it would need a write on every command).
- The drawing, a fixed direction (the API accepts it), filter reset, display brightness, schedules (1.4).

## Checked on the purifier (28 December 2026)

Sent over MQTT from the collector; every command was confirmed in under 0.6 s, and the settings were put back afterwards.

- `fdir` works as a command in both directions, with the fan in Auto, in normal and in night mode.
- The range 90–270° is accepted as sent.
- Night mode turned on at speed 7 lowers the fan to 4, and turning it off brings 7 back.
- **Speed 7 sent in night mode is accepted**: the purifier reports 7 and night mode stays on. So 4 is where night mode puts
  the fan, not a limit that the purifier enforces. How fast the fan really turned was not measured.

## Calls made by Claude (check while reading)

- The buttons 45°, 90°, 180°, 350° and Breeze were listed from memory, not checked against the user's MyDyson.
- "Pair later" lasts until the app is started again, and removing this phone counts as "Don't pair".
- The same phone paired again after a reinstall is a second entry with the same name; the date tells them apart.
- Read-only cards leave out the sleep timer, because `/api/now` does not have it.
- First manual values (speed 4, 50%), the 0.6 s wait, the timer's steps, and turning controls off while the purifier is off.

## Tests

- The fan limit in night mode, both ways of reaching it, and a reported speed above 4; ranges shown as 180° and 350°; leaving Auto; the timer's steps.
- `collector/test_control.py` and `ControlTest`: `airflow` as a command and in the state.
- When the pairing card shows: each of the three buttons, after pairing, after removal by another phone and by this one.
- The list of phones: no key and a wrong key get 401, "this" marks the caller, a removed phone gets 401, the others keep
  working, an unknown id, names that are too long, empty or have control characters.
- `collector/test_api.py`: `/api/phones` from a non-Tailscale address gets 403.
