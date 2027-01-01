# Sensor Data Collector

[![CI](https://github.com/EfeCaginYildirim/sensor_data_collector/actions/workflows/ci.yml/badge.svg)](https://github.com/EfeCaginYildirim/sensor_data_collector/actions/workflows/ci.yml)
[![Desktop app](https://github.com/EfeCaginYildirim/sensor_data_collector/actions/workflows/package.yml/badge.svg)](https://github.com/EfeCaginYildirim/sensor_data_collector/actions/workflows/package.yml)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

Collects vibration and health data of industrial motors through a vendor's condition-monitoring
API, shows the condition of every bearing, and exports clean CSV files. It is a desktop app for
Windows, macOS and Linux, and a command line that fills a SQL Server every day for a
predictive-maintenance or digital-twin pipeline. Written in Java 21.

![The app's window on macOS. The Monitors tab shows the vibration of six bearings over 90 days, as strips on one time axis. The two that need attention come first, and what is above a limit has the colour of that limit.](docs/screenshots/monitors.png)

I first wrote it during an engineering internship to automate a manual export. This repository is
a **ground-up rewrite** of that version: same purpose, but correct under failure, testable without
the vendor, and measurably parallel. Data can go to SQL Server or to a single embedded H2 file. The
original code is preserved in the Git history.

To try it, [download the app](#download-and-run) or build it with Maven and a JDK 21. It starts with
demo data, so you need no account and no database:

```bash
mvn -q package -DskipTests
java -jar target/sensor-data-collector.jar ui     # the app, in your browser
java -jar target/sensor-data-collector.jar demo   # two collections on the console
```

## Desktop app

The app opens in a window of its own. In Settings, you switch from the demo data to your vendor's API.

- **Monitors** — every sensor as a strip on one time axis, like the paper of a chart recorder. Those
  that need attention come first; what is above one of the vendor's own thresholds (elevated, caution,
  warning) is in colour, and a text says how much the measurement has changed in 30 days. For a monitor
  that is getting worse, it also says when the next threshold will be reached (see
  [Forecast](#forecast)). A click opens two more strips and the details, such as the health score. The
  demo fleet includes two motors with a developing bearing defect.
- **Collect** — run a collection, see on the same strips which time ranges are waiting, being fetched
  or missing, and read the run history.
- **Data** — choose what goes into a CSV file without touching the collected data (see below).
- **Settings** — demo or vendor API, credentials, an optional daily schedule, which can go on after
  the window is closed, and light or dark colours, unless they should follow the system. The
  password goes to the macOS Keychain, the Windows Credential Manager or the keyring of a Linux
  desktop, and is never sent back to the page. If none of them can be used, it is in a file in your
  user folder, and the tab says so. If the base URL changes to a different server, the app asks for
  the password again.
- **New versions** — once there is data, the app asks whether it may look for a new version once a day.
  If you agree, it asks GitHub, which sees your IP address, and one line below the tabs says when there
  is one, with a link to its page. The app sends nothing about you or your data, and it neither
  downloads nor installs anything. You can change your mind in Settings, where it also says when the
  app last looked and what came out.
- **Language** — English or French, chosen in the top bar and remembered with the settings
  (English on first launch). Numbers and dates follow the chosen language rather than the computer's
  or the browser's: `2,80` and `8 nov. 2026, 13:30` in French. Console and log output always use a
  decimal point, whatever the system locale.

### Data tab

![The app's window on Windows. In the Data tab, a bar says which monitors, days, columns and rows will be exported. Below it, every monitor has a strip, one of them with a time range left out and hatched, followed by a preview of the rows. At the bottom are the number of rows and the button that saves the file.](docs/screenshots/data.png)

Pick monitors, a date range and columns (vibration features as a family-by-axis grid, so "all
three axes of RMS velocity" is one click), then thin out the rows:

- **Exclusion rules** such as *leave out rows where idle fraction is above 0.5*; a rule may use a
  column that is not exported.
- **Sampling**: every sample, or hourly or daily means.
- **Only keep rows that changed**: a deadband on every selected column, in percent or absolute
  units. Long flat stretches collapse to a few rows; each monitor's first and last rows stay.
- **Manual exclusions**: drag across a strip, or write the times, to leave out a time range, for
  example while a sensor was being serviced. Each one needs a reason, is shown with it, and can be
  included again.

The line at the bottom says what every step removes, and the strips run the same pipeline as the
export, so they show exactly the rows the file will contain. Selections can be saved under a name.
Files are written as UTF-8 CSV, comma-separated with a decimal point or semicolon-separated with a
decimal comma for Excel in Turkish, French or German. Nothing is deleted from the database:
filters apply at export time, and manual exclusions are stored separately with their reasons.

### Forecast

If the RMS velocity or the temperature of a monitor keeps rising, the Monitors tab says when its state
will get worse, for example *Reaches the caution limit in about 3 to 5 weeks*. It compares the last
four weeks. The typical value of a week is the median of its daily medians, so daily and weekly cycles,
outliers and gaps hardly matter. The range covers two ways in which it can go on:

- **at the latest**, the value keeps rising by the smallest amount that it rose from one week to the next;
- **at the earliest**, it keeps rising by the largest percentage that it rose from one week to the next,
  starting from the highest day of the last week.

There is no forecast if a week was not higher than the one before, if one of the weeks has values on
fewer than four days, if the newest value is more than a week old, or if the limit is reached already
or more than eight weeks away. Limits that the vendor does not report are skipped. The time range on
the screen makes no difference, but time ranges that you left out by hand do not count. So after a
repair, leave out the time before it, and the forecast starts afresh.

**How often is it right?** `LimitForecastBacktestTest` makes forecasts from the data up to a day and
then looks up when the limit was really reached, which is the first day whose median is not below it.
These are the results for the velocity of 100 synthetic motors that wear out:

| Range ends after | Forecasts | Limit reached in the range | Earlier | Later | Never |
|---|---:|---:|---:|---:|---:|
| 1 or 2 weeks | 1,024 | 84 % | 0 % | 3 % | 13 % |
| 3 or 4 weeks | 1,018 | 72 % | 0 % | 1 % | 27 % |
| 5 or 6 weeks | 890 | 65 % | 0 % | 1 % | 34 % |
| 7 or 8 weeks | 635 | 63 % | 2 % | 0 % | 34 % |
| All | 3,567 | 72 % | 1 % | 1 % | 26 % |

- *Never* is that frequent because the wear of a synthetic motor stops at 100 %, often below the next
  limit. In the demo, too, a motor heads for a warning limit that it will not reach.
- One to four weeks before a limit was reached, there was a forecast on 77 % of the days.
- The temperature of the synthetic motors hardly ever reaches its limits of 60, 70 and 80 °C, so it was
  tested with 48, 51 and 54 °C. The limit was then reached in the range in 99 % of the cases, but there
  was a forecast on only 30 % of the days, because the temperature rises slowly.
- Healthy motors had no forecast at all.

These are **synthetic data**. The forecast extends a trend; it is **not a validated model of the
remaining useful life**, and real machines wear out less regularly.

### Download and run

The [releases](https://github.com/EfeCaginYildirim/sensor_data_collector/releases) page has a package
per system. It contains its own trimmed Java runtime, so you do not need to install Java (about 35 MB
to download, up to 60 MB unpacked). The [changelog](CHANGELOG.md) says what is new.

- **Windows**: unzip, open the `SensorDataCollector` folder and double-click
  `SensorDataCollector.exe`. The app is not code-signed, so the first start shows *Windows
  protected your PC*: click **More info**, then **Run anyway**. The window is drawn by Microsoft's
  WebView2, which is part of Windows 11 and of up-to-date Windows 10; if it is missing, the app
  offers to open its download page.
- **macOS** (Apple Silicon): unzip and move `SensorDataCollector.app` to Applications. The first
  time, macOS refuses to open it because the developer is not verified: open **System Settings >
  Privacy & Security**, scroll down and click **Open Anyway**. If macOS says the app is
  *damaged*, it was quarantined on download; run
  `xattr -dr com.apple.quarantine /Applications/SensorDataCollector.app` once.
- **Linux** (x64): on Ubuntu 22.04, Debian 12 or newer, install the `.deb` with
  `sudo apt install ./SensorDataCollector-*-linux-x64.deb` and open *Sensor Data Collector* from
  the menu. On other systems, unpack the `.tar.gz` and start `SensorDataCollector/bin/SensorDataCollector`.
  Its window needs glibc 2.34, GTK 3 and WebKitGTK (`webkit2gtk4.1` on Fedora); without them, the app
  opens in your browser. To keep the password in the keyring, it needs the command `secret-tool`
  (`libsecret` on Fedora), which the `.deb` installs by itself.
- **Intel Macs**: there is no package, but the jar runs there too, as shown at the top.

Closing the window quits the app, and with it the daily schedule; if a collection is running, the
app asks first. If the daily collection should go on, choose **Also after the window is closed** in
the settings. Closing the window then leaves an icon in the menu bar of macOS or near the clock of
Windows. The system may hide it behind an arrow; on macOS, a click on the app in the Dock opens the
window, too. The icon's menu shows the next collection and how the last one went, and opens or quits
the app. On Linux, the window is minimized instead, and closing it once more from the dock or the
taskbar quits the app. The app does not start with the computer. Double-clicking the app again while
it runs brings its window back. The window opens where you left it. Logs are in the `logs` folder of
the data folder shown in Settings.

Started from the jar (`java -jar … ui`), the app opens in your browser instead: one jar runs on
every system, but the window needs a library made for each of them, and so does the Credential Manager
of Windows. Stop it with **Settings > Quit app** or Ctrl+C.

The packages are built and tested on GitHub's Windows, macOS and Ubuntu runners: each one is opened
like a double-click would, its window has to show the UI, a demo collection runs, a dataset is saved
through the system's dialog, a password has to go to the system's credential store, the look for a new
version has to reach GitHub, the app has to go on without its window if it should, and otherwise closing
the window has to end it (`packaging/smoke-test.sh`).
To build one yourself on the target OS, with a JDK 21:
`mvn package -DskipTests && packaging/package.sh target/sensor-data-collector.jar 2.1.0 dist`.

### Inside the app

It is deliberately light: no framework, no library and no build step for the front end. Data and
settings live in the platform's app-data folder (`%APPDATA%\SensorDataCollector` on Windows,
`~/Library/Application Support/SensorDataCollector` on macOS, `~/.local/share/sensor-data-collector`
on Linux), in one embedded H2 file per mode. Only the password is somewhere else, see
[SECURITY.md](SECURITY.md).

The page comes from a small web server inside the app that only listens on `127.0.0.1`. The link
the app opens works only once: its random 256-bit token is exchanged for an `HttpOnly`,
`SameSite=Strict` cookie. Requests with a foreign `Host` header (DNS rebinding), cross-origin or
non-JSON writes are refused, and a strict Content-Security-Policy allows only the app's own
scripts. The window shows nothing but these pages: other addresses and pop-ups are blocked, and the
page of a new version opens in your browser.

## The demo on the console

`demo` needs no credentials or database: it starts a built-in fake of the vendor API with six
monitors on three synthetic motors (two of them developing a bearing defect), backfills 60 days, runs
again "one day later", and prints what it collected.

```
== Run 1: initial backfill of 60 days ==
Run b7e2081a SUCCESS in 0.5 s
  monitor 1001   COLLECTED  basic=61    computed=244    new=305    until=2026-11-02T23:06:23Z
  ...
== Run 2: one day later - only watermark minus 3 days overlap is fetched ==
  monitor 1001   COLLECTED  basic=4     computed=16     new=5      until=2026-11-03T23:06:23Z
  ...
HTTP requests: 38 for the backfill, 13 for the incremental run

Fleet health (first week -> last week of collected data)
  id     monitor                  health  kurtosis X             BPFO amplitude
  1001   Motor M-01 Bearing DE    20      6.60 -> 8.99  RISING   0.48 -> 0.62  RISING
  1002   Motor M-01 Bearing NDE   100     2.96 -> 3.06           0.02 -> 0.02
  1003   Motor M-02 Bearing DE    100     3.01 -> 3.00           0.02 -> 0.02
  1004   Motor M-02 Bearing NDE   36      3.11 -> 6.44  RISING   0.09 -> 0.47  RISING
  ...
```

## How it works

```mermaid
flowchart LR
    API[(Vendor API)]
    DB[(SQL Server<br/>or H2)]
    subgraph run [One collection run]
        P[WindowPlanner<br/>watermark − overlap → now] --> C[Split into 30-day chunks]
        C --> F[Parallel fetch<br/>virtual threads + Semaphore]
        F --> G[Keep gap-free prefix]
        G --> W[Single writer<br/>1 transaction per monitor]
    end
    API -- "HTTP, retry, re-login" --> F
    W -- "replace window + advance watermark" --> DB
    DB -- watermark --> P
```

1. **Plan.** For each monitor the window is `[watermark − overlap, now)`. The watermark is read
   from the database, so downtime of any length is caught up without gaps; the overlap (3 days by
   default) picks up late or corrected samples.
2. **Fetch in parallel.** Each window is split into 30-day chunks; every chunk needs two requests
   (daily aggregates and computed features). The requests run on virtual threads, and a fair
   `Semaphore` caps how many are in flight to respect the vendor's rate limit. Only as many
   monitors as needed to fill the slots are in progress, so a slow database never fills the memory.
3. **Keep only what is gap-free.** If chunk *k* fails, only chunks *0…k−1* are saved and the
   watermark stops there. The next run resumes at that point.
4. **Write once, atomically.** The calling thread is the only writer. Per monitor, one transaction
   upserts the monitor, records a status snapshot, replaces the samples inside the window and
   advances the watermark. Re-running a window is idempotent.

## Design decisions

| Decision | Why |
|---|---|
| Watermark stored **in the database**, updated in the same transaction as the data | A state file can claim more than the database holds. Here they cannot diverge. |
| **Replace the window** (`DELETE` by primary-key range + batched `INSERT`) instead of a row-by-row `MERGE` | Simple, index-friendly and idempotent; vendor corrections inside the overlap flow in. With `useBulkCopyForBatchInsert=true` the driver bulk-copies the inserts. |
| **Normalized schema** (`monitor`, `monitor_status`, `basic_feature`, `computed_feature`, `collection_watermark`) | The first version cross-joined every daily aggregate with every computed sample in one 101-column table. A view (`v_monitor_daily`) now joins them by day. |
| Unknown values are **`NULL`, never `0.0`** | "RPM = 0" (stopped) and "RPM unknown" mean opposite things to a maintenance model. |
| Retry only what can succeed: **408, 429, 5xx, I/O** with jittered exponential backoff; 429 honours `Retry-After`; other 4xx fail fast | Repeating a bad request only adds load. |
| **One re-login on 401**, shared by all concurrent callers | Token expiry during a long backfill should not fail the run or cause a login storm. |
| **Virtual threads + `Semaphore`** instead of a fixed thread pool | Blocking code stays readable, and the limit is expressed as what matters: in-flight requests. |
| **Daily scheduler that recomputes the next local run time** and looks at the clock every minute | A fixed 24 h period drifts by an hour across DST, and `scheduleAtFixedRate` silently stops after one uncaught exception. Java's timers stand still while the computer sleeps, so a single long wait would end hours late on a laptop. |
| **`run` as a one-shot command with exit codes** next to `daemon` | Lets cron / Windows Task Scheduler own scheduling, retries and alerting. |
| **Two databases, one code path:** SQL Server for production, embedded **H2** for the desktop, the demo and tests | H2 runs in MSSQLServer mode, so inserts, deletes and selects are shared; only the DDL and two upserts differ (`SqlDialect`). The embedded store is a single file and needs no server. |
| Forecast from **weekly medians, as a range of weeks**, instead of a regression line and a date | In a prototype, a least-squares line was slightly better on clean data. But outliers cost it a tenth of its forecasts, for a motor that stands still at weekends it had none, and it took a sudden step for a trend more often. A single date would look more certain than it is. |
| **Local web UI in a native window** (SWT) instead of Swing/JavaFX or Electron | One UI for the window and the browser: the JDK's HTTP server and plain HTML/JS. The window uses the web engine the system already has (WebKit or WebView2), so it adds less than 3 MB to the download, and the packaged runtime does not need `java.desktop`. |
| API password in the **system's credential store**, through the commands `security` and `secret-tool`, and JNA on Windows | A settings file also ends up in backups and synced folders. An app without a certificate from Apple loses its own Keychain entries with every update, but not those of the command. No command of Windows gives a saved password back, so JNA calls the system's functions there, which adds 0.3 MB to that package only. The command line still takes the password from the environment: on a server, nobody can unlock a keyring. |
| The app **asks before it looks for a new version**, and Java does it, not the page | GitHub sees the IP address of whoever asks, so that is up to the user. The page may only talk to the app, and its strict Content-Security-Policy stays as it is. The app uses GitHub's API although it answers only 60 requests per hour and IP address: the normal page of the latest release has no such limit, but it sets cookies and is not made for programs. The time is saved before the app asks, so neither a restart nor a failure leads to a second look on the same day. |
| The daily collection goes on **in the same process, with an icon**, instead of a job of the system's scheduler that starts `run` | Only one process may open the H2 file, and the icon shows that the app is running. A job would also work after a restart without anybody opening the app. But the app could not open while the job is running, nobody would see a failure, and the job would stay behind when the app is deleted or moved. A day without the app costs nothing, because the next collection fetches what is missing. Linux has no icon, because SWT's are invisible under Wayland. |
| No connection pool, no logging framework, no Mockito | One writer and a few connections per day do not need a pool; `System.Logger` + JUL is enough; hand-written fakes test more than mocks. The only runtime dependencies are Jackson, the SQL Server driver and H2, plus SWT for the window and JNA on Windows. |

## Benchmark

Same job, varying only `api.max-concurrent-requests`, against the fake API with 50 ms artificial
latency (10 monitors, 180 days → 142 requests). Reproduce with `java -jar … benchmark`.

| Concurrency | Time | Speed-up |
|---:|---:|---:|
| 1 | 8.6 s | 1.0× |
| 2 | 4.2 s | 2.0× |
| 4 | 2.1 s | 4.1× |
| 8 | 1.1 s | 7.5× |
| 16 | 0.6 s | 14.3× |

The speed-up is near-linear because the work is I/O-bound. Against a real vendor the useful
level is set by its rate limit, not by the CPU — which is why the limit is configurable rather
than "as many threads as possible".

## Testing without the vendor

The vendor API, its credentials and the plant's data are no longer accessible, so the project
brings its own:

- **`docs/API_CONTRACT.md`** reconstructs the API from the original client code and marks every
  assumption explicitly.
- **`SyntheticFleet`** generates deterministic, physically plausible data. Every value is a pure
  function of *(seed, monitor, timestamp)*, so a chunked parallel download can be compared
  sample-by-sample with one big request.
- **`FakeMonitoringServer`** (JDK HTTP server) serves that data and injects faults a real service
  cannot be asked for: status codes, `Retry-After`, malformed bodies, latency, token expiry.
- **`AbstractRepositoryTest`** says what the repository has to do on a real database: idempotent
  saves, rollback of a failed transaction, exact round-trips of values, NULLs and Unicode, times in
  UTC, reads and the run history. The same tests run on embedded H2 in every build and on a real SQL
  Server on GitHub, there with and without bulk copy. They caught a bug the mocks could not: two runs
  within one second collided on the status snapshot's primary key.
- **`RecordingJdbc`** is a dynamic-proxy JDBC driver that records statements, parameters and
  transaction boundaries. It shows what a database does not: the order of the statements, the size
  of the batches and that a save closes its connection, also after an error.

The suite has 685 tests and runs in under a minute; GitHub runs it on Linux and on Windows. It covers
95 % of the lines, leaving out the native window: that needs a screen, so `packaging/smoke-test.sh`
tries it out in the finished package.
Another 122 **UI tests** (`src/ui-test`, with Playwright) use the page like a person does, in WebKit,
the engine of the app's window on macOS and Linux, and in Chromium, the one on Windows: the first
collection, strips, filters, leaving out a range by dragging or by keyboard, CSV export, saved
selections, settings, errors, light and dark colours, both languages and narrow windows. They also
fail if the page logs an error. Examples of what the tests pin down:

- a `401` is sent once, not three times; a `503` is retried with growing backoff;
- ten days of downtime leave no gap;
- a failing chunk keeps only the gap-free prefix, and the next run resumes there;
- a database error is reported as a failure (the first version reported it as "0 new rows");
- a daemon stopped during a run finishes that run first, tested with a real process and SIGTERM;
- a misspelled option or configuration key is an error, not a silent default;
- a CSV file has exactly the rows that the page announced;
- the forecasts come true as often as this file says;
- the change filter never drops a monitor's first or last row;
- the password is never an argument of a command, where other programs could see it, does not follow a
  redirect to another server, and only leaves the settings file once the credential store has given it back;
- GitHub is not asked for a new version before the user agrees, and after that at most once a day, also
  after a restart or a failure; nothing but a version number gets from its answer to the page;
- the open strips belong to the monitor clicked last, however late the answer for an earlier one arrives;
- English and French have the same texts with the same placeholders, and no English is left in French;
- the UI API refuses foreign `Host` headers, cross-site writes, missing sessions and path traversal;
- closing the window ends the app at once, even while a collection waits for the network, unless the user
  wants the daily collection to go on; then another version that is started takes over,
  but never during a collection;
- in-flight requests never exceed the configured limit, and retry jitter is safe to share between them;
- the scheduler stays at 09:00 local time across DST, survives an `Error` thrown by a run, and makes up
  for a run that was due while the computer slept.

The first commit after the original code (`test: characterize …`) adds tests that **fail** against
the original implementation, documenting two of the bugs before the rewrite fixed them.

```bash
mvn verify                                  # tests, coverage minimum, JaCoCo report in target/site/jacoco
mvn -Pui-tests test                         # UI tests in WebKit; the first run downloads about 330 MB
mvn -Pui-tests test -Dui.browser=chromium   # the same in Chromium
docker compose up --detach --wait db        # a SQL Server for the next line
mvn test -Dtest='SqlServer*IT'              # the repository's tests on SQL Server
mvn test -Dtest=SystemCredentialStoreIT -Dreal-store=true   # the credential store of this computer
mvn javadoc:javadoc                         # API docs in target/site/apidocs
```

On Linux the engines need some system libraries; `-Dui.install=--with-deps` installs them with `sudo`.

## Running for real

Requirements: Java 21, Maven 3.9, SQL Server 2016 SP1 or newer.

```bash
cp config/collector.example.properties config/collector.properties   # git-ignored
export SDC_API_PASSWORD=...  SDC_DB_PASSWORD=...                     # secrets via environment
java -jar target/sensor-data-collector.jar run         # once; exit 0/2/1
java -jar target/sensor-data-collector.jar daemon      # daily at schedule.daily-time
```

The schema is created on first start (`src/main/resources/db/{sqlserver,h2}/schema.sql`,
idempotent). Without a SQL Server, set `db.url=jdbc:h2:file:./data/collector` — no credentials
needed; six monitors take about 4 MB per year.

**Full stack in Docker** — SQL Server, the fake API and the collector daemon:

```bash
docker compose up --build
```

### Commands

| Command | Purpose |
|---|---|
| `run` | Collect once and exit. Exit code 0 success, 2 partial, 1 failed, 64 usage error, 78 configuration error. |
| `daemon` | Collect every day at `schedule.daily-time` in `schedule.zone`; `--run-now` also runs at start. When stopped, it waits up to 30 s for a run in progress. |
| `demo` | Backfill + incremental run against the fake API (`--days`, `--monitors`, `--snapshot-dir`). |
| `benchmark` | Compare concurrency levels (`--monitors`, `--days`, `--latency-ms`, `--concurrency 1,4,8`). |
| `fake-api` | Serve the fake API on `--port` (default 8080), e.g. to try `run --in-memory` by hand. |
| `ui` | The app in its own window, or in the browser when started from the jar (`--data-dir`, `--port`; `--no-browser` only starts the server). |

### Configuration

All keys are in [`config/collector.example.properties`](config/collector.example.properties).
Any key can be overridden by an environment variable: `SDC_` + the key in upper case with `.` and
`-` replaced by `_` (e.g. `api.max-concurrent-requests` → `SDC_API_MAX_CONCURRENT_REQUESTS`).
Invalid configuration is reported all at once, with every problem listed, including misspelled keys in the file.

| Key | Default | Meaning |
|---|---|---|
| `api.base-url`, `api.username`, `api.password` | — | Vendor API access (required) |
| `api.max-concurrent-requests` | `8` | Upper bound of parallel requests |
| `api.max-attempts` | `3` | Attempts per request, including the first |
| `api.request-timeout` | `PT60S` | Timeout of one request |
| `collection.plant-id`, `collection.monitor-ids` | — | What to collect (required) |
| `collection.initial-start-date` | — | First day for a monitor without data (required) |
| `collection.overlap` | `P3D` | Re-fetched period before the watermark |
| `collection.chunk` | `P30D` | Longest range per request |
| `collection.run-deadline` | `PT30M` | Time budget of one run |
| `db.url`, `db.user`, `db.password` | — | `jdbc:sqlserver:…` (user and password required) or `jdbc:h2:file:…` (optional); omit and use `--in-memory` to try without |
| `output.snapshot-dir` | — | Write a JSON archive of each run (keeps the whole run in memory, so not for years of history) |
| `output.log-dir` | — | Rotating log files (5 × 10 MB) |
| `schedule.daily-time`, `schedule.zone` | `09:00`, `UTC` | Daemon schedule |

## Project layout

```
src/main/java/io/github/efecaginyildirim/collector/
├── app/          CLI, DesktopApp (life cycle), logging
├── window/       AppWindow, SwtWindow, WindowPlace, WindowText, Background
├── ui/           UiServer, UiApi, CollectorService, SettingsStore, PresetStore, ProgressTracker, SingleInstance
├── credential/   CredentialStore, MacKeychain, WindowsCredentialManager, SecretService, SystemTool
├── forecast/     LimitForecast, MonitorForecast
├── update/       UpdateCheck, GitHubReleases, Version
├── dataset/      DatasetSpec, DatasetPipeline, ExcludeRule, ChangeFilter, Sampling, CsvWriter
├── collect/      CollectionJob, RunListener, DailyScheduler, WindowPlanner, RunReport
├── api/          MonitoringApi, HttpMonitoringApi, RetryPolicy, ApiJsonMapper
├── persistence/  MotorDataRepository / -Reader, RunHistory, JdbcMotorDataRepository, SqlDialect, H2Database
├── model/        Plant, MonitorInfo, BasicFeature, ComputedFeatureSample, ComputedFeature
├── time/         Timestamps, TimeWindow
├── config/       AppConfig, ConfigLoader
└── fakeapi/      FakeMonitoringServer, SyntheticFleet
```

## Releasing

`pom.xml` names the next version, and the [changelog](CHANGELOG.md) says what is new in it. To release
it, merge `develop` into `main` and tag that commit, for example `v2.1.0` for `2.1.0-SNAPSHOT`:

```bash
git fetch && git tag v2.1.0 origin/main && git push origin v2.1.0
```

[`package.yml`](.github/workflows/package.yml) then runs all tests, builds the desktop packages, uses
each one through its window and publishes them with the notes from the changelog. If a step fails,
nothing is published: delete the tag, fix the cause and tag again. (A release created on GitHub's
website is public at once, so leave that to the workflow.) The first change after a release raises the
version in `pom.xml` and starts a new section in the changelog.

## Known limitations

- The API contract is reconstructed; the points marked *Assumption* in `docs/API_CONTRACT.md`
  could not be verified against the real service.
- The SQL Server tests run on version 2022. Versions 2017, 2019 and 2025 passed them once, in December
  2026. Version 2016 SP1 has every statement the schema needs, but it was never tried: it does not run
  on Linux.
- The synthetic signal model is intentionally simple — good enough to exercise the pipeline and
  show a degrading bearing, not a physical simulation.
- The [forecast](#forecast) was only ever tested on that model. It takes every rise for wear, also that
  of the temperature in spring. By chance, four weeks are in rising order in 1 of 24 cases, so a value
  that only scatters right below a limit can get a forecast, too. A weak trend can make the forecast
  come and go from day to day. No forecast does not mean that all is well: a measurement that rises
  unevenly has none, and it can reach a limit before the one that is announced.
- On Linux, the password was only tried with the keyring of GNOME, not with the one of KDE.
- On Linux, going on with a minimized window was only tried under X11, not under Wayland.
- The look for a new version can fail for a day: in a large network, many people share the 60 requests
  per hour that GitHub answers, and the app does not use the proxy settings of the system. Only the
  Settings tab says so.

## License

[MIT](LICENSE). The jar and the desktop packages also contain third-party components under their
own licenses, listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). The repository contains no
real plant, sensor or customer data.
