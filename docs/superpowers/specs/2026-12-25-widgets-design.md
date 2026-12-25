# Home screen widgets (1.2): design

Approved by the user on 25 December 2026, with a manual refresh button added to the first proposal.

## Why

See the air and the purifier's state without opening the app.

## What

Four widgets. Each shows the time of the last reading and a refresh button; a tap anywhere else opens the matching tab.

| Widget | Shows | Opens |
|---|---|---|
| Right now | Overall tier, the five pollutants, temperature and humidity; or one sensor, chosen when the widget is added | Now |
| State | Water tank, filter, deep clean, and the hard warnings (e.g. "Water tank is empty") | State |
| Good today | Share of today with all pollutants in Good | Reports |
| Daily report | Ring, verdict, difference from yesterday; the takeaways only in the larger size | Reports |

- **Colours** follow the app's theme and "Colours from wallpaper" settings.
- **Refresh button**: fetches at once and updates all widgets. It shows that a refresh is running. When it fails, the old values stay.
- **No connection**: the last values stay with their reading time; old readings are greyed out.
- **No collector set up**: "Set up in the app". Demo mode shows the sample data.

## Approaches

1. **One shared background job every 30 min (chosen).** One download for all widgets, with the app's own calculations. A failed run is retried once. It runs without a network too, so old readings turn grey. The open app updates the widgets too.
2. Each widget fetches for itself: up to four times the downloads, and the widgets can disagree.
3. Android's built-in widget timer: also 30 min at best, with no retry.

30 min rather than 15: the report and the predictions load the whole history, which costs battery. When only Right now is placed, the history is not loaded. Android may delay the job to save battery.

## Constraints

- Widgets look like the app's cards: same colours, icons, wavy ring and Google Sans Flex. The launcher only knows system fonts
  and plain views, so text, icons, rings and charts are drawn as tinted pictures with descriptions (`widget/WidgetArt.kt`).
- The verdict and takeaways move out of the Reports screen into shared code, so the widget and the report always agree.
- New libraries: Jetpack Glance and WorkManager.

## Not included

Outdoor/weather widget; purifier controls (1.3).

## Left to the builder

Exact sizes, spacing, the age at which a reading counts as old, and how the job stores its last result.
