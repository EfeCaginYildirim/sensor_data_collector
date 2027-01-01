#!/usr/bin/env bash
# Uses a packaged app the way its user would: a double-click has to open the app's window with the UI
# in it, where the window was the last time, a second one has to bring that window back, and closing
# the window has to end the app. In between, the app is driven over HTTP: collect the demo data, query
# a filtered dataset. The app gets a data folder of its own (SDC_DATA_DIR), so running this on your
# own computer leaves your settings and data alone. Its name has letters that not every system
# language knows.
#
# On Linux, the test uses the window with xdotool, wmctrl and scrot. Without a screen (no DISPLAY), it
# expects the app to do without the window.
#
# On the build server (CI=true) it also presses keys and buttons: to use the menu shortcuts, to let the
# app go on in the background after its window is closed, to save a file through the system's dialog, to
# close the window with the mouse and to answer the question that comes up while a collection is running. Elsewhere it does not: the keys would go to whatever window
# you are using, and macOS asks for a permission first. Only there does it save a password, too, because
# that goes to the credential store of whoever runs this, and look for a new version, because GitHub sees
# who asks.
#
# Usage: packaging/smoke-test.sh <unpacked-app-dir> <expected-version> [<screenshot.png>]
set -euo pipefail

dir=$1
expected=$2
screenshot=${3:-}
name=SensorDataCollector
title="Sensor Data Collector"
temp=$(mktemp -d)
data="$temp/Ωmega é"
mkdir "$data"
place=$'x=100\ny=80\nwidth=900\nheight=600\nmaximized=false'
printf '#\n%s\n' "$place" > "$data/window.properties" # the app writes the file without this comment
window=true

