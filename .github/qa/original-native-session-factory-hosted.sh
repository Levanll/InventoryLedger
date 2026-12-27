#!/usr/bin/env bash
set -euo pipefail
# Fresh GitHub-hosted disposable VM only. Never run on the user's computer.
stage() { echo "QA_SESSION_FACTORY_PREFLIGHT=$1"; }
test "$#" = 1
api="$1"
test "$api" = 34
model=sdk_gphone64_x86_64
fingerprint='google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys'
gpu=swiftshader_indirect
stage HOSTED_LINUX
test "${GITHUB_ACTIONS:-}" = true
test "${RUNNER_OS:-}" = Linux
test "${RUNNER_ENVIRONMENT:-}" = github-hosted
test "$(id -u)" != 0
test "${GITHUB_RUN_ATTEMPT:-}" = 1
umask 077
stage PRIVATE_ROOT
export ANDROID_SDK_ROOT="$(realpath -e -- "${ANDROID_SDK_ROOT:-${ANDROID_HOME:?SDK unavailable}}")"
adb="$ANDROID_SDK_ROOT/platform-tools/adb"
emulator="$ANDROID_SDK_ROOT/emulator/emulator"
test -x "$adb" && test -x "$emulator"
test -c /dev/kvm && test ! -L /dev/kvm
command -v setfacl >/dev/null
command -v getfacl >/dev/null
runner_user="$(id -un)"
runner_temp="$(realpath -e -- "$RUNNER_TEMP")"
root="$(mktemp -d "$runner_temp/native-session-factory-debug-XXXXXXXX")"
root="$(realpath -e -- "$root")"
root_id="$(stat -c '%d:%i' -- "$root")"
kvm_id="$(stat -Lc '%d:%i:%t:%T' -- /dev/kvm)"
acl="$(getfacl --absolute-names /dev/kvm)"
test "$(grep -Fxc '# file: /dev/kvm' <<< "$acl")" = 1
test "$(grep -c '^# file:' <<< "$acl")" = 1
test -c /dev/kvm && test ! -L /dev/kvm
test "$(realpath -e -- /dev/kvm)" = /dev/kvm
test "$(stat -Lc '%d:%i:%t:%T' -- /dev/kvm)" = "$kvm_id"
readonly root root_id runner_temp kvm_id acl adb emulator
serial=emulator-5562
pid=""
identity=""
owned=false
avd=""
same_process() {
    [[ -n "$pid" && -n "$identity" && "$(awk '{print $22}' "/proc/$pid/stat" 2>/dev/null)" == "$identity" ]]
}
own_root() {
    [[ -d "$root" && ! -L "$root" &&
       "$(realpath -e -- "$root")" == "$root" &&
       "$(dirname -- "$root")" == "$runner_temp" &&
       "$(basename -- "$root")" == native-session-factory-debug-* &&
       "$(stat -c '%d:%i' -- "$root")" == "$root_id" ]]
}
own_kvm() {
    [[ -c /dev/kvm && ! -L /dev/kvm &&
       "$(realpath -e -- /dev/kvm)" == /dev/kvm &&
       "$(stat -Lc '%d:%i:%t:%T' -- /dev/kvm)" == "$kvm_id" ]]
}
serial_absent() {
    local listing
    listing="$(timeout 3s "$adb" devices 2>/dev/null)" || return 1
    test "$(head -n1 <<< "$listing")" = 'List of devices attached' || return 1
    ! awk 'NR>1 {print $1}' <<< "$listing" | grep -Fxq "$serial"
}
diagnostic() { printf 'QA_SESSION_FACTORY_CLEANUP_DIAGNOSTIC_%s=%s;%s\n' "$1" "$api" "$2"; }
wait_ports_free() {
  timeout 90s python3 - <<'PY'
import re, socket, time
from contextlib import ExitStack

ports = (5562, 5563)
deadline = time.monotonic() + 85
cap = 2 * 1024 * 1024

# Passive exact-local-port state observation; do not output any addresses,
# PIDs, socket inode, remote endpoints or full kernel table.
def port_states():
    states = {port: set() for port in ports}
    try:
        for path, address_len in (("/proc/net/tcp", 8), ("/proc/net/tcp6", 32)):
            with open(path, "rb") as table:
                data = table.read(cap + 1)
            if len(data) > cap:
                raise ValueError
            lines = data.decode("ascii", errors="strict").splitlines()
            if not lines or "local_address" not in lines[0].split() or "st" not in lines[0].split():
                raise ValueError
            for line in lines[1:]:
                cols = line.split()
                if len(cols) < 4:
                    raise ValueError
                local = cols[1]
                if re.fullmatch(r"[0-9A-Fa-f]{" + str(address_len) + r"}:[0-9A-Fa-f]{4}", local) is None:
                    raise ValueError
                port = int(local[-4:], 16)
                if port not in states:
                    continue
                state = cols[3].upper()
                if re.fullmatch(r"[0-9A-F]{2}", state) is None:
                    raise ValueError
                states[port].add(state)
    except (OSError, UnicodeError, ValueError):
        return {port:"UNKNOWN" for port in ports}
    result = {}
    for port, values in states.items():
        if "0A" in values:
            result[port] = "LISTEN_PRESENT"
        elif values - {"06"}:
            result[port] = "OTHER_PRESENT"
        elif values:
            result[port] = "TIME_WAIT_ONLY"
        else:
            result[port] = "NONE"
    return result

# Same exact loopback bind as V1, but keep both sockets held at once.
# No SO_REUSEADDR, SO_REUSEPORT, connect, listen or process signal.
def exclusive_bind():
    result = {port: False for port in ports}
    with ExitStack() as stack:
        for port in ports:
            try:
                sock = stack.enter_context(socket.socket(socket.AF_INET, socket.SOCK_STREAM))
                sock.bind(("127.0.0.1", port))
                result[port] = True
            except OSError:
                pass
    return result

def emit(label, states, bound):
    for port in ports:
        print(f"QA_SESSION_FACTORY_CLEANUP_DIAGNOSTIC_PORT_{port}_{label}_STATE={states[port]}", flush=True)
        print(f"QA_SESSION_FACTORY_CLEANUP_DIAGNOSTIC_PORT_{port}_{label}_BIND={'YES' if bound[port] else 'NO'}", flush=True)

first = True
while True:
    states = port_states()
    bound = exclusive_bind()
    if first:
        emit("INITIAL", states, bound)
        first = False
    now = time.monotonic()
    # UNKNOWN or another observed local listener/active connection is not
    # accepted even if the loopback bind itself happens to succeed.
    passed = all(bound[p] and states[p] in {"NONE", "TIME_WAIT_ONLY"} for p in ports)
    if passed and now < deadline:
        emit("TERMINAL", states, bound)
        print("QA_SESSION_FACTORY_CLEANUP_DIAGNOSTIC_PORT_WAIT=YES", flush=True)
        raise SystemExit(0)
    if now >= deadline:
        emit("TERMINAL", states, bound)
        print("QA_SESSION_FACTORY_CLEANUP_DIAGNOSTIC_PORT_WAIT=NO", flush=True)
        raise SystemExit(2)
    time.sleep(min(1, deadline - now))
PY
}
cleanup() {
    status=$?
    trap - EXIT
    set +e
    clean=true
    if [[ -n "$pid" ]]; then
        if [[ "$owned" == true ]] && same_process; then
            if observed="$(timeout 10s "$adb" -s "$serial" emu avd name 2>/dev/null | tr -d '\r')" &&
               [[ "$observed" == "$avd"$'\nOK' ]]; then
                if timeout 10s "$adb" -s "$serial" emu kill >/dev/null 2>&1; then diagnostic EMU_KILL YES
                else diagnostic EMU_KILL NO; clean=false; fi
            else diagnostic EMU_KILL NO; clean=false; fi
        fi
        for _ in $(seq 1 10); do same_process || break; sleep 1; done
        if same_process; then
            if kill -TERM "$pid" 2>/dev/null; then diagnostic TERM_SIGNAL YES
            else diagnostic TERM_SIGNAL NO; clean=false; fi
        fi
        for _ in $(seq 1 10); do same_process || break; sleep 1; done
        if same_process; then
            if kill -KILL "$pid" 2>/dev/null; then diagnostic KILL_SIGNAL YES
            else diagnostic KILL_SIGNAL NO; clean=false; fi
        fi
        for _ in $(seq 1 5); do same_process || break; sleep 1; done
        if ! same_process || [[ "$(awk '{print $3}' "/proc/$pid/stat" 2>/dev/null)" == Z ]]; then
            wait "$pid" 2>/dev/null || true
        else clean=false; fi
        for _ in $(seq 1 10); do serial_absent && break; sleep 1; done
    fi
    if ! same_process; then diagnostic PROCESS_GONE YES; else diagnostic PROCESS_GONE NO; clean=false; fi
    if serial_absent; then diagnostic SERIAL_ABSENT YES; else diagnostic SERIAL_ABSENT NO; clean=false; fi
    if own_root; then diagnostic SCRATCH_IDENTITY YES; else diagnostic SCRATCH_IDENTITY NO; clean=false; fi
    if own_kvm; then
        diagnostic KVM_BEFORE YES
        if sudo -n setfacl --restore=- <<< "$acl" >/dev/null 2>&1; then diagnostic ACL_RESTORE YES
        else diagnostic ACL_RESTORE NO; clean=false; fi
        if own_kvm; then
            diagnostic KVM_AFTER YES
            if after_acl="$(getfacl --absolute-names /dev/kvm 2>/dev/null)" && [[ "$after_acl" == "$acl" ]]; then
                diagnostic ACL_EQUAL YES
            else diagnostic ACL_EQUAL NO; clean=false; fi
        else diagnostic KVM_AFTER NO; clean=false; fi
    else diagnostic KVM_BEFORE NO; clean=false; fi
    if [[ "$clean" == true ]]; then
        if wait_ports_free 2>/dev/null; then diagnostic PORT_WAIT_RESULT YES
        else diagnostic PORT_WAIT_RESULT NO; clean=false; fi
    fi
    # No new ownership granted by waiting through TIME_WAIT: recheck exact
    # old process, serial and restored immutable KVM ACL.
    if [[ "$clean" == true ]] && ! same_process && serial_absent &&
       own_kvm && after_acl="$(getfacl --absolute-names /dev/kvm 2>/dev/null)" && [[ "$after_acl" == "$acl" ]]; then
        diagnostic AFTER_WAIT_OWNER YES
    else diagnostic AFTER_WAIT_OWNER NO; clean=false; fi
    if own_root; then
        diagnostic SCRATCH_RECHECK YES
        links="$(find "$root" -xdev -type l -print -quit)" || clean=false
        test -z "$links" || clean=false
    else diagnostic SCRATCH_RECHECK NO; clean=false; fi
    if [[ "$clean" == true ]] && own_root; then
        if timeout 30s rm -rf --one-file-system -- "$root" >/dev/null 2>&1; then diagnostic SCRATCH_REMOVE YES
        else diagnostic SCRATCH_REMOVE NO; clean=false; fi
        if [[ ! -e "$root" && ! -L "$root" ]]; then diagnostic SCRATCH_ABSENT YES
        else diagnostic SCRATCH_ABSENT NO; clean=false; fi
    else clean=false; fi
    if [[ "$clean" == true ]]; then printf 'QA_SESSION_FACTORY_CLEANUP=%s;PASS\n' "$api"
    else printf 'QA_SESSION_FACTORY_CLEANUP=%s;HOLD\n' "$api"; fi
    if [[ "$status" == 0 && "$clean" == true ]]; then
        printf 'QA_SESSION_FACTORY_GATE=%s;PASS\n' "$api"
        exit 0
    fi
    printf 'QA_SESSION_FACTORY_GATE=%s;HOLD\n' "$api"
    exit 2
}
trap cleanup EXIT
own_root
own_kvm
sudo -n setfacl -m "u:$runner_user:rw" /dev/kvm >/dev/null 2>&1
own_kvm
test -w /dev/kvm && test -r /dev/kvm
timeout 30s "$emulator" -accel-check
stage KVM_ACCESS
export ANDROID_AVD_HOME="$root/avd"
export ANDROID_USER_HOME="$root/user"
stage AVD_ROOT
mkdir -m 700 "$ANDROID_AVD_HOME" "$ANDROID_USER_HOME"
avd="native-session-factory-$(basename "$root" | tr -cd 'a-zA-Z0-9')"
image="system-images;android-$api;google_apis;x86_64"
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
# The isolated workflow installed the official SDK packages already.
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
timeout 10s python3 - <<'PY'
import socket
from contextlib import ExitStack
with ExitStack() as stack:
    for p in (5562,5563):
        s=stack.enter_context(socket.socket(socket.AF_INET,socket.SOCK_STREAM))
        s.bind(("127.0.0.1",p))
