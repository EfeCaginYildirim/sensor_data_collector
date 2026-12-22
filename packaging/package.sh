#!/usr/bin/env bash
# Builds the desktop app for the current OS: a trimmed Java runtime (jlink) plus a native launcher
# (jpackage), zipped. The result runs without an installed Java; double-clicking it opens the app's
# window ("ui" is the default argument).
#
# The window comes from SWT, which has one library per system; Maven fetches the one for this
# computer. The Linux package leaves it out and opens the browser: SWT needs WebKitGTK there, which
# the user may not have.
#
# Usage: packaging/package.sh <shaded-jar> <version> <output-dir>
#   e.g. packaging/package.sh target/sensor-data-collector-2.0.0.jar 2.0.0 dist
#
# Output: SensorDataCollector-<version>-windows-x64.zip  (folder with SensorDataCollector.exe)
#         SensorDataCollector-<version>-macos-arm64.zip  (SensorDataCollector.app)
#         SensorDataCollector-<version>-linux-x64.tar.gz (folder with bin/SensorDataCollector)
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
jars=("$jar")

if [ "$os" != linux ]; then
  mkdir "$work/swt"
  swt_dir="$work/swt"
  [ "$os" = windows ] && swt_dir=$(cygpath -m "$swt_dir")
  (cd "$here/.." && mvn -B -q dependency:copy -DoutputDirectory="$swt_dir")
  (
    cd "$work/swt"
    jar --extract --file swt.jar
    # the native libraries go next to the jar, or SWT would unpack them into the user's home folder
    case "$os" in
      macos) mv libswt-cocoa-*.jnilib libswt-pi-cocoa-*.jnilib "$work/input/" ;;
      windows) mv swt-win32-*.dll swt-gdip-*.dll swt-osversion-*.dll WebView2Loader.dll "$work/input/" ;;
    esac
    # left out: the bridges to AWT and OpenGL, 4.6 MB of files for SWT's own developers, and the
    # signature, which no longer fits. The licence texts (about.html, about_files) stay in the jar.
    rm -rf swt.jar ./*.jnilib ./*.dll .api_description META-INF/ECLIPSE_.*
    find . -name '*.bridgesupport*' -delete
    sed '/^[[:space:]]*$/q' META-INF/MANIFEST.MF > "$work/swt-manifest"
    jar --create --file "$work/input/swt.jar" --manifest "$work/swt-manifest" -C . .
  )
  jars+=("$work/input/swt.jar")
fi

# Modules the app needs, plus ones jdeps cannot see: EC cryptography for TLS to the vendor API.
# H2's optional tools (web console, Java-source functions, scripting) pull in the AWT/Swing stack,
# a compiler and a script engine; the app uses none of them, and leaving them out saves ~30 MB.
optional='java.desktop|java.compiler|java.scripting|java.instrument'
modules=$(jdeps --ignore-missing-deps --multi-release 21 --print-module-deps "${jars[@]}" \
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
  --java-options -Xmx512m
  --runtime-image "$work/runtime"
  --icon "$icon"
  --dest "$work/image"
)
# jpackage's launcher puts the folder of the jars in the place of $APPDIR
[ "$os" != linux ] && args+=(--java-options '-Dswt.library.path=$APPDIR')
# macOS only lets the first thread of a program draw windows
[ "$os" = macos ] && args+=(--java-options -XstartOnFirstThread
  --mac-package-identifier io.github.efecaginyildirim.sensordatacollector)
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
    powershell -NoProfile -Command \
      "Compress-Archive -Path '$(cygpath -w "$work/image/$name")' -DestinationPath '$(cygpath -w "$out")\\$base.zip' -Force"
    ;;
  linux)
    tar -C "$work/image" -czf "$out/$base.tar.gz" "$name"
    ;;
esac

du -sh "$work/image" | sed "s|$work/image|unpacked size|"
ls -l "$out"