# store             where the app has to keep a password
# launch            starts the app and returns when it has ended
# window_on_screen  true if the app's window is open and not minimized
# stop_app          ends the app after a failure
# hide_window, close_window, take_screenshot <file>
#
# On the build server only:
# dialog_open       true if the app shows a dialog
# press_enter, press_escape
# press_quit        answers "Quit" when the app asks whether to quit
# try_to_close      closes the window with the keyboard, which an open dialog must prevent
case "$(uname -s)" in
  Darwin)
    store=keychain
    # Launch Services, as Finder does; -n starts this copy even if you have the app open yourself
    launch() { exec open -n -W --env SDC_DATA_DIR="$data" "$dir/$name.app"; }
    app() {
      osascript -l JavaScript -e "ObjC.import('AppKit'); ObjC.import('CoreGraphics');
        const app = \$.NSRunningApplication.runningApplicationWithProcessIdentifier($(app_pid)); $1"
    }
    app_pid() { lsof -t -a -i "tcp:$port" -s tcp:LISTEN; }
    stop_app() { kill "$(app_pid)"; }
    window_on_screen() {
      # activation policy 0: an app with a Dock icon and a menu bar
      [ "$(app "const windows = \$.CGWindowListCopyWindowInfo(\$.kCGWindowListOptionOnScreenOnly, 0);
        app.activationPolicy == 0 && ObjC.deepUnwrap(ObjC.castRefToObject(windows)).some((w) =>
          w.kCGWindowOwnerPID == app.processIdentifier && w.kCGWindowLayer == 0)")" = true ]
    }
    hide_window() {
      if [ "${CI:-}" = true ]; then # "Minimize" in the Window menu
        osascript -e 'tell application "System Events" to keystroke "m" using command down'
      else
        app 'app.hide' > /dev/null
      fi
    }
    close_window() {
      if [ "${CI:-}" = true ]; then
        osascript -e "tell application \"System Events\" to tell (first process whose unix id is $(app_pid)) \
          to click (first button of window \"$title\" whose subrole is \"AXCloseButton\")" > /dev/null
      else
        app 'app.terminate' > /dev/null
      fi
    }
    dialog_open() {
      [ "$(osascript -e "tell application \"System Events\" to tell (first process whose unix id is $(app_pid)) \
        to (exists sheet 1 of window 1) or (exists (first window whose subrole is \"AXDialog\"))")" = true ]
    }
    press_enter() { osascript -e 'tell application "System Events" to key code 36'; }
    press_escape() { osascript -e 'tell application "System Events" to key code 53'; }
    press_quit() {
      osascript -e "tell application \"System Events\" to tell (first process whose unix id is $(app_pid)) \
        to click button \"Quit\" of (first window whose subrole is \"AXDialog\")" > /dev/null
    }
    try_to_close() { osascript -e 'tell application "System Events" to keystroke "w" using command down'; }
    take_screenshot() { screencapture -x "$1"; }
    ;;
  MINGW*|MSYS*|CYGWIN*)
    store=credential_manager
    launch() { SDC_DATA_DIR="$(cygpath -w "$data")" exec "$dir/$name/$name.exe"; }
    # the .exe starts a second process of the same name; the one with the server has the window
    app() {
      powershell -NoProfile -Command "\$ErrorActionPreference = 'Stop'
        Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes, System.Windows.Forms, System.Drawing
        Add-Type -Namespace Win -Name Api -MemberDefinition '
          [DllImport(\"user32.dll\")] public static extern IntPtr GetForegroundWindow();
          [DllImport(\"user32.dll\")] public static extern uint GetWindowThreadProcessId(IntPtr window, out uint process);'
        \$app = Get-Process -Id (Get-NetTCPConnection -State Listen -LocalPort $port).OwningProcess
        if (\$app.MainWindowHandle -ne 0) { # there is none while the app is in the background
          \$window = [Windows.Automation.AutomationElement]::FromHandle(\$app.MainWindowHandle).GetCurrentPattern(
            [Windows.Automation.WindowPattern]::Pattern)
        }
        $1" | tr -d '\r'
    }
    stop_app() { app '$app.Kill()'; }
    window_on_screen() {
      [ "$(app '"$($app.MainWindowTitle), $($window.Current.WindowVisualState)"')" = "$title, Normal" ]
    }
    hide_window() { app '$window.SetWindowVisualState("Minimized")'; }
    close_window() { app '$window.Close()'; }
    dialog_open() {
      [ "$(app '[uint32]$owner = 0; $front = [Win.Api]::GetForegroundWindow()
        [void][Win.Api]::GetWindowThreadProcessId($front, [ref]$owner)
        $owner -eq $app.Id -and $front -ne $app.MainWindowHandle')" = True ]
    }
    press_enter() { app '[Windows.Forms.SendKeys]::SendWait("{ENTER}")'; }
    press_escape() { app '[Windows.Forms.SendKeys]::SendWait("{ESC}")'; }
    press_quit() { press_enter; }
    try_to_close() { :; } # the keys go to the dialog here
    take_screenshot() {
      app "\$area = [Windows.Forms.SystemInformation]::VirtualScreen
        \$image = New-Object Drawing.Bitmap \$area.Width, \$area.Height
        [Drawing.Graphics]::FromImage(\$image).CopyFromScreen(\$area.Location, [Drawing.Point]::Empty, \$area.Size)
        \$image.Save('$(cygpath -w "$1")')"
    }
    ;;
  *)
    store=file
    ! command -v secret-tool > /dev/null || store=keyring
    launch() { SDC_DATA_DIR="$data" exec "$dir/$name/bin/$name"; }
    stop_app() { kill "$first"; }
    if [ -n "${DISPLAY:-}" ]; then
      window_on_screen() { xdotool search --onlyvisible --name "^$title" > /dev/null; }
      hide_window() { xdotool search --onlyvisible --name "^$title" windowminimize; }
      close_window() { wmctrl -c "$title"; }
      # by the name that also connects the windows with the app's entry in the menu
      dialog_open() { [ "$(wmctrl -lx | grep -c ' sensor-data-collector.sensor-data-collector ')" -gt 1 ]; }
      press_enter() { xdotool key Return; }
      press_escape() { xdotool key Escape; }
      press_quit() { xdotool key Tab Return; } # from "Cancel" to "Quit"
      try_to_close() { wmctrl -c "$title"; }
      take_screenshot() { scrot --overwrite "$1"; }
    else
      window=false
      close_window() { api -X POST "${base}api/shutdown" > /dev/null; }
    fi
    ;;
esac

fail() {
  echo "FAILED: $*" >&2
  echo "--- log ---" >&2
  cat "$data"/logs/collector-0.log >&2 2>/dev/null || true
  if [ -n "${port:-}" ]; then
    [ -z "$screenshot" ] || take_screenshot "$screenshot" || true
    stop_app || true
  fi
  exit 1
}

# wait_for <seconds> <command...>: succeeds as soon as the command does
wait_for() {
  for _ in $(seq 1 "$1"); do
    "${@:2}" && return 0
    sleep 1
  done
  return 1
}
ended() { ! kill -0 "$1" 2>/dev/null; }

launch > /dev/null 2>&1 &
first=$!
wait_for 60 test -s "$data/instance.url" || fail "the app did not start within 60 s"
instance=$(cat "$data/instance.url") # two lines: the app's address and the secret of its session
base=${instance%%$'\n'*}
secret=${instance#*$'\n'}
port=${base##*:}
port=${port%/}
echo "started: $base"

if [ "$window" = true ]; then
  # the log names the program that shows the UI, and nothing but the page itself has asked so far
  wait_for 30 grep -qs 'UI opened in .*AppleWebKit' "$data/logs/collector-0.log" || fail "the window did not load the UI"
  wait_for 10 window_on_screen || fail "the window is not on the screen"
  echo "window: open"
  [ -z "$screenshot" ] || { sleep 2; take_screenshot "$screenshot"; }
fi

api() { curl -sf -b "sdc_session=$secret" -H 'Content-Type: application/json' "$@"; }

status=$(api "${base}api/status") || fail "status"
echo "status: $status"
case "$status" in *"\"version\":\"$expected\""*) ;; *) fail "expected version $expected" ;; esac
case "$status" in *"\"window\":$window"*) ;; *) fail "expected \"window\":$window" ;; esac

# a second start must bring back the window that is open and then end
if [ "$window" = true ]; then
  hide_window
  hidden() { ! window_on_screen; }
  wait_for 5 hidden || fail "the window could not be minimized"
fi
launch > /dev/null 2>&1 &
wait_for 30 ended $! || fail "a second start did not end by itself"
[ "$(cat "$data/instance.url")" = "$instance" ] || fail "a second start replaced the running instance"
api "${base}api/status" > /dev/null || fail "the first instance stopped answering"
if [ "$window" = true ]; then
  wait_for 10 window_on_screen || fail "a second start did not bring the window back"
  echo "second start: window is back"
fi

api -X POST -d '{}' "${base}api/runs" > /dev/null || fail "start a collection"
collected() {
  progress=$(api "${base}api/progress")
  case "$progress" in *'"running":false'*'"lastStatus":"'*) ;; *) return 1 ;; esac
}
wait_for 120 collected || fail "collection still running: $progress"
case "$progress" in *'"lastStatus":"SUCCESS"'*) echo "collection: SUCCESS" ;; *) fail "collection: $progress" ;; esac

