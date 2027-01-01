# Third-party notices

Sensor Data Collector is licensed under the MIT License (see `LICENSE`). The distributed jar and
desktop packages also contain the following components, each under its own license.

| Component | Version | License | Where |
|---|---|---|---|
| [Jackson Databind, Core, Annotations](https://github.com/FasterXML/jackson) | 2.21.10 | Apache License 2.0 | jar, packages |
| [H2 Database Engine](https://h2database.com) | 2.3.232 | MPL 2.0 or EPL 1.0 | jar, packages |
| [Microsoft JDBC Driver for SQL Server](https://github.com/microsoft/mssql-jdbc) | 13.6.3 | MIT | jar, packages |
| [B612](https://github.com/polarsys/b612) (the page's typeface, Latin letters only) | 1.008 | SIL Open Font License 1.1 | jar, packages (`ui/vendor/b612.LICENSE.txt`) |
| [Eclipse SWT](https://eclipse.dev/eclipse/swt/) (the app's window) | 3.136.0 | EPL 2.0, parts under other licenses | packages only |
| [WebView2 loader](https://www.nuget.org/packages/Microsoft.Web.WebView2) (part of SWT for Windows) | 1.0.721-prerelease | BSD 3-Clause | Windows package only |
| [JNA](https://github.com/java-native-access/jna) (the way to the Windows Credential Manager) | 5.19.1 | Apache License 2.0 | Windows package only |
| [libffi](https://github.com/libffi/libffi) (part of JNA's native library) | 3.4.4 | MIT | Windows package only |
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

In the Windows package, JNA's `jna.jar` and its native library `jnidispatch.dll` are in the `app` folder,
too. The package leaves out the native libraries for other systems; the remaining files are unchanged.
JNA's license texts are inside the jar, in `META-INF/`, and this is the one of libffi:

> libffi - Copyright (c) 1996-2022  Anthony Green, Red Hat, Inc and others.
> See source files for details.
>
> Permission is hereby granted, free of charge, to any person obtaining
> a copy of this software and associated documentation files (the
> ``Software''), to deal in the Software without restriction, including
> without limitation the rights to use, copy, modify, merge, publish,
> distribute, sublicense, and/or sell copies of the Software, and to
> permit persons to whom the Software is furnished to do so, subject to
> the following conditions:
>
> The above copyright notice and this permission notice shall be
> included in all copies or substantial portions of the Software.
>
> THE SOFTWARE IS PROVIDED ``AS IS'', WITHOUT WARRANTY OF ANY KIND,
> EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF
> MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT.
> IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY
> CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT,
> TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE
> SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.

The source code of H2 is available at https://github.com/h2database/h2database, of SWT at
https://github.com/eclipse-platform/eclipse.platform.swt (the jar's manifest names the exact commit),
and of the OpenJDK runtime at https://github.com/adoptium/jdk21u.

JUnit (EPL 2.0) is used only to run the tests and is not distributed.
