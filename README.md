# Noxo AirLog

An **Android app for Dyson air purifiers**: monitoring, controlling, scheduling and predicting maintenance of the **Dyson Purifier Humidify+Cool PH2 De-NOx (PH05)**, fed by a small always-on collector that logs the purifier over local MQTT. Current version: **[2.0](https://github.com/Macina222/noxo-airlog/releases/latest)**. Not affiliated with or endorsed by Dyson; "Dyson" is used only to say which devices it works with.

**Website:** [macina222.github.io/noxo-airlog](https://macina222.github.io/noxo-airlog/)

## Supported purifiers

| Purifier | Product type | Status |
| --- | --- | --- |
| Dyson Purifier Humidify+Cool PH2 De-NOx (PH05) | 358K | ✅ Tested |
| Dyson Purifier Humidify+Cool Formaldehyde (PH04) | 358K | Not tested yet, should work (same product type) |

**How to check your model**

- In the MyDyson app: open My products. The full name is on the card, for example "Purifier Humidify+Cool PH2 De-NOx".
  The app may not show the short code used in shops, such as PH05.
- On the purifier: the label with the serial number is on the bottom of the base, or under the filter on some older
  models. [Dyson support](https://www.dyson.com/serial-number-help) can tell you the model from that number.

You don't need to look for the product type: `setup.py` reads it from your Dyson account.

More models will come, but each one needs a short report from someone who owns it. Have a different Dyson
purifier? Run `python collector/setup.py`: it notices the unsupported model and offers to make a report
(no serial number, IP or password) that opens a prefilled
[GitHub form](https://github.com/Macina222/noxo-airlog/issues/new?template=new_purifier.yml).
You can make it later with `setup.py --report`. Details: [docs/collector-setup.md](docs/collector-setup.md#supported-purifiers).

## Android app

<p align="center">
  <img src="img/android/now.png" width="32%" alt="Now: air quality, quick tiles with a night mode switch, climate">
  <img src="img/android/outside.png" width="32%" alt="Outside: indoor vs outdoor air, 12 h forecast, airing advice">
  <img src="img/android/state.png" width="32%" alt="State: controls for the purifier and schedules">
</p>
<p align="center">
  <img src="img/android/charts.png" width="32%" alt="Charts: full history with spike markers and a date picker">
  <img src="img/android/spikes.png" width="32%" alt="Spikes with suspected cause">
  <img src="img/android/reports.png" width="32%" alt="Daily report">
</p>
<p align="center">
  <img src="img/android/widgets.png" width="97%" alt="Home screen widgets: Right now, Daily report, Purifier state, Good today">
</p>

- **Now** — overall air quality with a 6 h severity chart, user-chosen **Quick tiles** (water tank, filter, outside air, airing window, …; on a paired phone also switches for the purifier), temperature and humidity comfort, five sensors with 6 h sparklines.
- **Outside** — indoor vs outdoor air (the nearest GIOŚ station in Poland, elsewhere the CAMS model from Open-Meteo), 12 h forecast in the colours of the air quality index for your home (Polish, European or US; you can also choose one), the best time to air the flat, storm / wind / smog warnings.
- **State** — a quick look at what needs attention, **controls** for the purifier (power, fan, airflow, night mode, humidifier, oscillation, sleep timer) and maintenance predictions for the filter, water tank and deep clean. After the tank goes back in, the app asks **"Water tank filled?"** (also as a push notification), so the water-tank prediction knows about every refill.
- **Schedules** — change the purifier's settings for a while and then go back to the earlier ones: by the clock, from sunset to sunrise, or until the phone's alarm. The collector runs them, so the phone can be off. Controls and schedules need the phone paired once ([how](docs/collector-setup.md#control-from-the-app)).
- **Charts** — the full history kept on the phone (6 h – 7 days, or your own date range), touch to read values, min / avg / P95 / max, and **pollution spikes with a suspected cause** (your note, cooking, cleaning, an open window, sprays) marked as ongoing or past. Tap a spike to **Confirm** the cause or pick **Something else**; your answer is saved on the collector.
- **Reports** — day, week and month: score vs the previous period, takeaways, time in each air-quality class (Dyson, or the Polish, European or US index), routine heatmap, calendar, pollution episodes and recovery time.
- **Home screen widgets** — Right now (everything or one sensor), Purifier state, Good today and Daily report (enlarge it for the takeaways). They refresh about every 30 minutes, or at once with their refresh button.
- **Push notifications** (optional, via [ntfy](https://ntfy.sh)) from the collector: air above your limits, empty water tank, filter, storm / wind / smog warnings, the best time to air, no data from the purifier, a schedule that didn't work, the collector phone unplugged. Set up with `setup.py --notify`.
- Material 3 Expressive in your wallpaper's colours or Noxo violet, swipe between tabs, predictive back, works offline from its local copy.

The app reads the collector's REST API (`collector/api.py`) over Tailscale. **Install:** download the APK from the latest [release](https://github.com/Macina222/noxo-airlog/releases/latest) and open it on the phone (Android 12+, allow installing from that app when asked), or build it from `android/` in Android Studio. On first launch it guides you through setting up the collector ([docs/collector-setup.md](docs/collector-setup.md)).
No purifier or collector yet? Tap **Try the demo** on the first screen: every tab runs on two weeks of sample data from a real purifier, with a DEMO MODE bar and an Exit button that leaves no trace.

## Architecture

| Component | Purpose |
| --- | --- |
| `android/` | Android app (Jetpack Compose, Material 3 Expressive) reading the collector API |
| `collector/logger.py` | Local MQTT telemetry logger appending 1-minute rows to `env.csv` |
| `collector/control.py` | Purifier control and pairing of phones, inside the logger |
| `collector/schedules.py` | Schedules: settings for a period, then back to the earlier ones |
| `collector/setup.py` | One-time setup: Dyson account login, pick the purifier, its IP, notifications |
| `collector/api.py` | Lightweight REST API (`:8000`) & mobile status endpoint |
| `collector/notify.py` | Push notifications through ntfy |
| `collector/run.py` | Supervisor and autostart for Raspberry Pi / Linux / Windows / macOS |
| `collector/start.sh` | Termux supervisor script (`termux-wake-lock`, `sshd`, `logger.py`, `api.py`, `notify.py`) |

## Quick Start

### Collector Node (Android phone, Raspberry Pi, Linux / Windows / macOS computer)

Step-by-step guide for every device: **[docs/collector-setup.md](docs/collector-setup.md)** (the Android app shows
the same guide on first launch). In short, on any always-on device on the same network as your Dyson purifier:

```bash
pip install libdyson-rest paho-mqtt
python collector/setup.py      # once: Dyson account login (code by e-mail), pick the purifier, its IP
```

Then start it:

- **Raspberry Pi / Linux / Windows / macOS:** `python collector/run.py` runs the logger, the API (port 8000) and
  notifications and restarts them if they stop. `python collector/run.py --install` starts it automatically
  (systemd user service on Linux — add `sudo loginctl enable-linger $USER` to start before login;
  Task Scheduler at logon on Windows; launchd on macOS). Data goes to `~/DysonData` (`--data-dir` to change).
  Windows and macOS autostart are untested so far.
- **Android phone (Termux):** `./collector/start.sh`, with Termux:Boot for autostart. Data goes to the shared
  `DysonData` folder.

`setup.py` saves only the purifier's local credentials (`~/.dyson_local.json`); your Dyson password is not stored.
Reserve the purifier's IP address in your router. If it changes anyway: `python collector/setup.py --ip`;
to test the saved settings: `python collector/setup.py --check`.

New app version? [Update the collector](docs/collector-setup.md#update-the-collector) too; the app says when it is needed.

## License

This project is licensed under the [MIT License](LICENSE).

## Ending

Built by Macina222 x Claude. Made with <3 from Poland