spec='{"monitorIds":[1001],"features":["VRMSX","BPFO"],"sampling":"daily"}'
preview=$(api -X POST -d "{\"spec\":$spec,\"limit\":5}" "${base}api/dataset/preview") || fail "dataset preview"
written=$(printf '%s' "$preview" | sed -E 's/.*"written":([0-9]+).*/\1/')
[ "$written" -gt 0 ] || fail "dataset preview is empty: $preview"
echo "dataset preview: $written daily rows"

kept_in() { [[ "$(api "${base}api/settings")" == *"\"api.password-place\":\"$1\""* ]]; }
kept_in "$store" || fail "the app does not see the credential store: $store"
if [ "${CI:-}" = true ]; then
  api -X PUT -d '{"api.base-url":"https://api.example.com/v1","api.password":"s3cret"}' "${base}api/settings" > /dev/null ||
    fail "save a password"
  kept_in "$store" || fail "the credential store does not work: $store"
  [ "$store" = file ] || ! grep s3cret "$data/settings.properties" || fail "the password is in the settings file"
  api -X PUT -d '{"api.base-url":""}' "${base}api/settings" > /dev/null || fail "forget the password"
fi
echo "place for a password: $store"

status=$(api "${base}api/status") || fail "status"
[[ "$status" == *'"question":true'* ]] || fail "the app does not ask whether it may look for new versions: $status"
if [ "${CI:-}" = true ]; then
  api -X PUT -d '{"enabled":"true"}' "${base}api/updates" > /dev/null || fail "agree to look for new versions"
  looked() { status=$(api "${base}api/status"); [[ "$status" == *'"lookedAt":"'* ]]; }
  wait_for 30 looked || fail "the app did not look for a new version: $status"
  # a refusal shows as well that the app reaches GitHub, whose hourly limit is shared by many build servers
  [[ "$status" == *'"failed":false'* ]] || grep -q 'the latest: the answer is HTTP 4' "$data/logs/collector-0.log" ||
    fail "GitHub could not be reached"
  echo "look for a new version: ${status#*'"updates":'}"
