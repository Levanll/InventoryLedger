#!/usr/bin/env bash
set -euo pipefail
# The caller must already have created this exact fresh private temp root and
# downloaded the verified signed APK. Never run on the user's computer.
stage() { echo "QA_COMPAT_PREFLIGHT=$1"; }
stage HOSTED_LINUX
test "${GITHUB_ACTIONS:-}" = true
test "${RUNNER_OS:-}" = Linux
test "${RUNNER_ENVIRONMENT:-}" = github-hosted
stage PRIVATE_ROOT
root_arg="$1"
test ! -L "$root_arg" && test -d "$root_arg" || exit 2
root="$(realpath -e -- "$root_arg")" || exit 2
test "$root_arg" = "$root" || exit 2
case "$(basename "$root")" in inventory-original-upgrade-*) ;; *) exit 2;; esac
tmp_parent="$(realpath -e -- "$RUNNER_TEMP")" || exit 2
test "$(dirname "$root")" = "$tmp_parent" || exit 2
root_uid="$(id -u)" || exit 2
root_pin="$(stat -c '%d:%i:%u:%a' -- "$root")" || exit 2
[[ "$root_pin" =~ ^[0-9]+:[1-9][0-9]*:${root_uid}:700$ ]] || exit 2
test "$root_pin" = "${ORIGINAL_UPGRADE_ROOT_PIN:-}" || exit 2
root_now() {
    local observed canonical parent
    test ! -L "$root" && test -d "$root" || return 1
    canonical="$(realpath -e -- "$root")" || return 1
    parent="$(realpath -e -- "$RUNNER_TEMP")" || return 1
    test "$canonical" = "$root" && test "$parent" = "$tmp_parent" || return 1
    test "$(dirname "$root")" = "$tmp_parent" || return 1
    observed="$(stat -c '%d:%i:%u:%a' -- "$root")" || return 1
    test "$observed" = "$root_pin" && test ! -L "$root" || return 1
}
root_now || exit 2
serial=emulator-5562
pid=""
identity=""
avd=""
pid_start() {
    local line rest
    local -a fields
    [[ "$pid" =~ ^[1-9][0-9]*$ ]] || return 1
    IFS= read -r line < "/proc/$pid/stat" || return 1
    rest="${line##*) }"
    read -r -a fields <<< "$rest" || return 1
    [[ "${#fields[@]}" -ge 20 && "${fields[0]}" != Z && "${fields[19]}" =~ ^[1-9][0-9]*$ ]] || return 1
    printf '%s' "${fields[19]}"
}
pid_owned() {
    local current
    [[ "$identity" =~ ^[1-9][0-9]*$ ]] || return 1
    current="$(pid_start)" || return 1
    test "$current" = "$identity"
}
device_rows() {
    local listing rows
    listing="$(timeout 10s adb devices 2>/dev/null)" || return 1
    rows="$(printf '%s\n' "$listing" | awk 'NR==1 {if ($0!="List of devices attached") exit 2; next} NF {if (NF!=2) exit 2; print $1 " " $2}')" || return 1
    printf '%s' "$rows"
}
owner_now() {
    local rows observed
    pid_owned || return 1
    rows="$(device_rows)" || return 1
    test "$rows" = "$serial device" || return 1
    observed="$(timeout 10s adb -s "$serial" emu avd name 2>/dev/null)" || return 1
    observed="${observed//$'\r'/}"
    test "$observed" = "$avd"$'\nOK' || return 1
    rows="$(device_rows)" || return 1
    test "$rows" = "$serial device" || return 1
    pid_owned || return 1
}
owned_effect() {
    owner_now || return 2
    timeout 15s adb -s "$serial" shell "$@" >/dev/null || return 2
}
cleanup() {
    status=$?
    trap - EXIT
    clean=true
    if test -n "$pid"; then
        # No stale "owned" flag; the exact process+AVD+full serial admission
        # is rechecked immediately before an emu kill.
        if owner_now; then
            timeout 10s adb -s "$serial" emu kill >/dev/null 2>&1 || clean=false
        fi
        for _ in $(seq 1 15); do
            if ! pid_owned; then break; fi
            sleep 1
        done
        if pid_owned; then
            kill -TERM "$pid" 2>/dev/null || clean=false
            for _ in $(seq 1 10); do
                if ! pid_owned; then break; fi
                sleep 1
            done
            if pid_owned; then kill -KILL "$pid" 2>/dev/null || clean=false; fi
        fi
        # A live PID with missing/invalid starttime is unverified; never
        # wait on or signal it. Reap only after the child has exited.
        if ! test -e "/proc/$pid/stat"; then
            wait "$pid" 2>/dev/null || true
        elif ! pid_owned; then
            # Bash normally reaps exited children automatically. A remaining
            # /proc record is not an exact absent-process receipt.
            clean=false
        else
            clean=false
        fi
        for _ in $(seq 1 10); do
            rows="$(device_rows)" || { clean=false; break; }
            if test -z "$rows"; then break; fi
            sleep 1
        done
        rows="$(device_rows)" || clean=false
        if test -n "$rows" || test -e "/proc/$pid/stat"; then clean=false; fi
    fi
    # Do not even traverse a replacement directory. Recheck exact pinned
    # device/inode/owner/mode and canonical nonlink path before each operation.
    if test "$clean" = true && root_now; then
        links="$(find "$root" -type l -print -quit)" || clean=false
        if test "$clean" = true && test -z "$links" && root_now; then
            rm -rf -- "$root" || clean=false
            test ! -e "$root" && test ! -L "$root" || clean=false
        else
            clean=false
        fi
    else
        clean=false
    fi
    if test "$clean" = true; then echo 'QA_COMPAT_CLEANUP=PASS'; else echo 'QA_COMPAT_CLEANUP=HOLD'; fi
    if test "$status" = 0 && test "$clean" = true; then
        echo 'QA_COMPAT_GATE=PASS'
        exit 0
    fi
    echo 'QA_COMPAT_GATE=HOLD'
    exit 2
}
trap cleanup EXIT
stage SIGNED_INPUT
test -f "$root/signed.apk"
test -f "$root/old.apk"
test ! -L "$root/old.apk" || exit 2
test ! -L "$root/signed.apk" || exit 2
[[ "$4" =~ ^(6-(denied|allowed)|8-missing|10-(missing|denied|allowed))$ ]] || exit 2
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
ANDROID_SDK_ROOT="$(realpath -e -- "${ANDROID_SDK_ROOT:-${ANDROID_HOME:?SDK unavailable}}")" || exit 2
export ANDROID_SDK_ROOT
test -d "$ANDROID_SDK_ROOT"
export ANDROID_AVD_HOME="$root/avd"
stage AVD_ROOT
mkdir -m 700 "$ANDROID_AVD_HOME"
avd="inventory-original-$(basename "$root" | tr -cd 'a-zA-Z0-9')"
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
timeout 8m "$sdk/sdkmanager" --sdk_root="$ANDROID_SDK_ROOT" --install emulator platform-tools "build-tools;34.0.0" "$image" </dev/null >"$root/sdk.out" 2>&1
stage SDK_EMULATOR
test -x "$ANDROID_SDK_ROOT/emulator/emulator"
stage SDK_ADB
test -x "$ANDROID_SDK_ROOT/platform-tools/adb"
export PATH="$ANDROID_SDK_ROOT/platform-tools:$PATH"
stage ADB_EMPTY
timeout 25s adb start-server >/dev/null
rows="$(device_rows)" || exit 2
test -z "$rows" || exit 2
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
   -no-window -no-audio -no-snapshot -wipe-data -memory 3072 -gpu swiftshader_indirect \
   -camera-back none -camera-front none -no-boot-anim >"$root/emulator.out" 2>&1 &
pid=$!
identity="$(pid_start)" || exit 2
stage AVD_BOOT
deadline=$((SECONDS+360))
boot=false
while test "$SECONDS" -lt "$deadline"; do
    pid_owned || exit 2
    if owner_now; then
        complete="$(timeout 15s adb -s "$serial" shell getprop sys.boot_completed | tr -d '\r')" || exit 2
        if test "$complete" = 1; then boot=true; break; fi
    fi
    sleep 2
done
stage AVD_OWNED
test "$boot" = true || exit 2
owner_now || exit 2
stage DEVICE_CONFIG
owned_effect wm size 1080x1920 || exit 2
owned_effect wm density 360 || exit 2
owned_effect settings put system font_scale 1.0 || exit 2
owned_effect input keyevent KEYCODE_WAKEUP || exit 2
owned_effect wm dismiss-keyguard || exit 2
owner_now || exit 2
echo 'QA_COMPAT_OWNED_API34=PASS'
QA_OWNED_PID="$pid" QA_OWNED_STARTTIME="$identity" QA_OWNED_AVD="$avd" \
    python3 "$2" smoke "$3" "$root" --serial "$serial" --legacy "$4"
