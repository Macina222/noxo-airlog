# Setting up the collector

The **collector** is a small always-on device at home. Every minute it reads your Dyson purifier over your
home Wi-Fi, keeps the history, and serves it to the Noxo AirLog app. The app walks you through the same
steps (first launch, or **Set up collector**); this page is the long version.

## Supported purifiers

| Purifier | Product type |
| --- | --- |
| Dyson Purifier Humidify+Cool Formaldehyde (PH04) | 358K |

More are coming: every new model needs a short report from someone who owns it. **Not on the list?** Go
through the steps below up to [Connect your purifier](#connect-your-purifier). `setup.py` sees that your
model isn't supported yet and offers to make a report (no serial number, IP or password). It opens a
GitHub form with the report filled in (a free GitHub account is needed). You can make it again later with
`setup.py --report`.

## Choose the collector device

- **Android phone** — an old phone that stays at home, plugged in (runs in Termux).
- **Raspberry Pi** — any model with Wi-Fi or Ethernet, running Raspberry Pi OS.
- **Computer** — a computer that stays on: **Windows**, **macOS** or **Linux** (the app asks which).

## What you need

- Your purifier on your home Wi-Fi and set up in the **MyDyson** app.
- **Tailscale** (free) on the collector and on the phone with Noxo AirLog, signed in to the same account.
  It lets the app reach the collector from anywhere, over an encrypted connection.
- On a phone: **Termux**, **Termux:API** and **Termux:Boot** from [F-Droid](https://f-droid.org)
  (the Google Play versions are outdated).
- On Linux: Python 3 and git (e.g. `sudo apt install python3-venv git`).
- On macOS: Apple's command line tools (`xcode-select --install`, brings Python 3 and git).
- On Windows: Python 3 from [python.org](https://www.python.org) (tick **Add python.exe to PATH**) and
  [Git for Windows](https://git-scm.com).

## Install: Android phone

Open Termux and type, one line at a time (allow storage access when asked):

```bash
pkg install python python-cryptography termux-api git
termux-setup-storage
git clone https://github.com/Macina222/noxo-airlog
pip install libdyson-rest paho-mqtt
```

## Install: Raspberry Pi

In a terminal on the Pi (or over SSH):

```bash
git clone https://github.com/Macina222/noxo-airlog
python3 -m venv ~/dyson-venv
~/dyson-venv/bin/pip install libdyson-rest paho-mqtt
```

Raspberry Pi OS doesn't allow installing Python packages system-wide, so they go into their own folder
(`~/dyson-venv`). Use `~/dyson-venv/bin/python` instead of `python` in the next steps.

## Install: Computer

**Linux / macOS** — in a terminal (the libraries go into their own folder, so they don't clash with the system's Python;
on macOS run `xcode-select --install` first if you don't have the command line tools):

```bash
git clone https://github.com/Macina222/noxo-airlog
python3 -m venv ~/dyson-venv
~/dyson-venv/bin/pip install libdyson-rest paho-mqtt
```

Use `~/dyson-venv/bin/python` instead of `python` in the next steps.

**Windows** — in PowerShell:

```powershell
git clone https://github.com/Macina222/noxo-airlog
py -m pip install libdyson-rest paho-mqtt
```

Use `py` instead of `python` in the next steps. No git? Use **Code → Download ZIP** on GitHub and unpack it in your home folder.

## Connect your purifier

```bash
cd ~/noxo-airlog/collector
python setup.py              # Pi / Linux / macOS: ~/dyson-venv/bin/python setup.py · Windows: py setup.py
```

It asks for your country, Dyson e-mail and password, the code Dyson e-mails you, which purifier to use, and
its IP address (find it in your router's list of devices, or in the MyDyson app's device information). Then it checks that the purifier answers.

> **Your data stays home.** Your Dyson password is sent only to Dyson, once, to fetch your purifier's local
> key — it is never saved. After that the collector talks to the purifier only on your home network. There is
> no Noxo AirLog server: readings go from your collector straight to your phone.

Later (in `~/noxo-airlog/collector`, with the same python as above): `setup.py --ip` changes only the purifier's IP,
`setup.py --check` tests the saved settings, `setup.py --report` makes the report for an unsupported model
(see [Supported purifiers](#supported-purifiers)).

## Reserve the purifier's IP

The collector finds the purifier by its IP address, so it must not change. Open your router's settings
(often `192.168.0.1` or `192.168.1.1`), find **DHCP** / **LAN**, and add an **address reservation** (static lease)
for the purifier. If the address changes anyway, run `setup.py --ip` on the collector (see above).

## Start automatically

**Raspberry Pi**

```bash
cd ~/noxo-airlog/collector
~/dyson-venv/bin/python run.py --install
sudo loginctl enable-linger $USER
```

**Linux**

```bash
cd ~/noxo-airlog/collector
~/dyson-venv/bin/python run.py --install
sudo loginctl enable-linger $USER
```

**macOS**

```bash
cd ~/noxo-airlog/collector
~/dyson-venv/bin/python run.py --install
```

**Windows** (PowerShell)

```powershell
cd ~/noxo-airlog/collector
py run.py --install
```

On macOS and Windows it starts when you log in: turn on automatic login and turn off sleep. Without autostart:
`run.py` without `--install` runs it in the terminal window (Ctrl+C stops it). Data and logs go to `~/DysonData`.

**Android phone**

```bash
cd ~/noxo-airlog/collector
bash start.sh
mkdir -p ~/.termux/boot
ln -sf ~/noxo-airlog/collector/start.sh ~/.termux/boot/start-dyson.sh
```

Open the Termux:Boot app once, turn off battery optimisation for Termux in Android settings, and keep the phone
charging.

## Notifications

*Optional.* The collector can send notifications to your phone, even when the app is closed: water tank empty,
"Water tank back in — filled?" after you put the tank back (tap it to answer in the app), pollution episodes, a new phone that can control the purifier, a schedule that didn't work, a good time to air the flat (quiet at night). Install the free **ntfy** app (F-Droid or
Google Play), then on the collector:

```bash
cd ~/noxo-airlog/collector
python setup.py --notify     # Pi / Linux / macOS: ~/dyson-venv/bin/python · Windows: py
```

It prints a private topic name (like `noxo-airlog-k7f3q9x2`): in ntfy tap **+** and subscribe to it. A test
notification follows. (`setup.py` also offers this at the end of the first setup.)

Notifications go through the public ntfy.sh server under your random topic name — only someone who knows the
name can read them. Their text includes readings such as "PM2.5 41 µg/m³". Weather alerts (storm, gusts, rain, smog,
good time to air) need your home's latitude and longitude, which `setup.py --notify` asks for; it can be
changed in `~/notify_config.json`. Which notifications you get and the quiet hours are in **Settings → Notifications** on a
[paired phone](#control-from-the-app), the same for all phones; `notify_config.json` counts for them only until the first
change there. "New phone paired" is always on. The limits for PM2.5, VOC and HCHO are the ones from
**Settings → Alert thresholds** on a [paired phone](#control-from-the-app); limits in `notify_config.json` count only until a paired
phone has sent its own.

**In Poland** the smog and airing alerts can be corrected with a real measurement from the nearest GIOŚ station.
Without it they use the forecast model alone. To set it up:

1. List the stations in your town (put its name instead of `Kraków`; run it in Termux or a Linux / macOS terminal —
   a browser gets an error from this address) and note the `Identyfikator stacji`:

   ```bash
   curl -sH "Accept: application/ld+json" "https://api.gios.gov.pl/pjp-api/v1/rest/station/findAll?size=1000" | tr '{' '\n' | grep "Kraków"
   ```
2. Find the station's PM2.5 sensor (that number instead of `530`) and note the `Identyfikator stanowiska`. Nothing
   printed means the station doesn't measure PM2.5: try the next nearest.

   ```bash
   curl -sH "Accept: application/ld+json" "https://api.gios.gov.pl/pjp-api/v1/rest/station/sensors/530" | tr '{' '\n' | grep "PM2.5"
   ```
3. Put the sensor number in `~/notify_config.json`, with a comma after the line before it. You can list
   several, nearest first: the next one is used when a station has no fresh reading.

```json
"gios_pm25_sensors": [3585]
```

No restart needed. If notifications stop after an edit, `notify.log` names the line with the mistake.

## Home location

*Optional, in the app.* The Outside tab shows outdoor air and weather (and the best time to air the flat) for your
home. In the guide or in **Settings → Home location**, tap **Use my current location** while you're at home, or
search for your town. Only approximate coordinates go to Open-Meteo (weather and air quality), and only the town
name you type goes to its search. GIOŚ (the Polish air-quality network) sees only which stations the app asks for. Until you set it, Warsaw is used.

## Connect the app

In the Tailscale app on your phone, tap the collector and copy its address (`100.x.y.z`, or a name ending in
`.ts.net`). In Noxo AirLog paste it in the last step of the guide (or **Settings → Advanced → Collector**) and
tap **Test connection**. `http://` and port `8000` are added for you.

Don't want Tailscale on all the time? **Settings → Advanced → Tailscale** can turn it on when AirLog opens, and off again a
minute after you leave. While it is off, widgets don't update and schedules don't get a changed alarm.

Not connecting? Check that Tailscale is on, on both devices, and that the collector is running
(`systemctl --user status dyson-collector` on Linux, the `logs` folder in `~/DysonData`, or `~/logger.log` on a phone).

## Control from the app

*Optional.* The **State** tab can change the purifier's settings: power, fan, airflow, night mode, humidifier,
oscillation and sleep timer. Each phone has to be paired once, and it works only over Tailscale. Reading the data
needs no pairing.

A paired phone can also make **schedules** on State: from a time or sunset until a time, sunrise or that phone's next alarm.
The collector runs them in its own time zone, so the phone can be off. At the end the purifier goes back to its earlier
settings, except for what you changed yourself in the meantime. The schedules are in `~/airlog_schedules.json`.

Tap **Pair now** on State (or **Settings → Control → Pair this phone**), then:

- **With the purifier's remote:** press night mode once within a minute. Night mode goes back to how it was by itself.
  After 5 tries in an hour only the code works.
- **Without it:** tap **No remote? Use a code** and type the 6-digit code. A collector phone shows it as a notification.
  On any collector you can also print it:

```bash
cd ~/noxo-airlog/collector
python setup.py --code       # Pi / Linux / macOS: ~/dyson-venv/bin/python · Windows: py
```

**Settings → Control** lists the phones by model, and any of them can remove any other, for example a lost
one. To unpair all phones at once, delete `~/airlog_keys.json` on the collector.

## Move to another collector

Your readings and notes can move to another collector, for example from an old phone to a Raspberry Pi. Both need the collector
version from AirLog 2.1 or newer ([Update the collector](#update-the-collector)), and the old one has to be running.

1. In the app, with the old collector's address: **Settings → History → Export**. Save the file.
2. Set up the new collector with this guide, from [Choose the collector device](#choose-the-collector-device).
3. In the app, save the new collector's address and [pair the phone](#control-from-the-app) with it.
4. Tap **Import**, choose the file, check the number of readings and the dates, then tap **Add to this collector**.
5. Export from the old collector once more, import that file too, and switch the old collector off. This adds what was saved in the
   meantime; nothing is added twice.

Only a file made by **Export** is accepted, and a damaged one changes nothing. The file is a ZIP: unpack it to open `env.csv` in a
spreadsheet, but import the original. The new collector keeps its history from before the last import as `env.csv.before-import`,
next to `env.csv`.

Schedules, notifications and paired phones are not in the file: set them up again. A paired phone sends its alert limits by itself. The purifier's password isn't in it either.
The file is not encrypted, so keep it somewhere private: it shows when you were at home and cooking.

## Update the collector

The app and the collector are updated separately. When the app needs newer collector files, it shows
**Update the collector**. Your history (`env.csv`), purifier settings and notification settings stay as they are.

First get the new files (Termux, a terminal, or PowerShell on Windows):

```bash
cd ~/noxo-airlog
git pull
```

Installed from the ZIP? Download it again (**Code → Download ZIP**) and unpack it over the old `noxo-airlog` folder.

Then restart the collector:

**Android phone**

```bash
bash ~/noxo-airlog/collector/start.sh
```

**Raspberry Pi / Linux**

```bash
systemctl --user restart dyson-collector
```

**macOS**

```bash
launchctl kickstart -k gui/$(id -u)/pl.mzych.noxoairlog.collector
```

**Windows**: restart the computer and log in.

Without autostart: stop `run.py` with Ctrl+C and start it again. The pop-up goes away once the app reads the
updated collector.
