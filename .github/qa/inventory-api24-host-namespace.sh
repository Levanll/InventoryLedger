#!/usr/bin/env bash
set -euo pipefail
# Disposable hosted no-app capability diagnostic only.
self="$(realpath -e -- "${BASH_SOURCE[0]}")"
helper="$(dirname -- "$self")/inventory-api24-host-namespace.py"
test -f "$helper" && test ! -L "$helper"
py() { timeout 15s python3 "$helper" "$@"; }

if test "${1:-}" = --inner; then
    test "$#" = 1
    test "$$" = 1
    test "$(id -u)" = 0
    test -n "${OWNED_ROOT:?}" && test -n "${HOST_UID:?}" && test -n "${HOST_GID:?}"
    # env -i outer allowlist only, no ambient proxy, IPC or ADB socket/server.
    for name in http_proxy https_proxy all_proxy HTTP_PROXY HTTPS_PROXY ALL_PROXY NO_PROXY no_proxy \
        SSH_AUTH_SOCK DBUS_SESSION_BUS_ADDRESS ADB_SERVER_SOCKET ANDROID_ADB_SERVER_PORT ADB_VENDOR_KEYS; do
        test -z "${!name+x}"
    done
    py fds
    py ns "$HOST_UID" "$HOST_GID" "$HOST_USER_NS" "$HOST_NET_NS" "$HOST_PID_NS"
    test "$(stat -c '%d:%i' -- "$OWNED_ROOT")" = "$OWNED_ROOT_ID"
    test ! -L "$OWNED_ROOT" && test "$(realpath -e -- "$OWNED_ROOT")" = "$OWNED_ROOT"
    # Exact new namespace was proved above. Only change its own loopback.
    py lo
    timeout 5s /usr/sbin/ip link set dev lo up
    py topology
    py ports pre
    adb="$ANDROID_SDK_ROOT/platform-tools/adb"
    emulator="$ANDROID_SDK_ROOT/emulator/emulator"
    test -x "$adb" && test -x "$emulator"
    serial=emulator-5562
    avd="$OWNED_AVD"
    stage=INNER_READY
    adb_pid=""
    adb_id=""
    emu_pid=""
    emu_id=""
    finished=0
    proc_exact() {
        local id
        test -n "$1" && test -n "$2" || return 1
        id="$(py identity "$1" 2>/dev/null)" || return 1
        test "$id" = "$2"
    }
    server_exact() {
        proc_exact "$adb_pid" "$adb_id" && py server "$adb_pid" && proc_exact "$adb_pid" "$adb_id"
    }
    console() {
        # adb emu is the direct console branch, not a server-starting CLI shell.
        proc_exact "$emu_pid" "$emu_id" || return 1
        timeout 8s "$adb" -s "$serial" emu "$@" | tr -d '\r'
    }
    devices() {
        server_exact || return 1
        local found
        found="$(py devices)" || return 1
        server_exact || return 1
        printf '%s' "$found"
    }
    shell_query() {
        owned || return 1
        local value
        value="$(py shell "$1")" || return 1
        owned || return 1
        printf '%s' "$value"
    }
    owned() {
        local observed
        proc_exact "$emu_pid" "$emu_id" && server_exact || return 1
        observed="$(console avd name)" || return 1
        test "$observed" = "$avd"$'\nOK' || return 1
        observed="$(devices)" || return 1
        test "$observed" = DEVICE || return 1
        proc_exact "$emu_pid" "$emu_id"
    }
    wait_gone() {
        local pid="$1" id="$2" end=$((SECONDS+20))
        while proc_exact "$pid" "$id"; do
            test "$SECONDS" -lt "$end" || return 1
            sleep 1
        done
        # A changed/unknown live process is not proved gone; never signal it.
        test ! -e "/proc/$pid/stat" || {
            local state
            state="$(awk '{print $3}' "/proc/$pid/stat" 2>/dev/null)" || return 1
            test "$state" = Z || return 1
        }
        wait "$pid" 2>/dev/null || :
        test ! -e "/proc/$pid/stat"
    }
    finish_inner() {
        local rc="$1" why="$2" via="$3" ok=1
        if (( finished )); then exit 2; fi
        finished=1
        trap - EXIT
        set +e
        printf 'QA_NS_INNER_FINISH=%s;%s;%s\n' "$via" "$why" "$rc"
        # Sole exact owned emulator termination. No broad kill or retry.
        if test -n "$emu_pid"; then
            if proc_exact "$emu_pid" "$emu_id"; then
                local name
                name="$(console avd name 2>/dev/null)"
                if test "$?" = 0 && test "$name" = "$avd"$'\nOK'; then
                    if console kill >/dev/null 2>&1; then echo QA_NS_EMU_STOP=YES
                    else ok=0; echo QA_NS_EMU_STOP=HOLD; fi
                else
                    # Process is ours but console did not give the exact AVD.
                    # Do not signal the console or guess another target.
                    ok=0; echo QA_NS_EMU_STOP=IDENTITY_HOLD
                fi
            else
                ok=0; echo QA_NS_EMU_STOP=PROCESS_HOLD
            fi
            if wait_gone "$emu_pid" "$emu_id"; then echo QA_NS_EMU_GONE=YES
            else ok=0; echo QA_NS_EMU_GONE=HOLD; fi
            if observed="$(devices)" && test "$observed" = EMPTY; then echo QA_NS_SERIAL_ABSENT=YES
            else ok=0; echo QA_NS_SERIAL_ABSENT=HOLD; fi
        fi
        if test -n "$adb_pid"; then
            if server_exact; then
                if kill -TERM "$adb_pid"; then echo QA_NS_ADB_STOP=YES
                else ok=0; echo QA_NS_ADB_STOP=HOLD; fi
            else
                ok=0; echo QA_NS_ADB_STOP=IDENTITY_HOLD
            fi
            if wait_gone "$adb_pid" "$adb_id"; then echo QA_NS_ADB_GONE=YES
            else ok=0; echo QA_NS_ADB_GONE=HOLD; fi
        fi
        if py fds && py ns "$HOST_UID" "$HOST_GID" "$HOST_USER_NS" "$HOST_NET_NS" "$HOST_PID_NS" &&
           py topology && timeout 90s python3 "$helper" ports wait; then
            echo QA_NS_INNER_TERMINAL_ISOLATION=YES
        else ok=0; echo QA_NS_INNER_TERMINAL_ISOLATION=HOLD; fi
        if (( ok )); then echo QA_NS_INNER_CLEANUP=PASS
        else echo QA_NS_INNER_CLEANUP=HOLD; fi
        if (( rc == 0 && ok )) && test "$via" = EXPLICIT && test "$why" = TERMINAL_NO_APP; then
            # Positive child receipt only after every inner gate. No overwrite.
            if (set -C; printf '%s\n' 'NS24_NO_APP_CLEANUP_PASS' >"$OWNED_ROOT/inner-pass") &&
               test -f "$OWNED_ROOT/inner-pass" && test ! -L "$OWNED_ROOT/inner-pass"; then
                echo QA_NS_INNER_GATE=PASS
                exit 0
            fi
        fi
        echo QA_NS_INNER_GATE=HOLD
        exit 2
    }
    trap 'finish_inner "$?" "$stage" EXIT_FALLBACK' EXIT
    fail_inner() { finish_inner 2 "$1" EXPLICIT; }
    stage=ADB_START
    # Foreground server in exact private namespace, no CLI auto-start operations.
    "$adb" -L tcp:127.0.0.1:5037 server nodaemon >"$OWNED_ROOT/adb.out" 2>&1 &
    adb_pid=$!
    adb_id="$(py identity "$adb_pid")"
    end=$((SECONDS+15))
    while ! server_exact >/dev/null 2>&1; do
        proc_exact "$adb_pid" "$adb_id" && test "$SECONDS" -lt "$end" || fail_inner ADB_START
        sleep 1
    done
    test "$(devices)" = EMPTY || fail_inner ADB_NOT_EMPTY
    proc_exact "$adb_pid" "$adb_id" && py server "$adb_pid" initial && proc_exact "$adb_pid" "$adb_id" || fail_inner ADB_INITIAL_LISTENERS
    echo QA_NS_ADB_OWNED_SOLE_INITIAL_LISTENER=YES
    stage=EMU_START
    "$emulator" -avd "$avd" -port 5562 -no-window -no-audio -no-snapshot -wipe-data \
        -gpu swiftshader -camera-back none -camera-front none -no-boot-anim >"$OWNED_ROOT/emulator.out" 2>&1 &
    emu_pid=$!
    emu_id="$(py identity "$emu_pid")"
    stage=BOOT
    end=$((SECONDS+360))
    while test "$SECONDS" -lt "$end"; do
        proc_exact "$emu_pid" "$emu_id" && server_exact || fail_inner BOOT_OWNER
        if owned >/dev/null 2>&1 && test "$(shell_query boot 2>/dev/null)" = 1; then break; fi
        sleep 2
    done
    owned && test "$(shell_query boot)" = 1 || fail_inner BOOT
    echo QA_NS_EMULATOR_OWNED=YES
    stage=GUEST_IDENTITY
    test "$(shell_query api)" = 24
    test "$(shell_query hardware)" = ranchu
    test "$(shell_query model)" = 'Android SDK built for x86_64'
    test "$(shell_query fingerprint)" = 'Android/sdk_phone_x86_64/generic_x86_64:7.0/NYC/4174735:userdebug/test-keys'
    test "$(shell_query type)" = userdebug
    test "$(shell_query name)" = sdk_phone_x86_64
    test "$(shell_query device)" = generic_x86_64
    test "$(shell_query abi)" = x86_64
    echo QA_NS_GUEST=API24_AOSP_X86_64_REV8_RANCHU_EXACT
    four_absent() {
        local value p
        value="$(shell_query packages)" || return 1
        if test -n "$value"; then
            local line
            while IFS= read -r line; do
                [[ "$line" =~ ^package:[a-zA-Z0-9_.]+$ ]] || return 1
                [[ "$line" == package:*cn.levanll.inventory* ]] || return 1
            done <<< "$value"
        fi
        for p in cn.levanll.inventory cn.levanll.inventory.test cn.levanll.inventory.next cn.levanll.inventory.next.test; do
            if grep -Fxq "package:$p" <<< "$value"; then return 1; fi
        done
    }
    flag() {
        case "$1" in 0) printf ZERO;; 1) printf ONE;; null) printf ABSENT;; *) printf OTHER;; esac
    }
    guest_observe() {
        local label="$1" wifi mobile raw values
        owned && py topology || return 1
        raw="$(shell_query wifi)" || return 1; wifi="$(flag "$raw")"
        raw="$(shell_query mobile)" || return 1; mobile="$(flag "$raw")"
        raw="$(shell_query connections)" || return 1
        # Same strict sections as prior API24 AOSP diagnostic, but do not
        # equate guest presence with host isolation and do not change settings.
        values="$(printf '%s' "$raw" | python3 -c '
import re,sys
s=sys.stdin.read()
if len(s)>1048576: sys.exit(2)
lines=s.splitlines()
default=[x.strip() for x in lines if x.strip().startswith("Active default network:")]
start=[i for i,x in enumerate(lines) if x.strip()=="Current Networks:"]
end=[i for i,x in enumerate(lines) if x.strip()=="Metered Interfaces:"]
d="UNKNOWN"; n="UNKNOWN"
if len(default)==1:
    v=default[0].split(":",1)[1].strip()
    if v=="none": d="NONE"
    elif re.fullmatch(r"[0-9]+",v): d="PRESENT"
if len(start)==1 and len(end)==1 and start[0]<end[0]:
    n="NONEMPTY" if any(x.strip() for x in lines[start[0]+1:end[0]]) else "EMPTY"
print(d+";"+n)
')" || return 1
        [[ "$values" =~ ^(NONE|PRESENT|UNKNOWN)\;(EMPTY|NONEMPTY|UNKNOWN)$ ]] || return 1
        owned && py topology || return 1
        printf 'QA_NS_GUEST_OBSERVE=%s;WIFI=%s;MOBILE=%s;DEFAULT_CURRENT=%s\n' "$label" "$wifi" "$mobile" "$values"
    }
    stage=NO_APP
    four_absent || fail_inner NO_APP
    echo QA_NS_FOUR_ABSENT_PRE=PASS
    stage=OBSERVATION1
    guest_observe ONE || fail_inner OBSERVATION1
    sleep 2
    stage=OBSERVATION2
    guest_observe TWO || fail_inner OBSERVATION2
    stage=TERMINAL_NO_APP
    four_absent && guest_observe TERMINAL || fail_inner TERMINAL_NO_APP
    echo QA_NS_FOUR_ABSENT_TERMINAL=PASS
    finish_inner 0 TERMINAL_NO_APP EXPLICIT