PY
stage SDK_IMAGE
test -d "$ANDROID_SDK_ROOT/system-images/android-$api/google_apis/x86_64"
stage AVD_CREATE
if test "$api" = 34; then
    printf 'no\n' | timeout 60s "$sdk/avdmanager" create avd --name "$avd" --package "$image" --device "pixel_6" >"$root/avd.out" 2>&1
else
    printf 'no\n' | timeout 60s "$sdk/avdmanager" create avd --name "$avd" --package "$image" >"$root/avd.out" 2>&1
fi
stage AVD_START
"$ANDROID_SDK_ROOT/emulator/emulator" -avd "$avd" -port 5562 \
   -no-window -no-audio -no-snapshot -wipe-data -gpu "$gpu" \
   -camera-back none -camera-front none -no-boot-anim >"$root/emulator.out" 2>&1 &
pid=$!
identity="$(awk '{print $22}' "/proc/$pid/stat")"
[[ "$identity" =~ ^[0-9]+$ ]]
stage AVD_BOOT
deadline=$((SECONDS+360))
while test "$SECONDS" -lt "$deadline"; do
    if test ! -e "/proc/$pid/stat" || test "$(awk '{print $22}' "/proc/$pid/stat")" != "$identity"; then exit 2; fi
    if timeout 10s adb -s "$serial" get-state >/dev/null 2>&1; then
        if observed="$(timeout 10s adb -s "$serial" emu avd name 2>/dev/null | tr -d '\r')" && test "$observed" = "$avd"$'\nOK'; then
            owned=true
            if test "$(timeout 15s adb -s "$serial" shell getprop sys.boot_completed | tr -d '\r')" = 1; then break; fi
        fi
    fi
    sleep 2
