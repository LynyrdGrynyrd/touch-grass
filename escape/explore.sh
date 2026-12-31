#!/usr/bin/env bash
# Temporary: find out which window commands each Android version really accepts.
set -u
adb="$ANDROID_HOME/platform-tools/adb -s emulator-5554"
out=$1; helpers=$2; mkdir -p "$out"
B=org.touchgrass.escape.blocked/org.touchgrass.escape.targets.Screen
A=org.touchgrass.escape.allowed/org.touchgrass.escape.targets.Screen
s() { echo "\$ $*"; timeout 60 $adb shell "$@" 2>&1 | head -${LINES_MAX:-60}; }
shot() { $adb exec-out screencap -p > "$out/$1.png"; }
tasks() { timeout 60 $adb shell dumpsys activity activities 2>&1 | grep -E "ResumedActivity|^ *(\* )?Task(Record)?\{|mWindowingMode|windowingMode|Stack #|mode=|bounds=" | cut -c1-220 | head -40; }
tid() { timeout 60 $adb shell dumpsys activity activities | tr -d '\r' | grep -oE "Task(Record)?\{[^}]*$1[^}]*\}" | grep -oE '#[0-9]+' | head -1 | tr -d '#'; }
reset() { s input keyevent HOME; s am force-stop org.touchgrass.escape.blocked; s am force-stop org.touchgrass.escape.allowed; sleep 1; }
for apk in "$helpers"/*.apk; do $adb install -r -t "$apk"; done
echo "== facts"; s getprop ro.build.fingerprint; s su 0 id; s getprop ro.product.manufacturer
s "pm list packages | grep -E 'chrome|dialer|browser|launcher|webview|telecom|incall|phone|quickstep'"
s "dumpsys package com.android.chrome | grep -E 'versionName|versionCode' | head -3"
s "pm list features | grep -E 'freeform|picture|split|multi'"
s "settings get secure notification_bubbles; settings get global notification_bubbles"
s "settings get secure navigation_mode"
s "cmd window tracing 2>&1 | head -2; cmd window help | grep -iE 'shell|multi|freeform|split|user-rot' "
LINES_MAX=120 s "wm shell help"
LINES_MAX=120 s "dumpsys activity service SystemUIService WMShell help"
s "cmd activity help | grep -iE -A2 'windowing|move-task|resize|display-id|task lock|split'"
s "cmd notification help | grep -iE 'bubble|post'"
s "cmd alarm help; cmd time_detector help | head -30"
s "cmd statusbar help | head -40"
shot home
echo "== split by windowingMode 3/4"; reset
s am start --windowingMode 3 -n $B; sleep 2; s am start --windowingMode 4 -n $A; sleep 3; tasks; shot split-mode
echo "== split by adjacent"; reset
s am start -n $A; sleep 2; s am start -f 0x10001000 -n $B; sleep 3; tasks; shot split-adjacent
echo "== split by shell"; reset
s am start -n $B; sleep 2; s am start -n $A; sleep 2; T=$(tid escape.blocked); echo "task $T"
s "wm shell splitscreen moveToSideStage $T 1"; sleep 3; tasks; shot split-shell
s "dumpsys activity service SystemUIService WMShell splitscreen moveToSideStage $T 1"; sleep 3; tasks; shot split-dumpsys
echo "== split by stack"; reset
s am start -n $B; sleep 2; s am start -n $A; sleep 2; T=$(tid escape.blocked); echo "task $T"
s "am stack list"; s "am stack move-task $T 3 true"; sleep 3; s am start -n $A; sleep 2; tasks; shot split-stack
echo "== lock"; reset
s "locksettings set-pin 1234"; s input keyevent SLEEP; sleep 2; s input keyevent WAKEUP; sleep 2; shot lock
s am start -n org.touchgrass.escape.blocked/org.touchgrass.escape.targets.LockScreen; sleep 3; shot lock-app; tasks
s "dumpsys window | grep -iE 'keyguard|showing' | head"
s "wm dismiss-keyguard"; sleep 1; s input text 1234; s input keyevent ENTER; sleep 2; shot unlocked; s "locksettings clear --old 1234"
echo "== bubble"; reset
s "pm grant org.touchgrass.escape.blocked android.permission.POST_NOTIFICATIONS"
s "settings put global notification_bubbles 1; settings put secure notification_bubbles 1"
s "cmd notification set_bubbles org.touchgrass.escape.blocked 1 0"
s "am broadcast -n org.touchgrass.escape.blocked/org.touchgrass.escape.targets.Poster --ez bubble true"; sleep 4; shot bubble
s "dumpsys notification --noredact | grep -iE 'bubble' | head -30"
echo "== pip"; reset
s am start --ez pip true -n $B; sleep 2; s input keyevent HOME; sleep 3; tasks; shot pip
echo "== chrome"; reset
s "echo 'chrome --disable-fre --no-first-run --no-default-browser-check --ignore-certificate-errors' > /data/local/tmp/chrome-command-line"
s "am start -a android.intent.action.VIEW -d https://example.com com.android.chrome"; sleep 15; shot chrome; tasks
echo "== dialer"; reset
s "am start -a android.intent.action.DIAL -d tel:5551234"; sleep 4; shot dialer; tasks
s "am start -a com.android.phone.EmergencyDialer.DIAL"; sleep 4; shot emergency; tasks
echo "== recents"; s am start -n $B; sleep 2; s input keyevent HOME; sleep 2; s input keyevent APP_SWITCH; sleep 3; shot recents
echo "== freeform"; s input keyevent HOME
s "settings put global enable_freeform_support 1; settings put global force_resizable_activities 1; settings put global development_settings_enabled 1"
$adb reboot; sleep 20; timeout 200 $adb wait-for-device; for i in {1..90}; do [[ $($adb shell getprop sys.boot_completed | tr -d '\r') == 1 ]] && break; sleep 2; done; sleep 15
s "wm dismiss-keyguard"; s am start --windowingMode 5 -n $B; sleep 3; tasks; shot freeform
s "dumpsys window | grep -iE 'freeform' | head"
