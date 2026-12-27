#!/usr/bin/env bash
set -euo pipefail
# Fresh GitHub-hosted disposable VM only. Never run on the user's computer.
current_stage=START
stage() { current_stage="$1"; echo "QA_D4_DIAG_PREFLIGHT=$1"; }
test "$#" = 0
api=24
model='Android SDK built for x86_64'
fingerprint='Android/sdk_phone_x86_64/generic_x86_64:7.0/NYC/4174735:userdebug/test-keys'
# Historical exact revision-8 identity, not today's runtime evidence.
# Reject any mismatch rather than admitting arbitrary observed properties.
gpu=swiftshader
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
root="$(mktemp -d "$runner_temp/native-archive-api24-aosp-diag-XXXXXXXX")"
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
       "$(basename -- "$root")" == native-archive-api24-aosp-diag-* &&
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
diagnostic() { printf 'QA_D4_DIAG_CLEANUP_DIAGNOSTIC_%s=%s;%s\n' "$1" "$api" "$2"; }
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
        print(f"QA_D4_DIAG_CLEANUP_DIAGNOSTIC_PORT_{port}_{label}_STATE={states[port]}", flush=True)
        print(f"QA_D4_DIAG_CLEANUP_DIAGNOSTIC_PORT_{port}_{label}_BIND={'YES' if bound[port] else 'NO'}", flush=True)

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
        print("QA_D4_DIAG_CLEANUP_DIAGNOSTIC_PORT_WAIT=YES", flush=True)
        raise SystemExit(0)
    if now >= deadline:
        emit("TERMINAL", states, bound)
        print("QA_D4_DIAG_CLEANUP_DIAGNOSTIC_PORT_WAIT=NO", flush=True)
        raise SystemExit(2)
    time.sleep(min(1, deadline - now))
PY
}
cleanup_started=false
finish() {
    local status="$1" reason="$2" source="$3"
    trap - EXIT
    set +e
    if test "$cleanup_started" = true; then echo QA_D4_DIAG_CLEANUP_DUPLICATE=HOLD; exit 2; fi
    cleanup_started=true
    printf 'QA_D4_DIAG_CLEANUP_ENTRY=%s;%s;%s\n' "$source" "$reason" "$status"
    if test "$status" = 0 && { test "$source" != EXPLICIT || test "$reason" != TERMINAL_NO_APP; }; then status=2; fi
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
    if [[ "$clean" == true ]]; then printf 'QA_D4_DIAG_CLEANUP=%s;PASS\n' "$api"
    else printf 'QA_D4_DIAG_CLEANUP=%s;HOLD\n' "$api"; fi
    if [[ "$status" == 0 && "$clean" == true ]]; then
        printf 'QA_D4_DIAG_GATE=%s;PASS\n' "$api"
        exit 0
    fi
    printf 'QA_D4_DIAG_GATE=%s;HOLD\n' "$api"
    exit 2
}
trap 'finish "$?" "$current_stage" EXIT_FALLBACK' EXIT
echo QA_D4_DIAG_TRAP_ARMED=YES
fail() { printf 'QA_D4_DIAG_FAILURE=%s\n' "$1"; finish 2 "$1" EXPLICIT; }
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
avd="native-archive-aosp-diag-$(basename "$root" | tr -cd 'a-zA-Z0-9')"
image="system-images;android-$api;default;x86_64"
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
image_dir="$ANDROID_SDK_ROOT/system-images/android-$api/default/x86_64"
test -d "$image_dir" && test ! -L "$image_dir"
test "$(realpath -e -- "$image_dir")" = "$image_dir"
timeout 10s python3 - "$image_dir" <<'PY'
import pathlib, sys, xml.etree.ElementTree as ET
root = pathlib.Path(sys.argv[1])
p = root / "package.xml"
assert p.is_file() and not p.is_symlink() and 0 < p.stat().st_size <= 65536
doc = ET.parse(p).getroot()
def children(e, name):
    return [x for x in e if x.tag.rsplit("}", 1)[-1] == name]
def one(e, name):
    xs = children(e, name)
    assert len(xs) == 1
    return xs[0]
def literal(e, name, value):
    assert one(e, name).text == value