done
stage AVD_OWNED
test "$owned" = true
test "$(timeout 15s adb -s "$serial" shell getprop sys.boot_completed | tr -d '\r')" = 1
shell() { timeout 20s adb -s "$serial" shell "$@" | tr -d '\r'; }
owned() {
    test "$owned" = true || return 1
    test -n "$identity" && test -e "/proc/$pid/stat" &&
        test "$(awk '{print $22}' "/proc/$pid/stat")" = "$identity" || return 1
    local observed
    observed="$(timeout 8s adb -s "$serial" emu avd name | tr -d '\r')" || return 1
    test "$observed" = "$avd"$'\nOK' || return 1
    observed="$(timeout 10s adb devices | tr -d '\r')" || return 1
    test "$(head -n1 <<< "$observed")" = 'List of devices attached' || return 1
    test "$(sed '1d;/^[[:space:]]*$/d' <<< "$observed")" = "$serial"$'\tdevice' || return 1
    observed="$(shell getprop ro.build.version.sdk)" || return 1
    test "$observed" = "$api" || return 1
    observed="$(shell getprop ro.hardware)" || return 1
    test "$observed" = ranchu || return 1
    observed="$(shell getprop ro.product.model)" || return 1
    test "$observed" = "$model" || return 1
    observed="$(shell getprop ro.build.fingerprint)" || return 1
    test "$observed" = "$fingerprint" || return 1
    observed="$(shell getprop ro.build.type)" || return 1
    test "$observed" = userdebug || return 1
}
owned
printf 'QA_SESSION_FACTORY_API=%s\nQA_SESSION_FACTORY_MODEL=%s\nQA_SESSION_FACTORY_HARDWARE=ranchu\nQA_SESSION_FACTORY_FINGERPRINT=%s\n' "$api" "$model" "$fingerprint"
stage OFFLINE_CONFIG
owned
if test "$api" = 34; then
    shell cmd connectivity airplane-mode enable >/dev/null
