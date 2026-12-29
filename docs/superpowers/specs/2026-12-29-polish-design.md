# Polish release (2.1): design and plan

**Why:** the app looks finished while everything works, but starting it without a connection, in the dark theme or with
large text makes it look like a prototype. No new features here.

**Approach:** fix what is there, screen by screen. Not chosen: a Polish version first (over a thousand texts are in the
code, and this work changes some of them), or a visual redesign (the look is already consistent).

## Decisions

1. **The last reading at once.** `data/NowCache.kt` keeps the last `/api/now` and `/api/history` answers with the
   collector's address in `last_now.json`. `NowModel` shows them until the first answer: "Updated … · connecting…". The age is
   counted again from the reading's time. Until the first answer (`live`) there is no "All good", no Auto offer, no
   "unplug the purifier" and no "Update the collector". Never saved or shown for the demo or another address.
   Controls still need the collector's own answer (`ControlModel`), so nothing old can be switched.
2. **Offline, the predictions don't wait** for a second timeout: the local history is used right away, and synced as soon as
   the collector answers.
3. **Errors say what to do** (`data/ConnectionText.kt`): phone offline, Tailscale off, collector away, or an odd answer.
   Technical details stay in Diagnose setup.
4. **Outside** counts as updated only when something was loaded, and after a failure tries again every minute, not after 30.
5. **Start screen** follows the dark theme, also the one chosen in the app (`setApplicationNightMode`).
6. **Large text:** the label column on Now grows with the font; the tab bar limits its text to 120 % and gets narrower on
   small phones, so its labels stay on one line.
7. **Notice from Author** moves from the header and the start pop-up to Settings → About, shorter.
8. **Charts:** round values and round hours on the axes (`data/ChartAxis.kt`); hour labels under the strips at their hours.
9. **Texts:** NO₂ everywhere; the maintenance cards say a date and the days left, and the numbers behind them stay in the
   opened card; "pts" instead of "pp"; no "misted 0 % (~0.0 h)".
10. **Haptics:** a tap when a command is sent, another when the purifier confirms it or it fails; ticks on the sliders.

## Tests

`NowCacheTest`, `ConnectionTextTest`, `ChartAxisTest`, `HapticsTest`, a case in `TipsModelTest`, changed texts in
`PredictionsTest` and `TankEventsTest`. On the emulator: start offline, dark start, font 150 % and 200 %, a 360 dp screen.

## Left out

Polish version, custom "Reset to default" place, TalkBack pass on a real phone.
