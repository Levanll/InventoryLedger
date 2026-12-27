#!/usr/bin/env bash
set -euo pipefail
# The caller must already have created this exact fresh private temp root and
# downloaded the verified signed APK. Never run on the user's computer.
stage() { echo "QA_SIGNED_SMOKE_PREFLIGHT=$1"; }
stage HOSTED_LINUX
test "${GITHUB_ACTIONS:-}" = true
test "${RUNNER_OS:-}" = Linux
test "${RUNNER_ENVIRONMENT:-}" = github-hosted
stage PRIVATE_ROOT
root="$(realpath -e -- "$1")"
case "$(basename "$root")" in next-signed-smoke-*) ;; *) exit 2;; esac
test "$(dirname "$root")" = "$(realpath -e -- "$RUNNER_TEMP")"
serial=emulator-5562
pid=""
identity=""
owned=false
avd=""
cleanup() {
    status=$?
    trap - EXIT
    clean=true
    if test -n "$pid"; then
        # Only the exact started process/known AVD, never a broad kill.
        if test "$owned" = true && timeout 10s adb -s "$serial" get-state >/dev/null 2>&1; then
            observed="$(timeout 10s adb -s "$serial" emu avd name 2>/dev/null | head -n1 | tr -d '\r' || true)"
            if test "$observed" = "$avd"; then
                timeout 10s adb -s "$serial" emu kill >/dev/null 2>&1 || clean=false
            else
                clean=false
            fi
        fi
        for _ in $(seq 1 15); do
            test ! -e "/proc/$pid/stat" && break
            sleep 1
        done
        if test -e "/proc/$pid/stat"; then
            current="$(awk '{print $22}' "/proc/$pid/stat" 2>/dev/null || true)"
            if test -n "$identity" && test "$current" = "$identity"; then
                kill -TERM "$pid" 2>/dev/null || true
                for _ in $(seq 1 10); do
                    test ! -e "/proc/$pid/stat" && break
                    sleep 1
                done
                if test -e "/proc/$pid/stat"; then
                    current="$(awk '{print $22}' "/proc/$pid/stat" 2>/dev/null || true)"
                    if test "$current" = "$identity"; then kill -KILL "$pid" 2>/dev/null || true; fi
                fi
            fi
        fi
        if ! test -e "/proc/$pid/stat" || test "$(awk '{print $3}' "/proc/$pid/stat" 2>/dev/null || true)" = Z; then
            wait "$pid" 2>/dev/null || true
        else
            clean=false
        fi
        # Check no residual exact serial, irrespective of process return.
        for _ in $(seq 1 10); do
            listing="$(timeout 10s adb devices 2>/dev/null)" || { clean=false; break; }
            if ! awk 'NR>1 {print $1}' <<< "$listing" | grep -Fxq "$serial"; then break; fi
            sleep 1
        done
        listing="$(timeout 10s adb devices 2>/dev/null)" || clean=false
        if awk 'NR>1 {print $1}' <<< "$listing" | grep -Fxq "$serial"; then clean=false; fi
        if test -e "/proc/$pid/stat"; then clean=false; fi
    fi
    # Root cleanup only when exact process and serial are absent and tree has
    # no symbolic links. AVD internal links would mean HOLD, no recursive delete.
    links="$(find "$root" -type l -print -quit)" || clean=false
    if test "$clean" = true && test "$(realpath -e -- "$root")" = "$root" \
       && test "$(dirname "$root")" = "$(realpath -e -- "$RUNNER_TEMP")" \
       && test -z "$links"; then
        rm -rf -- "$root"
        test ! -e "$root" || clean=false
    else
        clean=false
    fi
    if test "$clean" = true; then echo 'QA_NEXT_UPGRADE_CLEANUP=PASS'; else echo 'QA_NEXT_UPGRADE_CLEANUP=HOLD'; fi
    if test "$status" = 0 && test "$clean" = true; then
        echo 'QA_NEXT_UPGRADE_GATE=PASS'
        exit 0
    fi
    echo 'QA_NEXT_UPGRADE_GATE=HOLD'
    exit 2
}
trap cleanup EXIT
stage SIGNED_INPUT
test -f "$root/signed.apk"
test -f "$root/old.apk"
test -z "${QA_READ_TOKEN:-}"
stage KVM_DEVICE
test -c /dev/kvm
test ! -L /dev/kvm
if ! test -r /dev/kvm || ! test -w /dev/kvm; then
    stage KVM_ACL
    # Exact local device on a fresh GitHub-hosted disposable VM only.
    # Never use chmod or modify any other user/device/host setting.
    command -v setfacl >/dev/null
    sudo -n setfacl -m "u:$(id -un):rw" /dev/kvm >/dev/null 2>&1