fi

if [ "$window" = true ] && [ "${CI:-}" = true ]; then
  api -X PUT -d '{"schedule.enabled":"true","ui.background":"true"}' "${base}api/settings" > /dev/null || fail "settings"
  close_window
  wait_for 10 hidden || fail "the window is still open after it was closed"
  sleep 2
  [ -z "$screenshot" ] || take_screenshot "${screenshot%.png}-background.png"
  ! ended "$first" || fail "the app ended although it has to go on in the background"
  api -X POST -d '{}' "${base}api/runs" > /dev/null || fail "start a collection in the background"
  sleep 1
  wait_for 60 collected || fail "collection in the background still running: $progress"
  case "$progress" in *'"lastStatus":"SUCCESS"'*) ;; *) fail "collection in the background: $progress" ;; esac
  launch > /dev/null 2>&1 &
  wait_for 30 ended $! || fail "a second start did not end by itself while the app was in the background"
  [ "$(cat "$data/instance.url")" = "$instance" ] || fail "a second start replaced the app in the background"
  wait_for 10 window_on_screen || fail "a second start did not bring the window back from the background"
  [ -z "$screenshot" ] || { sleep 2; take_screenshot "${screenshot%.png}-back.png"; }
  api -X PUT -d '{"schedule.enabled":"false","ui.background":"false"}' "${base}api/settings" > /dev/null || fail "settings"
  echo "closing with a daily collection: went on in the background, and came back"

  api -X POST -d "{\"spec\":$spec,\"format\":{\"separator\":\"comma\",\"decimal\":\".\"}}" "${base}api/dataset/save" \
    > "$data/saved.json" &
  save=$!
  wait_for 15 dialog_open || fail "there is no save dialog"
  try_to_close
  answered() { press_enter; sleep 1; ended "$save"; }
  wait_for 15 answered || fail "the save dialog did not close"
  case "$(cat "$data/saved.json")" in
    *'"saved":true'*) echo "save dialog: $(cat "$data/saved.json")" ;;
    *) fail "save dialog: $(cat "$data/saved.json")" ;;
  esac

  api -X PUT -d '{"demo.monitors":"100","demo.history-days":"3650"}' "${base}api/settings" > /dev/null || fail "settings"
  api -X POST -d '{}' "${base}api/runs" > /dev/null || fail "start a long collection"
  close_window
  wait_for 10 dialog_open || fail "closing the window during a collection did not ask first"
  press_escape
  in_window() { ! dialog_open; }
  wait_for 5 in_window || fail "the question did not go away"
  case "$(api "${base}api/progress")" in
    *'"running":true'*) echo "closing during a collection: asked first, and went on" ;;
    *) fail "the collection did not go on" ;;
  esac
  close_window
  wait_for 10 dialog_open || fail "closing the window again did not ask"
  press_quit
else
  close_window || fail "the window could not be closed"
fi
wait_for 30 ended "$first" || fail "the app is still running after its window was closed"
[ ! -e "$data/instance.url" ] || fail "the app did not end cleanly"
if [ "$window" = true ]; then
  [ "$(cat "$data/window.properties")" = "$place" ] || fail "the window's place: $(cat "$data/window.properties")"
fi
echo "closed: the app has ended"
rm -rf "$temp" 2>/dev/null || true # Windows may still hold the web view's cache
