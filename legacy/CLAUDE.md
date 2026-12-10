# legacy/CLAUDE.md

The Streamlit dashboard is **not maintained** (user decision, 4 Dec 2026). Read this only when a task touches `legacy/`.

## Commands

```bash
# Legacy dashboard (desktop); the venv lives at .venv/
pip install streamlit pandas numpy plotly
cd legacy && streamlit run app.py    # legacy, unmaintained; serves on :8501; theme from legacy/.streamlit/
```

Optional: `OPENROUTER_API_KEY` (and `OPENROUTER_BASE_URL`) turn on the AI Briefing feature. The key can also be entered in the UI.

## Old sync pairs with the collector (no longer kept in sync)

- The idle deep-clean codes (`IDLE_CLSC` in api.py, `IDLE_CLSC_CODES` in app.py)
- The forecast rules: `notify.py` (`STORM_CODE`, `GUST_KMH`, `WET_PROB`, `AIRING_HOURS`, GIOŚ calibration clamp 0.5–2) mirrors `build_outdoor_outlook` / `OUTLOOK_*` in app.py
- The notification rule keys: `NOTIFY_RULES` + `notify_*` settings in app.py ↔ `DEFAULT_CONFIG["enabled"]` in notify.py

## `app.py` structure

The file is roughly 3.7k lines, ordered top to bottom as follows:

1. Constants: thresholds, `DYSON_PH2_FLOW_M3H` for the ACH estimate, OpenRouter free-model presets, inline SVG `ICONS`.
2. HTML/SVG render helpers. Most of the UI is custom HTML pushed through `render_html`, not native Streamlit widgets.
3. Cached data and network functions:
   - `load_data` is cached on the file's mtime.
   - Outdoor data comes from Open-Meteo and the Polish GIOŚ API for coordinates near Warsaw (`OUTDOOR_LAT/LON`), with `st.cache_data` TTLs.
4. Analytics:
   - Predictions: `predict_filter_life`, `predict_water_tank` (calibrated from `wacd` NONE→alert→NONE transitions, i.e. `TNKE` episodes), `predict_deep_clean` (from `cltr` plus the misting duty cycle)
   - `build_quick_summary`
   - Outdoor outlook: `fetch_outdoor_forecast` (Open-Meteo weather + CAMS PM, next 12 h) → `build_outdoor_outlook` (scales CAMS to the live GIOŚ reading, picks a daytime airing window, emits storm/gust/rain/smog-trend insights against the PM2.5 alert threshold)
   - Spike/event detection, plus user-noted events (`USER_EVENT_TYPES`, stored in `~/.config/dyson-extended/events.json`, shown as the "My notes" timeline layer). "Refilled water tank" / "Water tank ran empty" notes are merged into `predict_water_tank`'s refill/empty times (ignored within 30 min of a detected transition).
   - Monthly-report builders (calendar heatmap, routine heatmap, IJP index)
5. `dashboard()` is an `@st.fragment(run_every=60)`. Above the tabs sits an always-visible header (`app_header_html`: logo from optional `assets/logo.svg`, connection status from data age, and the one-line verdict from `build_verdict`, most urgent phrase first); it is placed via a `header_slot` container created before `st.tabs` and filled once settings are read. It has five tabs: Overview, Charts & Deep Dive, Weekly Report, Monthly Report and Settings. User settings (sparkline window, room volume, comfort ranges, healthy humidity band, alert thresholds, outdoor lat/lon, AI model/base URL) are defined in `DEFAULT_SETTINGS`, bound to `cfg_*` widget keys and persisted to `~/.config/dyson-extended/settings.json` (chmod 600, outside the repo). The OpenRouter key typed in Settings is written as `OPENROUTER_API_KEY` to the gitignored `.env` next to `app.py` (other lines preserved); an empty field falls back to the shell environment. Code reads the live values through `alert_thresholds()` / `strict_rule()` (spikes, weekly report, WHO/Strict bands; `STRICT_THRESHOLDS` only holds defaults and labels) and `hum_band()`; `OUTDOOR_LAT/LON`, `HUM_FLOOR/CEIL` are just defaults. Outdoor fetchers take `lat, lon` as arguments so the cache keys follow the location. The Settings tab is rendered first in code so other tabs see fresh values in the same run; it also runs `diagnose.py --json` as a subprocess.

UI copy is in English. Some shell-script messages and README image alt text are in Polish.