fi
owned
shell svc wifi disable >/dev/null
owned
shell svc data disable >/dev/null
# Exact prior independently verified API34 disposable-host recipe (Stove
# D2/E1): one global setting write after original airplane/Wi-Fi/svc.
stage MOBILE_DATA_GLOBAL_DISABLE
owned
shell settings put global mobile_data 0 >/dev/null
owned
global_mobile_data="$(shell settings get global mobile_data)"
test "$global_mobile_data" = 0
echo QA_SESSION_FACTORY_MOBILE_DATA_GLOBAL_READBACK=ZERO
owned
offline() {
    local mobile wifi default
    mobile="$(shell settings get global mobile_data)" || return 2
    if test "$api" = 34; then
        local airplane
        airplane="$(shell settings get global airplane_mode_on)" || return 2
        wifi="$(shell cmd wifi status)" || return 2
        test "$airplane" = 1 && grep -Fqi 'Wifi is disabled' <<< "$wifi" || return 1
    else
        wifi="$(shell settings get global wifi_on)" || return 2
        test "$wifi" = 0 || return 1
    fi
    default="$(shell dumpsys connectivity)" || return 2
    test "${#default}" -le 1048576 || return 2
    test "$mobile" = 0 && grep -Fxq 'Active default network: none' <<< "$(sed 's/^[[:space:]]*//' <<< "$default")" || return 1
}
# One initial configuration only, read-only convergence; no setter retry.
stable=0
end=$((SECONDS+45))
while test "$SECONDS" -lt "$end"; do
    owned || exit 2
    if offline; then
        stable=$((stable+1))
        printf 'QA_SESSION_FACTORY_OFFLINE_STABLE_COUNT=%s;%s\n' "$api" "$stable"
        test "$stable" != 2 || break
    else
        rc=$?
        test "$rc" = 1 || exit 2
        stable=0
    fi
    sleep 1