local = one(doc, "localPackage")
assert local.attrib.get("path") == "system-images;android-24;default;x86_64"
rev = one(local, "revision")
literal(rev, "major", "8")
for k in ("minor", "micro", "preview"):
    xs = children(rev, k)
    assert len(xs) <= 1 and (not xs or xs[0].text == "0")
details = one(local, "type-details")
literal(details, "api-level", "24")
literal(details, "abi", "x86_64")
literal(one(details, "tag"), "id", "default")
# Independent package metadata readback. Fail closed on source mismatch.
p = root / "source.properties"
assert p.is_file() and not p.is_symlink() and 0 < p.stat().st_size <= 16384
props = {}
for l in p.read_text(encoding="ascii").splitlines():
    l = l.strip()
    if not l or l.startswith("#"): continue
    k, sep, v = l.partition("=")
    assert sep and k.strip() and k.strip() not in props
    props[k.strip()] = v.strip()
assert props.get("Pkg.Revision") == "8"
assert props.get("AndroidVersion.ApiLevel") == "24"
assert props.get("SystemImage.TagId") == "default"
assert props.get("SystemImage.Abi") == "x86_64"
PY
echo QA_D4_DIAG_SDK_IMAGE=API24_DEFAULT_X86_64_REV8
stage AVD_CREATE
printf 'no\n' | timeout 60s "$sdk/avdmanager" create avd --name "$avd" --package "$image" >"$root/avd.out" 2>&1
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
    observed="$(shell getprop ro.product.name)" || return 1
    test "$observed" = sdk_phone_x86_64 || return 1
    observed="$(shell getprop ro.product.device)" || return 1
    test "$observed" = generic_x86_64 || return 1
    observed="$(shell getprop ro.product.cpu.abi)" || return 1
    test "$observed" = x86_64 || return 1
}
# Capture current identity only from the exact owned AVD/serial/process.
same_process || fail AOSP_OBS_PROCESS
observed="$(timeout 8s adb -s "$serial" emu avd name | tr -d '\r')" || fail AOSP_OBS_AVD
test "$observed" = "$avd"$'\nOK' || fail AOSP_OBS_AVD
observed="$(timeout 10s adb devices | tr -d '\r')" || fail AOSP_OBS_SERIAL
test "$(head -n1 <<< "$observed")" = 'List of devices attached' || fail AOSP_OBS_SERIAL
test "$(sed '1d;/^[[:space:]]*$/d' <<< "$observed")" = "$serial"$'\tdevice' || fail AOSP_OBS_SERIAL
actual_api="$(shell getprop ro.build.version.sdk)" || fail AOSP_OBS_API
actual_hardware="$(shell getprop ro.hardware)" || fail AOSP_OBS_HARDWARE
actual_model="$(shell getprop ro.product.model)" || fail AOSP_OBS_MODEL
actual_fingerprint="$(shell getprop ro.build.fingerprint)" || fail AOSP_OBS_FINGERPRINT
[[ "$actual_api" =~ ^[0-9]{1,3}$ && "$actual_hardware" =~ ^[a-zA-Z0-9_-]{1,40}$ &&
   "$actual_model" =~ ^[a-zA-Z0-9_\ -]{1,100}$ &&
   "$actual_fingerprint" =~ ^[a-zA-Z0-9_./:-]{1,200}$ ]] || fail AOSP_OBS_FORMAT
same_process || fail AOSP_OBS_PROCESS
printf 'QA_D4_DIAG_ACTUAL_IMAGE=%s;%s;%s;%s\n' "$actual_api" "$actual_hardware" "$actual_model" "$actual_fingerprint"
owned || fail AOSP_EXPECTED_IDENTITY
echo QA_D4_DIAG_AOSP_HISTORICAL_PIN_MATCH=YES
printf 'QA_D4_DIAG_API=%s\nQA_D4_DIAG_MODEL=%s\nQA_D4_DIAG_HARDWARE=ranchu\nQA_D4_DIAG_FINGERPRINT=%s\n' "$api" "$model" "$fingerprint"
# No APK build/install, instrumentation, PM archive query, or user data.
four_absent() {
    local p listing
    for p in cn.levanll.inventory cn.levanll.inventory.test cn.levanll.inventory.next cn.levanll.inventory.next.test; do
        listing="$(shell pm list packages "$p")" || return 1
        if grep -Fxq "package:$p" <<< "$listing"; then return 1; fi
    done
}
stage NO_APP_PRE
owned && four_absent || fail NO_APP_PRE
echo QA_D4_DIAG_FOUR_ABSENT_PRE=PASS

