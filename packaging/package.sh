#!/usr/bin/env bash
# Builds the desktop app for the current OS: a trimmed Java runtime (jlink) plus a native launcher
# (jpackage), packed. The result runs without an installed Java; double-clicking it opens the app's
# window ("ui" is the default argument). The window comes from SWT, which has one library per system;
# Maven fetches the one for this computer. The Windows package also gets JNA, for the Credential Manager.
#
# Usage: packaging/package.sh <shaded-jar> <version> <output-dir>
#   e.g. packaging/package.sh target/sensor-data-collector.jar 2.1.0 dist
#
# Output: SensorDataCollector-<version>-windows-x64.zip  (folder with SensorDataCollector.exe)
#         SensorDataCollector-<version>-macos-arm64.zip  (SensorDataCollector.app)
#         SensorDataCollector-<version>-linux-x64.tar.gz (folder with bin/SensorDataCollector)
#         SensorDataCollector-<version>-linux-x64.deb    (the same as a package for Debian and Ubuntu)
set -euo pipefail

jar=$1
version=$2
out=$3
name=SensorDataCollector
here=$(cd "$(dirname "$0")" && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

# jpackage wants a purely numeric version (macOS: first number at least 1)
app_version=$(printf '%s' "$version" | sed -E 's/^v//; s/[^0-9.].*$//; s/\.$//')
[ -n "$app_version" ] || { echo "cannot derive a numeric version from '$version'" >&2; exit 1; }

case "$(uname -s)" in
  Darwin) os=macos; icon="$here/icon.icns" ;;
  MINGW*|MSYS*|CYGWIN*) os=windows; icon="$here/icon.ico" ;;
  *) os=linux; icon="$here/icon.png" ;;
esac
case "$(uname -m)" in
  arm64|aarch64) arch=arm64 ;;
  *) arch=x64 ;;
esac

mkdir -p "$work/input" "$out"
cp "$jar" "$work/input/app.jar"
cp "$here/../LICENSE" "$here/../THIRD_PARTY_NOTICES.md" "$work/input/"