done
test "$stable" = 2
test "$SECONDS" -lt "$end"
owned
offline
printf 'QA_SESSION_FACTORY_OWNED_OFFLINE=%s;PASS\n' "$api"
for pkg in cn.levanll.inventory cn.levanll.inventory.test cn.levanll.inventory.next cn.levanll.inventory.next.test; do
    listed="$(shell pm list packages "$pkg")"
    if grep -Fxq "package:$pkg" <<< "$listed"; then exit 2; fi
done
echo QA_SESSION_FACTORY_FOUR_PACKAGES_ABSENT=PASS
app=app/build/outputs/apk/debug/app-debug.apk
testapk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
test -f "$app"
test -f "$testapk"
app_sha="${QA_SESSION_FACTORY_APP_SHA256:?}"
test_sha="${QA_SESSION_FACTORY_TEST_SHA256:?}"
app_bytes="${QA_SESSION_FACTORY_APP_BYTES:?}"
test_bytes="${QA_SESSION_FACTORY_TEST_BYTES:?}"
debug_signer="${QA_SESSION_FACTORY_DEBUG_SIGNER_SHA256:?}"
[[ "$debug_signer" =~ ^[0-9a-f]{64}$ ]]
test "$debug_signer" != 8a15bedb28f4b45fec8151a8a017c2a4ae91fee42b04d15b2d3c4a8226251fbd
[[ "$app_sha" =~ ^[0-9a-f]{64}$ && "$test_sha" =~ ^[0-9a-f]{64}$ &&
   "$app_bytes" =~ ^[1-9][0-9]{0,8}$ && "$test_bytes" =~ ^[1-9][0-9]{0,8}$ ]]
