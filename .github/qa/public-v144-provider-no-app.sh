#!/usr/bin/env bash
set -euo pipefail
# Fresh GitHub-hosted disposable VM only, no-app provider diagnostic.
stage() { echo "QA_INVENTORY_PROVIDER_NO_APP_PREFLIGHT=$1"; }
test "$#" = 1
stage HOSTED_LINUX
test "${GITHUB_ACTIONS:-}" = true
test "${GITHUB_RUN_ATTEMPT:-}" = 1
test "${GITHUB_EVENT_NAME:-}" = push
test "${RUNNER_OS:-}" = Linux
test "${RUNNER_ENVIRONMENT:-}" = github-hosted
test "$(id -u)" != 0
umask 077
export LC_ALL=C.UTF-8 PYTHONDONTWRITEBYTECODE=1
helper=.github/qa/public-v144-provider-no-app.py
stage PRIVATE_ROOT
tmp_parent="$(realpath -e -- "$RUNNER_TEMP")" || exit 2
test "$tmp_parent" = "$RUNNER_TEMP" || exit 2
parent_pin="$(stat -c '%d:%i:%u:%a' -- "$tmp_parent")" || exit 2
test "$parent_pin" = "${ORIGINAL_DIAG_PARENT_PIN:-}" || exit 2
root_arg="$1"
test ! -L "$root_arg" && test -d "$root_arg" || exit 2
root="$(realpath -e -- "$root_arg")" || exit 2
test "$root_arg" = "$root" || exit 2
case "$(basename "$root")" in inventory-original-upgrade-provider-diag-*) ;; *) exit 2;; esac
tmp_parent="$(realpath -e -- "$RUNNER_TEMP")" || exit 2
test "$(dirname "$root")" = "$tmp_parent" || exit 2
root_uid="$(id -u)" || exit 2
root_pin="$(stat -c '%d:%i:%u:%a' -- "$root")" || exit 2
[[ "$root_pin" =~ ^[0-9]+:[1-9][0-9]*:${root_uid}:700$ ]] || exit 2
test "$root_pin" = "${ORIGINAL_DIAG_ROOT_PIN:-}" || exit 2
QA_ROOT_PIN="$root_pin"; QA_ROOT_PARENT_PIN="$parent_pin"
export QA_ROOT_PIN QA_ROOT_PARENT_PIN
root_now() {
    local observed canonical parent current_parent
    test ! -L "$root" && test -d "$root" || return 1
    canonical="$(realpath -e -- "$root")" || return 1
    parent="$(realpath -e -- "$RUNNER_TEMP")" || return 1
    test "$canonical" = "$root" && test "$parent" = "$tmp_parent" || return 1
    current_parent="$(stat -c '%d:%i:%u:%a' -- "$tmp_parent")" || return 1
    test "$current_parent" = "$parent_pin" || return 1
    test "$(dirname "$root")" = "$tmp_parent" || return 1
    observed="$(stat -c '%d:%i:%u:%a' -- "$root")" || return 1
    test "$observed" = "$root_pin" && test ! -L "$root" || return 1
}
root_now || exit 2
serial=emulator-5562
pid=""
identity=""
avd=""
acl=""
kvm_pin=""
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
    listing="$(timeout 10s adb devices 2>/dev/null | head -c 8193)" || return 1
    test "${#listing}" -le 8192 || return 1
    rows="$(printf '%s\n' "$listing" | awk 'NR==1 {if ($0!="List of devices attached") exit 2; next} NF {if (NF!=2) exit 2; print $1 " " $2}')" || return 1
    printf '%s' "$rows"
}
owner_now() {
    local rows observed
    pid_owned || return 1
    rows="$(device_rows)" || return 1
    test "$rows" = "$serial device" || return 1
    observed="$(timeout 10s adb -s "$serial" emu avd name 2>/dev/null | head -c 8193)" || return 1
    test "${#observed}" -le 8192 || return 1
    observed="${observed//$'\r'/}"
    test "$observed" = "$avd"$'\nOK' || return 1
    rows="$(device_rows)" || return 1
    test "$rows" = "$serial device" || return 1
    pid_owned || return 1
}
cleanup() {
    status=$?
    trap - EXIT
    clean=true
    # Diagnostic receipts are fixed literals only and never affect the original predicates.
    local -a cleanup_observations=()
    cleanup_observation() { cleanup_observations+=("QA_INVENTORY_PROVIDER_NO_APP_CLEANUP_$1=$2"); }
    # Python exit3 explicitly means unresolved owned command/session/pipe cleanup.
    # Stop the exact known emulator if safe, but retain root and report HOLD.
    if test "$status" = 3; then clean=false; cleanup_observation ENTRY_NOT_UNRESOLVED_DRAIN NO; else cleanup_observation ENTRY_NOT_UNRESOLVED_DRAIN YES; fi
    if test "$status" = 0; then cleanup_observation ENTRY_SUCCESS YES; else cleanup_observation ENTRY_SUCCESS NO; fi
    cleanup_proc_diag() {
        local answer state start owner
        local -a fields=()
        answer="$(timeout 5s python3 "$helper" cleanup-observe "$pid" "$identity" "$root_uid" 2>/dev/null)" || answer=""
        mapfile -t fields <<< "$answer"
        state=UNREADABLE; start=UNKNOWN; owner=UNKNOWN
        if test "${#fields[@]}" = 3; then
            if [[ "${fields[0]}" =~ ^QA_INVENTORY_PROVIDER_NO_APP_CLEANUP_PROC_STATE=(ABSENT|Z|LIVE|OTHER|UNREADABLE)$ ]]; then
                state="${BASH_REMATCH[1]}"
                if [[ "${fields[1]}" =~ ^QA_INVENTORY_PROVIDER_NO_APP_CLEANUP_PROC_START_MATCH=(YES|NO|UNKNOWN)$ ]]; then
                    start="${BASH_REMATCH[1]}"
                    if [[ "${fields[2]}" =~ ^QA_INVENTORY_PROVIDER_NO_APP_CLEANUP_PROC_OWNER_MATCH=(YES|NO|UNKNOWN)$ ]]; then
                        owner="${BASH_REMATCH[1]}"
                    else state=UNREADABLE; start=UNKNOWN; fi
                else state=UNREADABLE; fi
            fi
        fi
        cleanup_observation PROC_STATE "$state"
        cleanup_observation PROC_START_MATCH "$start"
        cleanup_observation PROC_OWNER_MATCH "$owner"
    }
    if test -n "$pid"; then
        # No stale "owned" flag; the exact process+AVD+full serial admission
        # is rechecked immediately before an emu kill.
        if owner_now; then
            if timeout 10s adb -s "$serial" emu kill >/dev/null 2>&1; then cleanup_observation EMU_KILL YES; else clean=false; cleanup_observation EMU_KILL NO; fi
            cleanup_observation EMU_OWNER YES
        else cleanup_observation EMU_OWNER NO; fi
        for _ in $(seq 1 15); do
            if ! pid_owned; then break; fi
            sleep 1
        done
        if pid_owned; then
            if kill -TERM "$pid" 2>/dev/null; then cleanup_observation TERM YES; else clean=false; cleanup_observation TERM NO; fi
            for _ in $(seq 1 10); do
                if ! pid_owned; then break; fi
                sleep 1
            done
            if pid_owned; then
                if kill -KILL "$pid" 2>/dev/null; then cleanup_observation KILL YES; else clean=false; cleanup_observation KILL NO; fi
            fi
        fi
        # A live PID with missing/invalid starttime is unverified; never
        # wait on or signal it. Reap only after the child has exited.
        if ! test -e "/proc/$pid/stat"; then
            wait "$pid" 2>/dev/null || true
            cleanup_observation PROC_ABSENT YES
            cleanup_observation PROC_STATE ABSENT
            cleanup_observation PROC_START_MATCH UNKNOWN
            cleanup_observation PROC_OWNER_MATCH UNKNOWN
        elif ! pid_owned; then
            # Bash normally reaps exited children automatically. A remaining
            # /proc record is not an exact absent-process receipt.
            clean=false
            cleanup_observation PROC_ABSENT NO
            cleanup_observation PROC_REMAINING_IDENTITY NO
            cleanup_proc_diag
        else
            clean=false
            cleanup_observation PROC_ABSENT NO
            cleanup_observation PROC_REMAINING_IDENTITY YES
            cleanup_proc_diag
        fi
        for _ in $(seq 1 10); do
            rows="$(device_rows)" || { clean=false; cleanup_observation ROW_POLL NO; break; }
            if test -z "$rows"; then break; fi
            sleep 1
        done
        if rows="$(device_rows)"; then cleanup_observation FINAL_ROWS_READ YES; else clean=false; cleanup_observation FINAL_ROWS_READ NO; fi
        if test -n "$rows" || test -e "/proc/$pid/stat"; then clean=false; cleanup_observation FINAL_ROWS_PROC_EMPTY NO; else cleanup_observation FINAL_ROWS_PROC_EMPTY YES; fi
    fi
    if test -n "$acl"; then
        if root_now && test -c /dev/kvm && test ! -L /dev/kvm &&
           current_kvm="$(stat -c '%d:%i:%t:%T' -- /dev/kvm)" && test "$current_kvm" = "$kvm_pin" &&
           test -f "$acl" && test ! -L "$acl"; then
            if sudo -n setfacl --restore="$acl" >/dev/null 2>&1; then cleanup_observation ACL_RESTORE YES; else clean=false; cleanup_observation ACL_RESTORE NO; fi
            if ! getfacl --absolute-names /dev/kvm 2>/dev/null | cmp -s -- "$acl" -; then clean=false; cleanup_observation ACL_COMPARE NO; else cleanup_observation ACL_COMPARE YES; fi
            cleanup_observation ACL_PIN YES
        else clean=false; cleanup_observation ACL_PIN NO; fi
    fi
    # Do not even traverse a replacement directory. Recheck exact pinned
    # device/inode/owner/mode and canonical nonlink path before each operation.
    if test "$clean" = true && root_now; then
        if links="$(find -P "$root" -xdev -type l -print -quit)"; then cleanup_observation ROOT_LINK_SCAN YES; else clean=false; cleanup_observation ROOT_LINK_SCAN NO; fi
        if test "$clean" = true && test -z "$links" && root_now; then
            if timeout 30s rm -rf --one-file-system -- "$root"; then cleanup_observation ROOT_REMOVE YES; else clean=false; cleanup_observation ROOT_REMOVE NO; fi
            if test ! -e "$root" && test ! -L "$root"; then cleanup_observation ROOT_ABSENT YES; else clean=false; cleanup_observation ROOT_ABSENT NO; fi
            cleanup_observation ROOT_REMOVE_ADMISSION YES
        else
            clean=false
            cleanup_observation ROOT_REMOVE_ADMISSION NO
            if test -n "$links"; then cleanup_observation ROOT_LINK_PRESENT YES; else cleanup_observation ROOT_LINK_PRESENT NO; fi
        fi
        cleanup_observation ROOT_INITIAL_ADMISSION YES
    else
        if test "$clean" = true; then cleanup_observation ROOT_PRIOR_CLEAN YES; else cleanup_observation ROOT_PRIOR_CLEAN NO; fi
        clean=false
        cleanup_observation ROOT_INITIAL_ADMISSION NO
    fi
    printf '%s\n' "${cleanup_observations[@]}" || true
    if test "$clean" = true; then echo 'QA_INVENTORY_PROVIDER_NO_APP_CLEANUP=PASS'; else echo 'QA_INVENTORY_PROVIDER_NO_APP_CLEANUP=HOLD'; fi
    if test "$status" = 0 && test "$clean" = true; then
        echo 'QA_INVENTORY_PROVIDER_NO_APP_GATE=PASS'
        exit 0
    fi
    echo 'QA_INVENTORY_PROVIDER_NO_APP_GATE=HOLD'
    exit 2
}
trap cleanup EXIT
stage EMPTY_PRIVATE_ROOT
test -z "$(ls -A -- "$root")" || exit 2
test -z "${QA_READ_TOKEN+x}" && test -z "${GITHUB_TOKEN+x}" && test -z "${GH_TOKEN+x}" || exit 2
root_now || exit 2
stage KVM_DEVICE
test -c /dev/kvm
test ! -L /dev/kvm
if ! test -r /dev/kvm || ! test -w /dev/kvm; then
    stage KVM_ACL
    # Exact local device on a fresh GitHub-hosted disposable VM only.
    # Never use chmod or modify any other user/device/host setting.
    command -v setfacl >/dev/null
    command -v getfacl >/dev/null
    root_now || exit 2
    kvm_pin="$(stat -c '%d:%i:%t:%T' -- /dev/kvm)" || exit 2
    acl="$root/kvm.acl"
    getfacl --absolute-names /dev/kvm >"$acl" 2>/dev/null || exit 2
    test "$(stat -c '%d:%i:%t:%T' -- /dev/kvm)" = "$kvm_pin" || exit 2
    test -c /dev/kvm && test ! -L /dev/kvm || exit 2
    sudo -n setfacl -m "u:$(id -un):rw" /dev/kvm >/dev/null 2>&1