mkdir "$work/libraries" "$work/swt" "$work/jna"
libraries="$work/libraries"
[ "$os" = windows ] && libraries=$(cygpath -m "$libraries")
(cd "$here/.." && mvn -B -q dependency:copy -DoutputDirectory="$libraries")
(
  cd "$work/swt"
  jar --extract --file ../libraries/swt.jar
  # the native libraries go next to the jar, or SWT would unpack them into the user's home folder
  case "$os" in
    macos) mv libswt-cocoa-*.jnilib libswt-pi-cocoa-*.jnilib "$work/input/" ;;
    windows) mv swt-win32-*.dll swt-gdip-*.dll swt-osversion-*.dll WebView2Loader.dll "$work/input/" ;;
    linux) mv libswt-gtk-*.so libswt-pi3-*.so libswt-cairo-*.so libswt-atk-*.so libswt-webkit-*.so "$work/input/" ;;
  esac
  # left out: the bridges to AWT, OpenGL and GTK 4, 4.6 MB of files for SWT's own developers, and the
  # signature, which no longer fits. The licence texts (about.html, about_files) stay in the jar.
  rm -rf ./*.jnilib ./*.dll ./*.so .api_description META-INF/ECLIPSE_.*
  find . -name '*.bridgesupport*' -delete
  sed '/^[[:space:]]*$/q' META-INF/MANIFEST.MF > "$work/swt-manifest"
  jar --create --file "$work/input/swt.jar" --manifest "$work/swt-manifest" -C . .
)
if [ "$os" = windows ]; then
  (
    cd "$work/jna"
    jar --extract --file ../libraries/jna.jar
    mv com/sun/jna/win32-x86-64/jnidispatch.dll "$work/input/"
    find com/sun/jna -name '*jnidispatch.*' -delete # those for other systems, 1.6 MB
    jar --create --file "$work/input/jna.jar" --manifest META-INF/MANIFEST.MF -C . .
  )
fi

# Modules the app needs, plus ones jdeps cannot see: EC cryptography for TLS to the vendor API.
# H2's optional tools (web console, Java-source functions, scripting) pull in the AWT/Swing stack,
# a compiler and a script engine; the app uses none of them, and leaving them out saves ~30 MB.
optional='java.desktop|java.compiler|java.scripting|java.instrument'
modules=$(jdeps --ignore-missing-deps --multi-release 21 --print-module-deps "$work"/input/*.jar \
  | tr ',' '\n' | grep -vxE "$optional" | tr '\n' ',' | sed 's/,$//')
modules="$modules,jdk.crypto.ec"
echo "runtime modules: $modules"

# No class-data-sharing archive: it measured ~40 ms faster start-up (of ~0.5 s) for 26 MB.
jlink --add-modules "$modules" \
  --strip-debug --no-header-files --no-man-pages --compress=zip-6 \
  --output "$work/runtime"

args=(
  --type app-image
  --name "$name"
  --app-version "$app_version"
  --vendor "Efe Cagin Yildirim"
  --description "Collects condition-monitoring data and exports it as CSV"
  --copyright "Copyright (c) Efe Cagin Yildirim"
  --input "$work/input"
  --main-jar app.jar
  --main-class io.github.efecaginyildirim.collector.app.Main
  --arguments ui
  --java-options -XX:+UseSerialGC
  --java-options -Xms32m # otherwise Java reserves 1/64 of the computer's memory and never gives it back
  --java-options -Xmx512m
  --java-options -XX:+ExitOnOutOfMemoryError # going on without memory can damage the database
  --java-options '-Dswt.library.path=$APPDIR' # which the launcher replaces with the folder of the jars
  --runtime-image "$work/runtime"
  --icon "$icon"
  --dest "$work/image"
)
# macOS only lets the first thread of a program draw windows
[ "$os" = macos ] && args+=(--java-options -XstartOnFirstThread
  --mac-package-identifier io.github.efecaginyildirim.sensordatacollector)
[ "$os" = windows ] && args+=(--java-options '-Djna.boot.library.path=$APPDIR' --java-options -Djna.nounpack=true)
jpackage "${args[@]}"

base="$name-$version-$os-$arch"
case "$os" in
  macos)
    app="$work/image/$name.app"
    # The name in the menu bar. jpackage allows 15 characters for it, so set it here and sign again.
    plutil -replace CFBundleName -string "Sensor Data Collector" "$app/Contents/Info.plist"
    codesign --force --deep --sign - "$app"
    codesign --verify --deep --strict "$app"
    ditto -c -k --sequesterRsrc --keepParent "$app" "$out/$base.zip"
    ;;
  windows)
    powershell -NoProfile -ExecutionPolicy Bypass -File "$(cygpath -w "$here/utf8-manifest.ps1")" \
      "$(cygpath -w "$work/image/$name/$name.exe")"
    # not Compress-Archive, which writes the folders with backslashes, against the zip format
    jar --create --no-manifest --file "$out/$base.zip" -C "$work/image" "$name"
    ;;
  linux)
    tar -C "$work/image" -czf "$out/$base.tar.gz" "$name"
    if command -v dpkg-deb > /dev/null; then
      deb="$work/deb"
      mkdir -p "$deb/DEBIAN" "$deb/opt" "$deb/usr/bin" "$deb/usr/share/applications" \
        "$deb/usr/share/icons/hicolor/scalable/apps" "$deb/usr/share/doc/sensor-data-collector"
      cp -R "$work/image/$name" "$deb/opt/"
      ln -s "/opt/$name/bin/$name" "$deb/usr/bin/sensor-data-collector"
      cp "$here/sensor-data-collector.desktop" "$deb/usr/share/applications/"
      cp "$here/icon.svg" "$deb/usr/share/icons/hicolor/scalable/apps/sensor-data-collector.svg"
      cat "$here/../LICENSE" "$here/../THIRD_PARTY_NOTICES.md" > "$deb/usr/share/doc/sensor-data-collector/copyright"
      # libc6: SWT's libraries are built for this version; GTK and WebKit draw the window, and
      # libsecret-tools leads to the keyring that keeps the password
      cat > "$deb/DEBIAN/control" <<END
Package: sensor-data-collector
Version: $app_version
Architecture: $(dpkg --print-architecture)
Maintainer: Efe Cagin Yildirim <EfeCaginYildirim@users.noreply.github.com>
Homepage: https://github.com/EfeCaginYildirim/sensor_data_collector
Section: science
Priority: optional
Installed-Size: $(du -sk "$deb" | cut -f 1)
Depends: libc6 (>= 2.34), libgtk-3-0, libsecret-tools, libwebkit2gtk-4.1-0, xdg-utils
Description: collects condition-monitoring data and exports it as CSV
 A desktop app that collects the measurements of condition monitors from a vendor's API into a local
 database, shows their trends and exports filtered datasets. It starts with demo data.
END
      dpkg-deb --root-owner-group -Zxz --build "$deb" "$out/$base.deb"
    fi
    ;;
esac

du -sh "$work/image" | sed "s|$work/image|unpacked size|"
ls -l "$out"