fi
stage KVM_ACCESS
test -w /dev/kvm
test -r /dev/kvm
stage SDK_ROOT
export ANDROID_SDK_ROOT="$(realpath -e -- "${ANDROID_SDK_ROOT:-${ANDROID_HOME:?SDK unavailable}}")"
test -d "$ANDROID_SDK_ROOT"
export ANDROID_AVD_HOME="$root/avd"
stage AVD_ROOT
mkdir -m 700 "$ANDROID_AVD_HOME"
avd="next-signed-$(basename "$root" | tr -cd 'a-zA-Z0-9')"
image="system-images;android-34;google_apis;x86_64"
stage SDK_CMDLINE_PAIR
sdk=""
# Exact known candidates from earlier successful API34 hosted QA. Require
# both official regular executables to resolve together under this SDK.
for candidate in "$ANDROID_SDK_ROOT/cmdline-tools/latest/bin" \
                 "$ANDROID_SDK_ROOT/cmdline-tools/12.0/bin" \
                 "$ANDROID_SDK_ROOT/tools/bin"; do
    if ! test -d "$candidate"; then continue; fi
    dir="$(realpath -e -- "$candidate")"
    case "$dir" in "$ANDROID_SDK_ROOT"/cmdline-tools/*/bin|"$ANDROID_SDK_ROOT"/tools/bin) ;; *) continue;; esac
    if test -f "$dir/sdkmanager" && test -x "$dir/sdkmanager" &&
       test "$(realpath -e -- "$dir/sdkmanager")" = "$dir/sdkmanager" &&
       test -f "$dir/avdmanager" && test -x "$dir/avdmanager" &&
       test "$(realpath -e -- "$dir/avdmanager")" = "$dir/avdmanager"; then
        sdk="$dir"
        break
    fi
done
test -n "$sdk"
stage SDKMANAGER
test -f "$sdk/sdkmanager"
test -x "$sdk/sdkmanager"
stage AVDMANAGER
test -f "$sdk/avdmanager"
test -x "$sdk/avdmanager"
# Earlier successful hosted API34 QA installed these exact official packages
# before checking emulator and adb. Missing emulator on a fresh VM is normal.
stage SDK_PACKAGE_INSTALL
timeout 8m "$sdk/sdkmanager" --sdk_root="$ANDROID_SDK_ROOT" --install emulator platform-tools "$image" </dev/null >"$root/sdk.out" 2>&1
stage SDK_EMULATOR
test -x "$ANDROID_SDK_ROOT/emulator/emulator"
stage SDK_ADB
test -x "$ANDROID_SDK_ROOT/platform-tools/adb"
export PATH="$ANDROID_SDK_ROOT/platform-tools:$PATH"
stage ADB_EMPTY
timeout 25s adb start-server >/dev/null
test "$(timeout 10s adb devices | tail -n +2 | sed '/^[[:space:]]*$/d')" = ""
# Port ownership checked before launching, then via AVD name/serial.
stage PORTS_FREE
python3 - <<'PY'
import socket
for p in (5562,5563):
    with socket.socket() as s:
        s.bind(("127.0.0.1",p))
PY
stage SDK_IMAGE
test -d "$ANDROID_SDK_ROOT/system-images/android-34/google_apis/x86_64"
stage AVD_CREATE
printf 'no\n' | timeout 60s "$sdk/avdmanager" create avd --name "$avd" --package "$image" --device "pixel_6" >"$root/avd.out" 2>&1
stage AVD_START
"$ANDROID_SDK_ROOT/emulator/emulator" -avd "$avd" -port 5562 \
   -no-window -no-audio -no-snapshot -wipe-data -gpu swiftshader_indirect \
   -camera-back none -camera-front none -no-boot-anim >"$root/emulator.out" 2>&1 &
pid=$!
identity="$(awk '{print $22}' "/proc/$pid/stat")"
stage AVD_BOOT
deadline=$((SECONDS+360))
while test "$SECONDS" -lt "$deadline"; do
    if test ! -e "/proc/$pid/stat"; then exit 2; fi
    if timeout 10s adb -s "$serial" get-state >/dev/null 2>&1; then
        observed="$(timeout 10s adb -s "$serial" emu avd name 2>/dev/null | head -n1 | tr -d '\r' || true)"
        if test "$observed" = "$avd"; then
            owned=true
            if test "$(timeout 15s adb -s "$serial" shell getprop sys.boot_completed | tr -d '\r')" = 1; then break; fi
        fi
    fi
    sleep 2
done
stage AVD_OWNED
test "$owned" = true
test "$(timeout 15s adb -s "$serial" shell getprop sys.boot_completed | tr -d '\r')" = 1
test "$(timeout 10s adb devices | awk 'NR>1 && $2=="device" {print $1}')" = "$serial"
stage DEVICE_CONFIG
timeout 15s adb -s "$serial" shell wm size 1080x1920 >/dev/null
timeout 15s adb -s "$serial" shell wm density 360 >/dev/null
timeout 15s adb -s "$serial" shell settings put system font_scale 1.0 >/dev/null
timeout 15s adb -s "$serial" shell input keyevent KEYCODE_WAKEUP >/dev/null
timeout 15s adb -s "$serial" shell wm dismiss-keyguard >/dev/null
echo 'QA_SIGNED_SMOKE_OWNED_API34=PASS'
python3 "$2" smoke "$3" "$root" --serial "$serial"