# All command results stay private; emit only fixed categories. Every query
# uses the remaining shared phase deadline and a fixed individual cap.
query_end=0
capture() {
    local remain=$((query_end-SECONDS)) limit=8 raw rc before after elapsed_ms
    if test "$remain" -le 0; then echo QA_D4_DIAG_COMMAND_FAILURE=DEADLINE_EXHAUSTED >&2; return 2; fi
    if test "$remain" -lt "$limit"; then limit="$remain"; fi
    before="$(python3 -c 'import time; print(time.monotonic_ns())')" || return 2
    if raw="$(timeout "${limit}s" "$@" 2>&1)"; then :; else
        rc=$?
        after="$(python3 -c 'import time; print(time.monotonic_ns())')" || return 2
        if [[ "$before" =~ ^[0-9]{1,18}$ && "$after" =~ ^[0-9]{1,18}$ ]] && (( after >= before )); then
            elapsed_ms=$(( (after-before)/1000000 ))
            printf 'QA_D4_DIAG_COMMAND_EXIT=%s;ELAPSED_MS=%s;LIMIT_S=%s\n' "$rc" "$elapsed_ms" "$limit" >&2
        else
            printf 'QA_D4_DIAG_COMMAND_EXIT=%s;ELAPSED_UNKNOWN;LIMIT_S=%s\n' "$rc" "$limit" >&2
        fi
        # A process exit 124/137 alone is not evidence of a real host timeout.
        if test "$rc" = 124 || test "$rc" = 137; then echo QA_D4_DIAG_COMMAND_FAILURE=EXIT_DEADLINE_AMBIGUOUS >&2
        else echo QA_D4_DIAG_COMMAND_FAILURE=EXIT_NONZERO >&2; fi
        return 2
    fi
    if test "${#raw}" -gt 1048576; then echo QA_D4_DIAG_COMMAND_FAILURE=OUTPUT_LIMIT >&2; return 2; fi
    printf '%s' "$raw" | tr -d '\r'
}
q_shell() { capture "$adb" -s "$serial" shell "$@"; }
q_owned() {
    local found
    same_process || return 2
    found="$(capture "$adb" devices)" || return 2
    test "$(head -n1 <<< "$found")" = 'List of devices attached' || return 2
    test "$(sed '1d;/^[[:space:]]*$/d' <<< "$found")" = "$serial"$'\tdevice' || return 2
    found="$(capture "$adb" -s "$serial" emu avd name)" || return 2
    test "$found" = "$avd"$'\nOK' || return 2
    found="$(q_shell getprop ro.build.version.sdk)" || return 2
    test "$found" = 24 || return 2
    found="$(q_shell getprop ro.hardware)" || return 2
    test "$found" = ranchu || return 2
    found="$(q_shell getprop ro.product.model)" || return 2
    test "$found" = "$model" || return 2
    found="$(q_shell getprop ro.build.fingerprint)" || return 2
    test "$found" = "$fingerprint" || return 2
    found="$(q_shell getprop ro.build.type)" || return 2
    test "$found" = userdebug || return 2
    found="$(q_shell getprop ro.product.name)" || return 2
    test "$found" = sdk_phone_x86_64 || return 2
    found="$(q_shell getprop ro.product.device)" || return 2
    test "$found" = generic_x86_64 || return 2
    found="$(q_shell getprop ro.product.cpu.abi)" || return 2
    test "$found" = x86_64 || return 2
    same_process || return 2
}
flag() {
    case "$1" in
        0) printf ZERO ;;
        1) printf ONE ;;
        null) printf ABSENT ;;
        *) printf OTHER ;;
    esac
}
connection_states() {
    # The API24 AOSP ConnectivityService dump emits these headings. Only
    # classify exact unique lines/section, never print network IDs or entries.
    timeout 3s python3 -c '
import re,sys
raw=sys.stdin.read(1048577)
if len(raw)>1048576: raise SystemExit(2)
lines=[x.strip() for x in raw.splitlines()]
defaults=[x for x in lines if x.startswith("Active default network:")]
default="UNKNOWN"
if len(defaults)==1:
    if defaults[0]=="Active default network: none": default="NONE"
    elif re.fullmatch(r"Active default network: [0-9]+",defaults[0]): default="PRESENT"
starts=[i for i,x in enumerate(lines) if x=="Current Networks:"]
ends=[i for i,x in enumerate(lines) if x=="Metered Interfaces:"]
networks="UNKNOWN"
if len(starts)==len(ends)==1 and starts[0]<ends[0]:
    networks="EMPTY" if not any(lines[starts[0]+1:ends[0]]) else "NONEMPTY"
print(default+" "+networks)
'
}
wifi_state=UNKNOWN
mobile_state=UNKNOWN
default_state=UNKNOWN
networks_state=UNKNOWN
suffix_state=NOT_QUERIED
fail_marker=UNKNOWN
snapshot() {
    local phase="$1" ordinal="$2" raw states sub suffix
    fail_marker=OWNER_BEFORE
    q_owned || return 2
    fail_marker=WIFI_QUERY
    raw="$(q_shell settings get global wifi_on)" || return 2
    wifi_state="$(flag "$raw")"
    printf 'QA_D4_DIAG_PREDICATE=%s;%s;WIFI;%s\n' "$phase" "$ordinal" "$wifi_state"
    fail_marker=MOBILE_QUERY
    raw="$(q_shell settings get global mobile_data)" || return 2
    mobile_state="$(flag "$raw")"
    printf 'QA_D4_DIAG_PREDICATE=%s;%s;MOBILE;%s\n' "$phase" "$ordinal" "$mobile_state"
    fail_marker=DEFAULT_AND_NETWORKS_QUERY
    raw="$(q_shell dumpsys connectivity)" || return 2
    states="$(connection_states <<< "$raw")" || return 2
    read -r default_state networks_state <<< "$states"
    case "$default_state" in NONE|PRESENT|UNKNOWN) ;; *) return 2;; esac
    case "$networks_state" in EMPTY|NONEMPTY|UNKNOWN) ;; *) return 2;; esac
    printf 'QA_D4_DIAG_PREDICATE=%s;%s;DEFAULT;%s\n' "$phase" "$ordinal" "$default_state"
    printf 'QA_D4_DIAG_PREDICATE=%s;%s;CURRENT_NETWORKS;%s\n' "$phase" "$ordinal" "$networks_state"
    # Read only the global key selected by a strictly bounded decimal
    # current default data subscription, if present. Never output the ID;
    # this is diagnostic only, not an alternate offline gate.
    fail_marker=SUBSCRIPTION_QUERY
    sub="$(q_shell settings get global multi_sim_data_call)" || return 2
    suffix_state=NOT_QUERIED
    if [[ "$sub" =~ ^(0|[1-9][0-9]{0,8})$ ]]; then
        fail_marker=SUFFIXED_MOBILE_QUERY
        suffix="$(q_shell settings get global "mobile_data$sub")" || return 2
        suffix_state="$(flag "$suffix")"
    fi
    printf 'QA_D4_DIAG_PREDICATE=%s;%s;SUFFIXED_MOBILE;%s\n' "$phase" "$ordinal" "$suffix_state"
    fail_marker=OWNER_AFTER
    q_owned || return 2
    printf 'QA_D4_DIAG_SNAPSHOT=%s;%s;WIFI=%s;MOBILE=%s;DEFAULT=%s;CURRENT_NETWORKS=%s;SUFFIXED_MOBILE=%s\n' \
        "$phase" "$ordinal" "$wifi_state" "$mobile_state" "$default_state" "$networks_state" "$suffix_state"
    fail_marker=UNKNOWN
    return 0
}
strict_ready() {
    test "$wifi_state" = ZERO && test "$mobile_state" = ZERO &&
        test "$default_state" = NONE && test "$networks_state" = EMPTY
}
eligible_global() {
    test "$wifi_state" = ZERO && test "$default_state" = NONE &&
        test "$networks_state" = EMPTY &&
        { test "$mobile_state" = ONE || test "$mobile_state" = ABSENT; }
}
setter() {
    local label="$1" raw
    shift
    query_end=$((SECONDS+30))
    q_owned || fail SETTER_OWNER_BEFORE
    raw="$(q_shell "$@")" || fail "$label"_COMMAND
    if test -n "$raw"; then fail "$label"_NONEMPTY; fi
    q_owned || fail SETTER_OWNER_AFTER
    printf 'QA_D4_DIAG_SETTER=%s;EXIT_ZERO_EMPTY_OUTPUT\n' "$label"
}