fi
stage KVM_ACCESS
test -w /dev/kvm
test -r /dev/kvm
stage SDK_ROOT
ANDROID_SDK_ROOT="$(realpath -e -- "${ANDROID_SDK_ROOT:-${ANDROID_HOME:?SDK unavailable}}")" || exit 2
export ANDROID_SDK_ROOT
export ANDROID_HOME="$ANDROID_SDK_ROOT"
test -d "$ANDROID_SDK_ROOT"
export ANDROID_AVD_HOME="$root/avd"
export ANDROID_USER_HOME="$root/user"
export ANDROID_EMULATOR_HOME="$ANDROID_USER_HOME"
stage AVD_ROOT
root_now || exit 2
mkdir -m 700 "$ANDROID_AVD_HOME" "$ANDROID_USER_HOME"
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
root_now || exit 2
timeout 8m "$sdk/sdkmanager" --sdk_root="$ANDROID_SDK_ROOT" --install emulator platform-tools "build-tools;34.0.0" "$image" </dev/null >/dev/null 2>&1
root_now || exit 2
stage SDK_EMULATOR
test -x "$ANDROID_SDK_ROOT/emulator/emulator"
stage SDK_ADB
test -x "$ANDROID_SDK_ROOT/platform-tools/adb"
export PATH="$ANDROID_SDK_ROOT/platform-tools:$PATH"
stage ADB_EMPTY
timeout 25s adb start-server >/dev/null 2>&1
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
image_root="$ANDROID_SDK_ROOT/system-images/android-34/google_apis/x86_64"
test -d "$image_root" && test ! -L "$image_root" || exit 2
test -f "$image_root/source.properties" && test ! -L "$image_root/source.properties" || exit 2
[ "$(grep -Ec '^Pkg\.Revision[[:space:]]*=[[:space:]]*14[[:space:]]*$' "$image_root/source.properties")" = 1 ] || exit 2
stage AVD_CREATE
root_now || exit 2
printf 'no\n' | timeout 60s "$sdk/avdmanager" create avd --name "$avd" --package "$image" --device "pixel_6" >/dev/null 2>&1
stage AVD_START
root_now || exit 2
"$ANDROID_SDK_ROOT/emulator/emulator" -avd "$avd" -port 5562 \
   -no-window -no-audio -no-snapshot -wipe-data -memory 3072 -gpu swiftshader_indirect \
   -camera-back none -camera-front none -no-boot-anim >/dev/null 2>&1 &