verify_exact_apk() {
    local file="$1" sha="$2" bytes="$3" actual
    test -f "$file" && test ! -L "$file" && test "$(stat -c%s -- "$file")" = "$bytes" || return 1
    actual="$(sha256sum -- "$file")" || return 1
    test "${actual%% *}" = "$sha"
}
verify_local_pair() {
    verify_exact_apk "$app" "$app_sha" "$app_bytes" &&
    verify_exact_apk "$testapk" "$test_sha" "$test_bytes"
}
verify_local_pair
# Only exact original/debug pair; no upload or replacement.
install_exact() {
    local s
    owned || exit 2
    offline || exit 2
    verify_local_pair || exit 2
    s="$(timeout 60s adb -s "$serial" install "$@" | tr -d '\r')"
    test "$(grep -Fxc Success <<< "$s")" = 1
    verify_local_pair
}
install_exact "$app"
install_exact -t "$testapk"
verify_installed() {
    local p apk found listed sha bytes
    verify_local_pair || return 1
    for p in cn.levanll.inventory cn.levanll.inventory.test; do
        test "$(grep -Fxc "package:$p" <<< "$(shell pm list packages "$p")")" = 1
        found="$(shell pm path "$p")"
        [[ "$found" =~ ^package:/data/app/[A-Za-z0-9_./~+=-]+/base\.apk$ && "$found" != *'/../'* && "$found" != *'/./'* ]]
        if test "$p" = cn.levanll.inventory; then apk="$app"; sha="$app_sha"; bytes="$app_bytes"
        else apk="$testapk"; sha="$test_sha"; bytes="$test_bytes"; fi
        own_root && verify_local_pair || return 1
        rm -f -- "$root/installed.apk"
        timeout 45s adb -s "$serial" pull "${found#package:}" "$root/installed.apk" >/dev/null
        own_root && verify_local_pair && verify_exact_apk "$root/installed.apk" "$sha" "$bytes" || return 1
        cmp -s -- "$apk" "$root/installed.apk" || return 1
        verify_local_pair || return 1
    done
    for p in cn.levanll.inventory.next cn.levanll.inventory.next.test; do
        listed="$(shell pm list packages "$p")"
        if grep -Fxq "package:$p" <<< "$listed"; then return 1; fi
    done
    test "$(shell pm list instrumentation cn.levanll.inventory)" = 'instrumentation:cn.levanll.inventory.test/androidx.test.runner.AndroidJUnitRunner (target=cn.levanll.inventory)' &&
    verify_local_pair
}
verify_installed
printf 'QA_SESSION_FACTORY_APK_INSTALL_EXACT=%s;PASS\n' "$api"
owned
offline
PYTHONDONTWRITEBYTECODE=1 python3 .github/qa/original-native-session-factory-gate.py "$ANDROID_SDK_ROOT/platform-tools/adb" "$serial" "$avd" "$api" "$pid" "$identity" "$app_sha" "$app_bytes" "$debug_signer"
owned
offline
verify_installed
printf 'QA_SESSION_FACTORY_TERMINAL_IDENTITY_OFFLINE=%s;PASS\n' "$api"