stage BEFORE
query_end=$((SECONDS+45))
snapshot BEFORE 1 || fail "$fail_marker"
stage ORIGINAL_SETTERS
# Same two once-only commands as failed API24 lane. A zero exit is not
# evidence that the old svc command's ignored telephony boolean was true.
setter WIFI_DISABLE svc wifi disable
setter MOBILE_DISABLE svc data disable

stable=0
eligible=0
poll_phase() {
    local phase="$1" seconds="$2" i=0
    stable=0
    eligible=0
    query_end=$((SECONDS+seconds))
    while test "$SECONDS" -lt "$query_end"; do
        i=$((i+1))
        snapshot "$phase" "$i" || {
            printf 'QA_D4_DIAG_QUERY_HOLD=%s;%s\n' "$phase" "$fail_marker"
            return 2
        }
        if strict_ready; then stable=$((stable+1)); else stable=0; fi
        if eligible_global; then eligible=$((eligible+1)); else eligible=0; fi
        printf 'QA_D4_DIAG_STABLE=%s;%s\n' "$phase" "$stable"
        if test "$stable" = 2 && test "$SECONDS" -lt "$query_end"; then return 0; fi
        test "$SECONDS" -lt "$query_end" || break
        # Do not start another query cycle that has insufficient bounded
        # admission time; the final two complete observations determine eligibility.
        if test "$((query_end-SECONDS))" -le 10; then break; fi
        sleep 1
    done
    return 1
}
stage ORIGINAL_CONVERGENCE
if poll_phase ORIGINAL 60; then
    echo QA_D4_DIAG_EXTRA_GLOBAL_WRITE=NOT_NEEDED
