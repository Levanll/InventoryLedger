#!/usr/bin/env bash
set -euo pipefail
# Fresh GitHub-hosted disposable VM only. Local debug app/test APKs; synthetic full InventoryScreen journal route, no private artifacts.
stage() { echo "QA_ITEM_JOURNAL_INVENTORY_INTEGRATION_PREFLIGHT=$1"; }
test "$#" = 1
stage HOSTED_LINUX
test "${GITHUB_ACTIONS:-}" = true
test "${GITHUB_RUN_ATTEMPT:-}" = 1
test "${GITHUB_EVENT_NAME:-}" = push
test "${RUNNER_OS:-}" = Linux
test "${RUNNER_ENVIRONMENT:-}" = github-hosted
runner_uid="$(id -u)" || exit 2
[[ "$runner_uid" =~ ^[1-9][0-9]*$ ]] || exit 2
umask 077
export LC_ALL=C.UTF-8 PYTHONDONTWRITEBYTECODE=1
stage PRIVATE_ROOT
tmp_parent="$(realpath -e -- "$RUNNER_TEMP")" || exit 2
test "$tmp_parent" = "$RUNNER_TEMP" || exit 2
parent_pin="$(stat -c '%d:%i:%u:%a' -- "$tmp_parent")" || exit 2
test "$parent_pin" = "${JOURNAL_INVENTORY_INTEGRATION_PARENT_PIN:-}" || exit 2
root_arg="$1"
test ! -L "$root_arg" && test -d "$root_arg" || exit 2
root="$(realpath -e -- "$root_arg")" || exit 2
test "$root_arg" = "$root" || exit 2
root_name="$(basename -- "$root")" || exit 2
[[ "$root_name" =~ ^inventory-journal-integration-[a-zA-Z0-9]{8}$ ]] || exit 2
tmp_parent="$(realpath -e -- "$RUNNER_TEMP")" || exit 2
observed_parent="$(dirname -- "$root")" || exit 2
test "$observed_parent" = "$tmp_parent" || exit 2
root_uid="$(id -u)" || exit 2
test "$root_uid" = "$runner_uid" || exit 2
root_pin="$(stat -c '%d:%i:%u:%a' -- "$root")" || exit 2
[[ "$root_pin" =~ ^[0-9]+:[1-9][0-9]*:${root_uid}:700$ ]] || exit 2
test "$root_pin" = "${JOURNAL_INVENTORY_INTEGRATION_ROOT_PIN:-}" || exit 2
QA_ROOT_PIN="$root_pin"; QA_ROOT_PARENT_PIN="$parent_pin"
export QA_ROOT_PIN QA_ROOT_PARENT_PIN
root_now() {
    local observed canonical parent current_parent observed_parent
    test ! -L "$root" && test -d "$root" || return 1
    canonical="$(realpath -e -- "$root")" || return 1
    parent="$(realpath -e -- "$RUNNER_TEMP")" || return 1
    test "$canonical" = "$root" && test "$parent" = "$tmp_parent" || return 1
    current_parent="$(stat -c '%d:%i:%u:%a' -- "$tmp_parent")" || return 1
    test "$current_parent" = "$parent_pin" || return 1
    observed_parent="$(dirname -- "$root")" || return 1
    test "$observed_parent" = "$tmp_parent" || return 1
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
runtime_started=false
runtime_terminal=""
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
    cleanup_observation() { cleanup_observations+=("QA_ITEM_JOURNAL_INVENTORY_INTEGRATION_CLEANUP_$1=$2"); }
    # Python exit3 explicitly means unresolved owned command/session/pipe cleanup.
    # Stop the exact known emulator if safe, but retain root and report HOLD.
    if test "$status" = 3; then clean=false; cleanup_observation ENTRY_NOT_UNRESOLVED_DRAIN NO; else cleanup_observation ENTRY_NOT_UNRESOLVED_DRAIN YES; fi
    if test "$runtime_started" = true; then
        # Only an explicitly observed runtime return 0/2 admits scratch
        # cleanup, and only with an expected overall shell terminal status.
        # Interrupted/unknown/aborted runtime is not a clean drain witness.
        case "$runtime_terminal:$status" in
            0:0|0:2|2:2) cleanup_observation RUNTIME_TERMINAL_ADMITTED YES ;;
            *) clean=false; cleanup_observation RUNTIME_TERMINAL_ADMITTED NO ;;
        esac
    fi
    if test "$status" = 0; then cleanup_observation ENTRY_SUCCESS YES; else cleanup_observation ENTRY_SUCCESS NO; fi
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
        elif ! pid_owned; then
            # Bash normally reaps exited children automatically. A remaining
            # /proc record is not an exact absent-process receipt.
            clean=false
            cleanup_observation PROC_ABSENT NO
            cleanup_observation PROC_REMAINING_IDENTITY NO
        else
            clean=false
            cleanup_observation PROC_ABSENT NO
            cleanup_observation PROC_REMAINING_IDENTITY YES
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
    if test "$clean" = true; then echo 'QA_ITEM_JOURNAL_INVENTORY_INTEGRATION_CLEANUP=PASS'; else echo 'QA_ITEM_JOURNAL_INVENTORY_INTEGRATION_CLEANUP=HOLD'; fi
    if test "$status" = 0 && test "$clean" = true; then
        echo 'QA_ITEM_JOURNAL_INVENTORY_INTEGRATION_GATE=PASS'
        exit 0
    fi
    echo 'QA_ITEM_JOURNAL_INVENTORY_INTEGRATION_GATE=HOLD'
    exit 2
}
trap cleanup EXIT
stage DEBUG_APK_PAIR
test -z "${QA_READ_TOKEN+x}" && test -z "${GH_TOKEN+x}" && test -z "${GITHUB_TOKEN+x}" || exit 2
root_now || exit 2
observed="$(ls -A -- "$root")" || exit 2
test "$observed" = "$(printf 'app.apk\ntest.apk')" || exit 2
for file in "$root/app.apk" "$root/test.apk"; do test -f "$file" && test ! -L "$file" || exit 2; done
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
    observed="$(stat -c '%d:%i:%t:%T' -- /dev/kvm)" || exit 2
    test "$observed" = "$kvm_pin" || exit 2
    test -c /dev/kvm && test ! -L /dev/kvm || exit 2
    runner_name="$(id -un)" || exit 2
    [[ "$runner_name" =~ ^[a-zA-Z_][a-zA-Z0-9_.-]*$ ]] || exit 2
    sudo -n setfacl -m "u:$runner_name:rw" /dev/kvm >/dev/null 2>&1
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
name_fragment="$(printf '%s' "$root_name" | tr -cd 'a-zA-Z0-9')" || exit 2
[[ "$name_fragment" =~ ^[a-zA-Z0-9]+$ ]] || exit 2
avd="inventory-journal-$name_fragment"
image="system-images;android-34;google_apis;x86_64"
stage SDK_CMDLINE_PAIR
sdk=""
# Exact known candidates from earlier successful API34 hosted QA. Require
# both official regular executables to resolve together under this SDK.
for candidate in "$ANDROID_SDK_ROOT/cmdline-tools/latest/bin" \
                 "$ANDROID_SDK_ROOT/cmdline-tools/12.0/bin" \
                 "$ANDROID_SDK_ROOT/tools/bin"; do
    if ! test -d "$candidate"; then continue; fi
    dir="$(realpath -e -- "$candidate")" || exit 2
    case "$dir" in "$ANDROID_SDK_ROOT"/cmdline-tools/*/bin|"$ANDROID_SDK_ROOT"/tools/bin) ;; *) continue;; esac
    if test -f "$dir/sdkmanager" && test -x "$dir/sdkmanager" &&
       test -f "$dir/avdmanager" && test -x "$dir/avdmanager"; then
        sdk_real="$(realpath -e -- "$dir/sdkmanager")" || exit 2
        avd_real="$(realpath -e -- "$dir/avdmanager")" || exit 2
        if test "$sdk_real" = "$dir/sdkmanager" && test "$avd_real" = "$dir/avdmanager"; then
            sdk="$dir"
            break
        fi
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
test -d "$ANDROID_SDK_ROOT/system-images/android-34/google_apis/x86_64"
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
stage DEVICE_PREFLIGHT
shell_read() {
    owner_now || return 2
    timeout 15s adb -s "$serial" shell "$@" 2>/dev/null | head -c 2097153
}
shell_effect() {
    owner_now || return 2
    timeout 20s adb -s "$serial" shell "$@" >/dev/null 2>&1 || return 2
    owner_now
}
observed="$(shell_read id -u | tr -d '\r')" || exit 2
test "$observed" = 2000
observed="$(shell_read am get-current-user | tr -d '\r')" || exit 2
test "$observed" = 0
observed="$(shell_read getprop ro.build.version.sdk | tr -d '\r')" || exit 2
test "$observed" = 34
observed="$(shell_read getprop ro.product.model | tr -d '\r')" || exit 2
test "$observed" = sdk_gphone64_x86_64
observed="$(shell_read getprop ro.hardware | tr -d '\r')" || exit 2
test "$observed" = ranchu
observed="$(shell_read getprop ro.build.fingerprint | tr -d '\r')" || exit 2
test "$observed" = google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys
shell_effect wm size 1080x1920
shell_effect wm density 160
shell_effect settings put system font_scale 1.0
shell_effect cmd connectivity airplane-mode enable
shell_effect svc wifi disable
shell_effect svc data disable
shell_effect settings put global mobile_data 0

# Read-only exact bounded profile witness on the owned default display.
# No repair or follow-up write if the test fails to restore its profile.
profile_state() {
    owner_now || return 2
    {
        shell_read wm size || exit 2
        printf '\0'
        shell_read wm density || exit 2
        printf '\0'
        shell_read settings get system font_scale || exit 2
    } | python3 -c 'import re,sys
raw=sys.stdin.buffer.read(1025)
assert 0<len(raw)<=1024
parts=raw.split(bytes((0,)))
assert len(parts)==3
def rows(b):
    assert 0<len(b)<=256
    s=b.decode("ascii","strict")
    assert all(ord(c)>=32 or c in "\r\n" for c in s) and all(ord(c)<=126 for c in s)
    if "\r" in s:
        q=s.replace("\r\n","")
        assert "\r" not in q and "\n" not in q
        s=s.replace("\r\n","\n")
    assert s.endswith("\n")
    return s[:-1].split("\n")
size,density,font=map(rows,parts)
assert len(size) in (1,2) and re.fullmatch(r"Physical size: [1-9][0-9]{0,4}x[1-9][0-9]{0,4}",size[0])
assert size[-1]==("Physical size: 1080x1920" if len(size)==1 else "Override size: 1080x1920")
assert len(density) in (1,2) and re.fullmatch(r"Physical density: [1-9][0-9]{0,3}",density[0])
assert density[-1]==("Physical density: 160" if len(density)==1 else "Override density: 160")
assert font==["1.0"]
# Baseline and readback compare all canonical rows, not only the override.
print("\n".join(size+density+font))' 2>/dev/null || return 2
    owner_now || return 2
}
baseline_profile="$(profile_state)" || exit 2
echo QA_ITEM_JOURNAL_INVENTORY_INTEGRATION_ORIGINAL_PROFILE=PASS

offline_state() {
    local observed
    root_now || return 2
    observed="$(shell_read settings get global airplane_mode_on | tr -d '\r')" || return 2
    test "$observed" = 1 || return 2
    observed="$(shell_read settings get global mobile_data | tr -d '\r')" || return 2
    test "$observed" = 0 || return 2
    shell_read cmd wifi status >"$root/wifi.txt" || return 2
    shell_read dumpsys connectivity >"$root/network.txt" || return 2
    python3 - "$root/wifi.txt" "$root/network.txt" 2>/dev/null <<'PY'
import pathlib,re,sys
def reserved_lines(raw,key):
    # Strict exact LF or uniform CRLF framing. Python splitlines() accepts
    # many control/Unicode separators; these cannot enter the evidence parser.
    malformed="<malformed_reserved_header>"
    if type(raw) is not str:return [malformed]
    if any((ord(c)<32 and c not in "\t\n\r") or 127<=ord(c)<=159 or c in "\u2028\u2029" for c in raw):
        return [malformed]
    if "\r" in raw:
        residual=raw.replace("\r\n","")
        if "\r" in residual or "\n" in residual:return [malformed]
        lines=raw.split("\r\n")
    else:lines=raw.split("\n")
    def compact(line):return re.sub(r"[^a-z0-9]","",line.casefold())
    found=[]
    compacted=[compact(line) for line in lines]
    for i,normalized in enumerate(compacted):
        if normalized.startswith(key):found.append(lines[i].strip(" \t"))
        elif normalized and key.startswith(normalized):
            # Scan every relevant fragment, not an arbitrary number of
            # following lines. Empty rows consume input positions, each
            # nonempty matching fragment consumes finite key length.
            joined=normalized
            for j in range(i+1,len(compacted)):
                part=compacted[j]
                if not part:continue
                joined+=part
                if joined.startswith(key) or not key.startswith(joined):break
            # Split or even standalone partial reserved prefixes are
            # malformed; no competing partial header may be ignored.
            # Stop at the first such witness, no quadratic rescanning.
            return [malformed]
    return found
def read(p):
    b=pathlib.Path(p).read_bytes()
    assert 0<len(b)<=2097152
    return b.decode("utf-8","strict")
assert reserved_lines(read(sys.argv[1]),"wifiis")==["Wifi is disabled"]
assert reserved_lines(read(sys.argv[2]),"activedefaultnetwork")==["Active default network: none"]
PY
}
stage OFFLINE
for _ in $(seq 1 30); do
    if offline_state; then sleep 1; offline_state && break; fi
    sleep 1
done
offline_state || exit 2
sleep 1
offline_state || exit 2
echo QA_ITEM_JOURNAL_INVENTORY_INTEGRATION_OFFLINE=PASS

stage NO_APP
for suffix in "" .test .debug .debug.test .next .next.test .next.debug .next.debug.test; do
    owner_now || exit 2
    listed="$(shell_read pm list packages -u --user 0 "cn.levanll.inventory$suffix")" || exit 2
    test -z "$listed" || exit 2
done
offline_state || exit 2
echo QA_ITEM_JOURNAL_INVENTORY_INTEGRATION_ABSENCE=PASS

stage LOCAL_DEBUG_INSTALL
for file in app.apk test.apk; do
    owner_now || exit 2
    offline_state || exit 2
    out="$(timeout 60s adb -s "$serial" install "$root/$file" 2>/dev/null)" || exit 2
    out="${out//$'\r'/}"
    case "$out" in Success|$'Performing Streamed Install\nSuccess') ;; *) exit 2;; esac
done
owner_now || exit 2
offline_state || exit 2
echo QA_ITEM_JOURNAL_INVENTORY_INTEGRATION_DEBUG_INSTALL=PASS

stage INSTALLED_IDENTITY
root_now || exit 2
owner_now || exit 2
offline_state || exit 2
# Exact two installed packages, UID distinct; no extra prefix/Next/debug alias.
uid_pair="$(shell_read pm list packages -U --user 0 cn.levanll.inventory | python3 -c 'import re,sys
raw=sys.stdin.buffer.read()
assert 0<len(raw)<=8192
s=raw.decode("ascii","strict")
if "\r" in s:
    assert "\r" not in s.replace("\r\n","") and "\n" not in s.replace("\r\n","")
    s=s.replace("\r\n","\n")
assert s.endswith("\n")
rows=s[:-1].split("\n")
assert len(rows)==2
seen={}
for row in rows:
    m=re.fullmatch(r"package:(cn\.levanll\.inventory(?:\.test)?) uid:([1-9][0-9]{4})",row)
    assert m and m[1] not in seen
    seen[m[1]]=int(m[2])
assert set(seen)=={"cn.levanll.inventory","cn.levanll.inventory.test"}
a,b=seen["cn.levanll.inventory"],seen["cn.levanll.inventory.test"]
assert 10000<=a<=19999 and 10000<=b<=19999 and a!=b
print("DISTINCT")' 2>/dev/null)" || exit 2
test "$uid_pair" = DISTINCT || exit 2
for pkg in cn.levanll.inventory cn.levanll.inventory.test; do
    owner_now || exit 2
    offline_state || exit 2
    line="$(shell_read pm path --user 0 "$pkg" | tr -d '\r')" || exit 2
    [[ "$line" =~ ^package:/data/app/~~[A-Za-z0-9_=-]+/(cn\.levanll\.inventory(\.test)?)-[A-Za-z0-9_=-]+/base\.apk$ ]] || exit 2
    test "${BASH_REMATCH[1]}" = "$pkg" || exit 2
    path="${line#package:}"
    hashline="$(shell_read sha256sum "$path" | tr -d '\r')" || exit 2
    if test "$pkg" = cn.levanll.inventory; then local_apk="$root/app.apk"; else local_apk="$root/test.apk"; fi
    local_hash="$(sha256sum "$local_apk" | cut -d' ' -f1)" || exit 2
    [[ "$local_hash" =~ ^[0-9a-f]{64}$ ]] || exit 2
    test "$hashline" = "$local_hash  $path" || exit 2
done
owner_now || exit 2
offline_state || exit 2
echo QA_ITEM_JOURNAL_INVENTORY_INTEGRATION_INSTALLED_EXACT_BYTES_DISTINCT_UID=PASS

stage INVENTORY_JOURNAL_ROUTE
root_now || exit 2
runtime_started=true
# Exact same one-run instrumentation argv is inside the pinned bounded
# helper; no raw result is written/logged. Known fully settled test failure
# returns 2; unknown returns sticky 3 and retains scratch. No retry.
owner_now || exit 2
offline_state || exit 2
if python3 -I .github/qa/journal-inventory-integration-instrument-v1.py; then
    observed_terminal=0
else
    observed_terminal=$?
fi
case "$observed_terminal" in
    0|2) ;;
    *) runtime_terminal=3; exit 3;;
esac
# A settled test failure is removable only when actual baseline settings
# are restored. Unknown or unreadable settings keep sticky HOLD and root.
if ! owner_now || ! offline_state || ! root_now; then
    runtime_terminal=3
    echo QA_ITEM_JOURNAL_INVENTORY_INTEGRATION_RESTORE_PROFILE=HOLD
    exit 3
fi
restored_profile="$(profile_state)" || { runtime_terminal=3; echo QA_ITEM_JOURNAL_INVENTORY_INTEGRATION_RESTORE_PROFILE=HOLD; exit 3; }
if test "$restored_profile" != "$baseline_profile"; then
    runtime_terminal=3
    echo QA_ITEM_JOURNAL_INVENTORY_INTEGRATION_RESTORE_PROFILE=HOLD
    exit 3
fi
owner_now || { runtime_terminal=3; exit 3; }
echo QA_ITEM_JOURNAL_INVENTORY_INTEGRATION_RESTORE_PROFILE=PASS
runtime_terminal="$observed_terminal"
if test "$runtime_terminal" = 2; then exit 2; fi
echo QA_ITEM_JOURNAL_INVENTORY_INTEGRATION_ACTUAL_MATRIX=PASS
echo QA_ITEM_JOURNAL_INVENTORY_INTEGRATION_NO_ARTIFACT_OR_RELEASE=PASS
