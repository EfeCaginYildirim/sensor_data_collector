# Changelog

What changes for the people who use the app or the collector. Dates and downloads are on the
[releases page](https://github.com/EfeCaginYildirim/sensor_data_collector/releases).

## 2.3.0

### Added

- The Monitors tab says when the state of a monitor is going to get worse, for example “Reaches the
  caution limit in about 3 to 5 weeks”. For this, the velocity or the temperature must have risen for
  four weeks. Time ranges that you left out by hand do not count. This is an estimate, not a validated
  model: the [README](https://github.com/EfeCaginYildirim/sensor_data_collector#forecast) says how it is
  made and how often it was right on synthetic data.
- The app can tell you when there is a new version. It asks first whether it may look for one once a
  day, because GitHub sees your IP address then. It sends nothing about you or your data, and it does
  not download or install anything: a line below the tabs leads to the page of the new version. You
  can change your mind in the settings.

- The daily collection can go on after you close the window. This is off until you choose it in the
  settings, below the daily collection. On macOS and Windows, an icon in the menu bar or near the clock
  then shows that the app is still running. Its menu says when the next collection is and how the last one
  went, and it opens or quits the app. On Linux, the window is only minimized. After a restart of the
  computer, you have to open the app once.

### Changed

- The desktop app needs less memory: on a Mac with 18 GB, about 195 MB instead of 255 MB.
- The password for the vendor's API is no longer in plain text in the settings file, but in the macOS
  Keychain, the Windows Credential Manager or the keyring of a Linux desktop. A password that is saved
  already moves there by itself when the app starts. If the system has no such store, everything stays
  as it was, and the Settings tab says so. [SECURITY.md](https://github.com/EfeCaginYildirim/sensor_data_collector/blob/main/SECURITY.md)
  says what this protects against and what it does not. If you go back to an older version, you have to
  enter the password again.
- The Debian package installs `libsecret-tools`, too. With the `.tar.gz` for Linux, the app needs the
  command `secret-tool` to use the keyring.
- The app and the command line no longer follow redirects of the vendor's API. If there is one, the
  message says where it leads to, so that you can enter the right base URL.

### Fixed

- The password for the vendor's API only goes to the server that you enter. Before, that server could
  redirect the login to another one, and the password went along.
- If a login fails, the message no longer has the server's answer in it. A server can repeat the
  password there, and the message also goes to the log and the run history.
- The daily collection is no longer hours late after the computer slept. If it was due in the meantime, it
  starts within about a minute after the computer wakes up. The command `daemon` does the same.
- In a small window, a menu on the Data tab could end out of sight if there was an error message above
  it. Now the page scrolls to the menu.
- If the vendor does not report one of the limits of a measurement, the others count all the same.
  Before, the Monitors tab ignored them, too, and could call a monitor normal that was above one.

## 2.2.0

### Added

- Dark colours. The app is light or dark like the system, or always as chosen in the settings under
  “Appearance”.

### Changed

- The Monitors tab shows all monitors as strips on one time axis, like the paper of a chart recorder.
  Those that need attention come first. What is above a limit has the colour of that limit, and a
  text says how much the measurement has changed in 30 days. You choose the measurement and the time
  range; a click on a monitor opens two more strips. Pointing at a strip, or the arrow keys on the
  row of dates, show the values of that time.
- The state of a monitor takes the velocity in all three directions and the temperature into account.
  Before, it was only the velocity in one direction.
- The Collect tab shows on the same strips which time ranges are waiting, being fetched or missing,
  and below a strip why something is missing. After a restart, the result of the last run is still
  there.
- The Data tab says in one bar what will be exported, and each part of the bar opens to change it.
  Every selected monitor has a strip with exactly the rows of the file. To leave out a time range,
  drag across a strip, or click on the monitor's name to write the times.
- The Settings tab shows the fields of a data source right below it, and the buttons and the result
  of the connection test stay in sight.

### Fixed

- Collecting and showing a very long history of many monitors, such as ten years of 100, no longer
  runs out of memory. Before, that could even damage the database, so that the app did not start any
  more.
- If the memory ever runs out all the same, the app closes at once, which keeps the database intact.
- A long history no longer slows the strips down: the app reads the chosen time range only, not
  everything that was ever collected.
- After a change of the data source, the Collect tab no longer shows the last run of the other one.
- In the demo, both bearings of a motor turn at the same speed. In demo data collected before, the
  speed of some bearings changes from the next collection on.

## 2.1.1

### Changed

- The window opens where it was left, in the same size. If that screen is gone, it moves to one that
  is there.
- The driver for SQL Server is version 13.6. What it stores stays the same.

### Fixed

- In the window, the keyboard undoes and redoes typing: Cmd+Z and Shift+Cmd+Z on macOS, Ctrl+Z and
  Ctrl+Shift+Z on Linux.
- The Data tab shows what a collection brought as soon as it ends. Before, it kept the old numbers
  until a filter was changed or the tab was opened again.
- When the app cannot load or save something, the page says so and why. Before, the old numbers stayed
  there without a word.
- If an export breaks off, the browser no longer gets the first part of the file as if that were all.

## 2.1.0

### Added

- The app opens in a window of its own, with an icon in the Dock or the taskbar, and no longer needs
  a browser. Closing the window ends the app, which asks first while a collection is running.
  Starting the app again brings its window back. Started from the jar, it still uses the browser.
- In the window, a CSV export asks where to save the file.
- Packages for Linux: a `.deb` for Ubuntu 22.04, Debian 12 and newer, and a `.tar.gz` for other
  systems. The app has its own window there too, or opens in the browser if the system cannot show it.
- The time zone in the settings is a list by region.

### Changed

- Closing the app stops a running collection at once instead of waiting for it. The next collection
  goes on where this one stopped.
- A mistake on the command line is an error (exit code 64) instead of being ignored: an unknown
  option, an option of another command or an impossible value. The command has to come first, as in
  `run --verbose`.
- An unknown key in the configuration file is an error (exit code 78) instead of being ignored.
- `docker-compose.yml` gives a stopped collector 40 seconds to finish its run.

### Fixed

- After two quick clicks, the chart could show the monitor or column that was chosen first.
- After switching from the demo to the vendor API, the old chart and the demo's monitors stayed on
  the page.
- Tabs, tables and the charts' pickers did not fit into a narrow window.
- In the browser, the page reported a stopped app after "Quit app".
- What is wrong with the settings is listed with the names of the fields, also when testing the
  connection, and the page scrolls to that list.
- "Motors" in the demo's settings was the number of monitors; each motor has two.
- Closing the app or saving its settings took 30 seconds if the daily collection was just starting.
- A configuration file that starts with a byte order mark, which some Windows editors add, was
  misread.
- On Windows, the app did not start from a folder with letters that the system's language does not
  know, for example in the user folder of `Łukasz` on an English or French computer.

### Security

- If the base URL of the vendor API changes to a different server, the app asks for the password
  again instead of sending the saved one there.
- The link that opens the app in the browser works only once. Starting the app again opens a new one.
- The updated SQL Server driver no longer accepts the certificate of another server
  (CVE-2025-59250). Jackson is up to date as well.

## 2.0.2

- The app speaks English and French. The language is chosen in the top bar and also applies to
  numbers, dates and charts.
- Console and log output looks the same in every system language.

## 2.0.1

- The project is licensed under MIT. The licences of all included components come with the jar and
  the desktop packages.

## 2.0.0

First release of the rewrite:

- a desktop app for Windows and macOS (Apple Silicon) that needs no installed Java, with a demo mode;
- collection without gaps or duplicates: several monitors at once, and the next run goes on where
  the last one stopped;
- data in SQL Server or in a single local file, with charts, filters and CSV export;
- a command line with `run`, `daemon`, `demo`, `benchmark` and `fake-api`.