fi

test "$#" = 0
test "${GITHUB_ACTIONS:-}" = true
test "${RUNNER_OS:-}" = Linux
test "${RUNNER_ENVIRONMENT:-}" = github-hosted
test "${GITHUB_RUN_ATTEMPT:-}" = 1
test "$(id -u)" != 0
umask 077
py fds
py selftest
host_uid="$(id -u)"
host_gid="$(id -g)"
host_user="$(readlink /proc/self/ns/user)"
host_net="$(readlink /proc/self/ns/net)"
host_pid="$(readlink /proc/self/ns/pid)"
runner_temp="$(realpath -e -- "${RUNNER_TEMP:?}")"
root="$(mktemp -d "$runner_temp/inventory-api24-host-ns-XXXXXXXX")"
root="$(realpath -e -- "$root")"
root_id="$(stat -c '%d:%i' -- "$root")"
sdk_root="$(realpath -e -- "${ANDROID_SDK_ROOT:-${ANDROID_HOME:?}}")"
java_home="$(realpath -e -- "${JAVA_HOME:?}")"
stage=OUTER_ROOT
finished=0
acl_changed=0
child_started=0
child_waited=0
child_pid=""
child_id=""
own_root() {
    test -d "$root" && test ! -L "$root" && test "$(realpath -e -- "$root")" = "$root" &&
    test "$(dirname -- "$root")" = "$runner_temp" &&
    [[ "$(basename -- "$root")" == inventory-api24-host-ns-* ]] &&
    test "$(stat -c '%d:%i' -- "$root")" = "$root_id"
}
kvm_id=""
acl=""
own_kvm() {
    test -c /dev/kvm && test ! -L /dev/kvm &&
    test "$(realpath -e -- /dev/kvm)" = /dev/kvm &&
    test "$(stat -Lc '%d:%i:%t:%T' -- /dev/kvm)" = "$kvm_id"
}
readonly root root_id runner_temp
finish_outer() {
    local rc="$1" why="$2" via="$3" ok=1
    if (( finished )); then exit 2; fi
    finished=1
    trap - EXIT
    set +e
    printf 'QA_NS_OUTER_FINISH=%s;%s;%s\n' "$via" "$why" "$rc"
    # Normal unshare return waits the exact PID namespace init; PID1 exit
    # tears down remaining child namespace processes. External interruption
    # or unknown child identity is not clean evidence, never broad kill.
    if (( child_started && !child_waited )); then ok=0; echo QA_NS_CHILD_WAIT=HOLD; fi
    if (( acl_changed )); then
        if (( ok )) && own_kvm && printf '%s\n' "$acl" | sudo -n setfacl --restore=- >/dev/null 2>&1 &&
           own_kvm && test "$(getfacl --absolute-names /dev/kvm)" = "$acl"; then
            echo QA_NS_OUTER_ACL=PASS
        else ok=0; echo QA_NS_OUTER_ACL=HOLD; fi
    else echo QA_NS_OUTER_ACL=NOT_CHANGED; fi
    if (( ok )) && own_root && timeout 30s rm -rf --one-file-system -- "$root" >/dev/null 2>&1 &&
       test ! -e "$root" && test ! -L "$root"; then
        echo QA_NS_OUTER_SCRATCH=ABSENT
    else ok=0; echo QA_NS_OUTER_SCRATCH=HOLD; fi
    if (( ok )); then echo QA_NS_OUTER_CLEANUP=PASS
    else echo QA_NS_OUTER_CLEANUP=HOLD; fi
    if (( ok && rc == 0 && child_waited )) && test "$via" = EXPLICIT && test "$why" = COMPLETE; then
        echo QA_NS_HOST_ISOLATION_GATE=PASS
        exit 0
    fi
    echo QA_NS_HOST_ISOLATION_GATE=HOLD
    exit 2
}
trap 'finish_outer "$?" "$stage" EXIT_FALLBACK' EXIT
own_root
test -c /dev/kvm && test ! -L /dev/kvm
kvm_id="$(stat -Lc '%d:%i:%t:%T' -- /dev/kvm)"
acl="$(getfacl --absolute-names /dev/kvm)"
test "$(grep -Fxc '# file: /dev/kvm' <<< "$acl")" = 1
test "$(grep -c '^# file:' <<< "$acl")" = 1
readonly kvm_id acl
own_kvm
mkdir -m 700 "$root/home" "$root/avd" "$root/user" "$root/tmp"
stage=SDK_IMAGE
image='system-images;android-24;default;x86_64'
image_dir="$sdk_root/system-images/android-24/default/x86_64"
test -d "$image_dir" && test ! -L "$image_dir"
test "$(realpath -e -- "$image_dir")" = "$image_dir"
timeout 10s python3 - "$image_dir" <<'PY'
import pathlib,sys,xml.etree.ElementTree as ET
root=pathlib.Path(sys.argv[1])
p=root/"package.xml"
assert p.is_file() and not p.is_symlink() and 0<p.stat().st_size<=65536
doc=ET.parse(p).getroot()
def one(e,n):
    xs=[x for x in e if x.tag.rsplit("}",1)[-1]==n]
    assert len(xs)==1
    return xs[0]
