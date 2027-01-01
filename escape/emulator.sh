#!/usr/bin/env bash
# Boot one disposable emulator on a hosted runner. Usage: bash escape/emulator.sh 34
set -euo pipefail
api=$1
# Android 8.1 has no 64-bit image with Google's apps.
tag=$([[ $api == 27 ]] && echo default || echo google_apis)
image="system-images/android-$api/$tag/x86_64"
sudo chown "$(id -u)" /dev/kvm
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" emulator platform-tools "${image//\//;}" \
    < <(yes 2>/dev/null) > sdk.log 2>&1 || { tail -c 2000 sdk.log; exit 1; }

export ANDROID_AVD_HOME="$RUNNER_TEMP/avds"
avd="$ANDROID_AVD_HOME/escape.avd"
mkdir -p "$avd"
printf 'avd.ini.encoding=UTF-8\npath=%s\ntarget=android-%s\n' "$avd" "${api%%.*}" > "$ANDROID_AVD_HOME/escape.ini"
# A small screen keeps software rendering quick enough to time things.
cat > "$avd/config.ini" <<INI
AvdId=escape
PlayStore.enabled=false
abi.type=x86_64
avd.ini.encoding=UTF-8
disk.dataPartition.size=4G
hw.cpu.arch=x86_64
hw.cpu.ncore=4
hw.gpu.enabled=yes
hw.keyboard=yes
hw.lcd.density=280
hw.lcd.height=1520
hw.lcd.width=720
hw.mainKeys=no
hw.ramSize=4096
image.sysdir.1=$image/
tag.id=$tag
vm.heapSize=256
INI

adb="$ANDROID_HOME/platform-tools/adb"
"$adb" start-server
nohup "$ANDROID_HOME/emulator/emulator" -avd escape -port 5554 -no-snapshot -no-boot-anim -no-window \
    -no-audio -no-metrics -accel on -gpu swiftshader > emulator.log 2>&1 &
pid=$!
for _ in {1..150}; do
    if ! kill -0 "$pid" 2>/dev/null; then
        echo '::error::The emulator exited during startup'
        tail -40 emulator.log
        exit 1
    fi
    boot=$("$adb" -s emulator-5554 shell getprop sys.boot_completed 2>/dev/null || true)
    [[ ${boot//$'\r'/} == 1 ]] && exit 0
    sleep 2
done
echo '::error::The emulator did not finish booting'
tail -40 emulator.log
exit 1