else
    rc=$?
    test "$rc" = 1 || fail ORIGINAL_QUERY_HOLD
    # Only after two complete exact zero WiFi/no default/no current networks
    # reads with only unsuffixed mobile=1/null remaining. No active route,
    # no alternative/subscription gate and no repeated setter.
    test "$eligible" -ge 2 || fail ORIGINAL_PREDICATES_HOLD
    stage BEFORE_EXTRA
    query_end=$((SECONDS+45))
    snapshot BEFORE_EXTRA 1 || fail "$fail_marker"
    eligible_global || fail EXTRA_NOT_ELIGIBLE
    # Fresh owner/predicate gate immediately before the single global write.
    raw="$(q_shell settings put global mobile_data 0)" || fail GLOBAL_MOBILE_ZERO_COMMAND
    if test -n "$raw"; then fail GLOBAL_MOBILE_ZERO_NONEMPTY; fi
    q_owned || fail GLOBAL_MOBILE_ZERO_OWNER_AFTER
    echo 'QA_D4_DIAG_SETTER=GLOBAL_MOBILE_ZERO;EXIT_ZERO_EMPTY_OUTPUT'
    echo QA_D4_DIAG_EXTRA_GLOBAL_WRITE=ONCE
    stage AFTER_EXTRA_CONVERGENCE
    if poll_phase AFTER_EXTRA 45; then :; else
        rc=$?
        if test "$rc" = 1; then fail AFTER_EXTRA_PREDICATES_HOLD; fi
        fail AFTER_EXTRA_QUERY_HOLD
    fi
fi
stage TERMINAL_NO_APP
owned && four_absent || fail NO_APP_TERMINAL
query_end=$((SECONDS+45))
snapshot TERMINAL 1 || fail "$fail_marker"
strict_ready || fail TERMINAL_OFFLINE_HOLD
echo QA_D4_DIAG_FOUR_ABSENT_TERMINAL=PASS
echo QA_D4_DIAG_NO_APP_OFFLINE_OBSERVATION=PASS
finish 0 TERMINAL_NO_APP EXPLICIT