pid=$!
identity="$(pid_start)" || exit 2
stage AVD_BOOT
deadline=$((SECONDS+360))
boot=false
while test "$SECONDS" -lt "$deadline"; do
    pid_owned || exit 2
    if owner_now; then
        complete="$(timeout 15s adb -s "$serial" shell getprop sys.boot_completed | head -c 8193 | tr -d '\r')" || exit 2
        test "${#complete}" -le 8192 || exit 2
        if test "$complete" = 1 && test "$SECONDS" -lt "$deadline"; then boot=true; break; fi
    fi
    sleep 2
done
stage AVD_OWNED
test "$boot" = true && test "$SECONDS" -lt "$deadline" || exit 2
owner_now || exit 2
stage DEVICE_CONFIG
owned_effect() {
    owner_now || return 2
    timeout 15s adb -s "$serial" shell "$@" >/dev/null 2>&1 || return 2
}
owned_effect wm size 1080x1920 || exit 2
owned_effect wm density 360 || exit 2
owned_effect settings put system font_scale 1.0 || exit 2
owner_now || exit 2
stage EXACT_RUNTIME
root_now || exit 2
QA_OWNED_PID="$pid" QA_OWNED_STARTTIME="$identity" QA_OWNED_AVD="$avd" \
    python3 "$helper" "$root"
root_now || exit 2
echo QA_INVENTORY_PROVIDER_NO_APP_NO_APP_ARTIFACT_OR_RELEASE=PASS
