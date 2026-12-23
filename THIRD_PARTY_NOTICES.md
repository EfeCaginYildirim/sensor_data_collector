# Third-party notices

Sensor Data Collector is licensed under the MIT License (see `LICENSE`). The distributed jar and
desktop packages also contain the following components, each under its own license.

| Component | Version | License | Where |
|---|---|---|---|
| [Jackson Databind, Core, Annotations](https://github.com/FasterXML/jackson) | 2.21.10 | Apache License 2.0 | jar, packages |
| [H2 Database Engine](https://h2database.com) | 2.3.232 | MPL 2.0 or EPL 1.0 | jar, packages |
| [Microsoft JDBC Driver for SQL Server](https://github.com/microsoft/mssql-jdbc) | 13.6.3 | MIT | jar, packages |
| [B612](https://github.com/polarsys/b612) (the page's typeface, Latin letters only) | 1.008 | SIL Open Font License 1.1 | jar, packages (`ui/vendor/b612.LICENSE.txt`) |
| [uPlot](https://github.com/leeoniya/uPlot) | 1.6.32 | MIT | jar, packages (`ui/vendor/uplot.LICENSE.txt`) |
| [Eclipse SWT](https://eclipse.dev/eclipse/swt/) (the app's window) | 3.136.0 | EPL 2.0, parts under other licenses | packages only |
| [WebView2 loader](https://www.nuget.org/packages/Microsoft.Web.WebView2) (part of SWT for Windows) | 1.0.721-prerelease | BSD 3-Clause | Windows package only |
| [Eclipse Temurin](https://adoptium.net) (OpenJDK runtime) | 21 | GPL 2.0 with Classpath Exception | packages only |

The jar keeps each dependency's own license and notice files under `META-INF/`, and this file and
`LICENSE` under `META-INF/sensor-data-collector/`. In the desktop packages, both files sit next to
the jar in the `app` folder, and the trimmed Java runtime carries the OpenJDK license texts in its
`legal` folder (`SensorDataCollector.app/Contents/runtime/Contents/Home/legal` on macOS,
`SensorDataCollector/runtime/legal` on Windows, `SensorDataCollector/lib/runtime/legal` on Linux).

SWT's `swt.jar` is in the same `app` folder, with its native libraries next to it. The packages leave
out the files the app does not use; the remaining ones are unchanged. The license notes of SWT and its
parts are inside the jar, in `about.html` and `about_files/` (`WebView2_LICENSE.txt` for the WebView2
loader).

The source code of H2 is available at https://github.com/h2database/h2database, of SWT at
https://github.com/eclipse-platform/eclipse.platform.swt (the jar's manifest names the exact commit),
and of the OpenJDK runtime at https://github.com/adoptium/jdk21u.

JUnit (EPL 2.0) is used only to run the tests and is not distributed.