local=one(doc,"localPackage")
assert local.attrib.get("path")=="system-images;android-24;default;x86_64"
rev=one(local,"revision")
assert one(rev,"major").text=="8"
for k in ("minor","micro","preview"):
    xs=[x for x in rev if x.tag.rsplit("}",1)[-1]==k]
    assert len(xs)<=1 and (not xs or xs[0].text=="0")
d=one(local,"type-details")
assert one(d,"api-level").text=="24" and one(d,"abi").text=="x86_64"
assert one(one(d,"tag"),"id").text=="default"
p=root/"source.properties"
assert p.is_file() and not p.is_symlink() and 0<p.stat().st_size<=16384
props={}
for line in p.read_text(encoding="ascii").splitlines():
    line=line.strip()
    if not line or line.startswith("#"): continue
    k,sep,v=line.partition("=")
    assert sep and k.strip() and k.strip() not in props
    props[k.strip()]=v.strip()
assert props.get("Pkg.Revision")=="8" and props.get("AndroidVersion.ApiLevel")=="24"
assert props.get("SystemImage.TagId")=="default" and props.get("SystemImage.Abi")=="x86_64"
PY
echo QA_NS_SDK_IMAGE=API24_DEFAULT_X86_64_REV8
manager=""
for dir in "$sdk_root/cmdline-tools/latest/bin" "$sdk_root/cmdline-tools/12.0/bin" "$sdk_root/tools/bin"; do
    if ! test -d "$dir"; then continue; fi
    real="$(realpath -e -- "$dir")"
    case "$real" in "$sdk_root"/cmdline-tools/*/bin|"$sdk_root"/tools/bin) ;; *) continue;; esac
    if test -f "$real/avdmanager" && test -x "$real/avdmanager" &&
       test "$(realpath -e -- "$real/avdmanager")" = "$real/avdmanager" &&
       test -f "$real/sdkmanager" && test -x "$real/sdkmanager" &&
       test "$(realpath -e -- "$real/sdkmanager")" = "$real/sdkmanager"; then
        manager="$real"
        break
    fi
done
test -n "$manager"
avd="inventory-ns24-$(basename "$root" | tr -cd 'a-zA-Z0-9')"
stage=AVD_CREATE
printf 'no\n' | env -i PATH="$java_home/bin:/usr/bin:/bin" JAVA_HOME="$java_home" \
    HOME="$root/home" ANDROID_SDK_ROOT="$sdk_root" ANDROID_HOME="$sdk_root" \
    ANDROID_AVD_HOME="$root/avd" ANDROID_USER_HOME="$root/user" TMPDIR="$root/tmp" \
    timeout 60s "$manager/avdmanager" create avd --name "$avd" --package "$image" >"$root/avd.out" 2>&1
test -f "$root/avd/$avd.avd/config.ini" && test ! -L "$root/avd/$avd.avd/config.ini"
stage=KVM_ACL
own_kvm
acl_changed=1
sudo -n setfacl -m "u:$(id -un):rw" /dev/kvm >/dev/null 2>&1
own_kvm && test -r /dev/kvm && test -w /dev/kvm
stage=UNSHARE
# Exact single unprivileged capability attempt. No fallback or host config.
# The only uid 0 is mapped inside the new user namespace.
test -x /usr/bin/unshare && test -x /usr/sbin/ip
own_root && py fds
env -i PATH="$java_home/bin:/usr/bin:/bin" JAVA_HOME="$java_home" \
    HOME="$root/home" ANDROID_SDK_ROOT="$sdk_root" ANDROID_HOME="$sdk_root" \
    ANDROID_AVD_HOME="$root/avd" ANDROID_USER_HOME="$root/user" TMPDIR="$root/tmp" \
    OWNED_ROOT="$root" OWNED_ROOT_ID="$root_id" OWNED_AVD="$avd" HOST_UID="$host_uid" HOST_GID="$host_gid" \
    HOST_USER_NS="$host_user" HOST_NET_NS="$host_net" HOST_PID_NS="$host_pid" \
    /usr/bin/unshare --user --map-root-user --net --pid --fork --mount-proc --kill-child \
    /bin/bash "$self" --inner &
child_pid=$!
child_started=1
if child_id="$(awk '{print $22}' "/proc/$child_pid/stat" 2>/dev/null)" && [[ "$child_id" =~ ^[0-9]+$ ]]; then
    echo QA_NS_CHILD_ID=RECORDED
else
    echo QA_NS_CHILD_ID=EARLY_EXIT_OR_UNKNOWN
fi
if wait "$child_pid"; then child_rc=0; else child_rc=$?; fi
child_waited=1
# Shell has reaped its exact child. If PID reused/unknown, do not signal it.
if test -e "/proc/$child_pid/stat"; then
    echo QA_NS_CHILD_GONE=HOLD
    child_waited=0
else echo QA_NS_CHILD_GONE=YES; fi
printf 'QA_NS_UNSHARE_EXIT=%s\n' "$child_rc"
if (( child_rc != 0 || !child_waited )) || ! [[ "$child_id" =~ ^[0-9]+$ ]]; then
    finish_outer 2 UNSHARE_OR_INNER_HOLD EXPLICIT
fi
if ! own_root || ! test -f "$root/inner-pass" || test -L "$root/inner-pass" ||
   ! test "$(cat -- "$root/inner-pass")" = NS24_NO_APP_CLEANUP_PASS; then
    finish_outer 2 INNER_RECEIPT_HOLD EXPLICIT
fi
echo QA_NS_INNER_RECEIPT=PASS
finish_outer 0 COMPLETE EXPLICIT
