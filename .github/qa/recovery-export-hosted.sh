#!/usr/bin/env bash
set -euo pipefail
# Fresh GitHub-hosted disposable VM only. Never run on the user's computer.
stage() { echo "QA_RECOVERY_PREFLIGHT=$1"; }
stage HOSTED_LINUX
test "${GITHUB_ACTIONS:-}" = true
test "${RUNNER_OS:-}" = Linux
test "${RUNNER_ENVIRONMENT:-}" = github-hosted
test "$(id -u)" != 0
stage PRIVATE_ROOT
runner_temp="$(realpath -e -- "$RUNNER_TEMP")"
root="$(mktemp -d "$runner_temp/recovery-export-debug-XXXXXXXX")"
root="$(realpath -e -- "$root")"
case "$(basename "$root")" in recovery-export-debug-*) ;; *) exit 2;; esac
test "$(dirname "$root")" = "$runner_temp"
serial=emulator-5562
pid=""
identity=""
owned=false
avd=""
acl=""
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
    if test -n "$acl"; then
        sudo -n setfacl --restore="$acl" || clean=false
    fi
    # Root cleanup only when exact process and serial are absent and tree has
    # no symbolic links. AVD internal links would mean HOLD, no recursive delete.
    links="$(find "$root" -type l -print -quit)" || clean=false
    if test "$clean" = true && test "$(realpath -e -- "$root")" = "$root" \
       && test "$(dirname "$root")" = "$(realpath -e -- "$RUNNER_TEMP")" \
       && test -z "$links"; then
        rm -rf -- "$root" || clean=false
        test ! -e "$root" || clean=false
    else
        clean=false
    fi
    if test "$clean" = true; then echo 'QA_RECOVERY_CLEANUP=PASS'; else echo 'QA_RECOVERY_CLEANUP=HOLD'; fi
    if test "$status" = 0 && test "$clean" = true; then
        echo 'QA_RECOVERY_GATE=PASS'
        exit 0
    fi
    echo 'QA_RECOVERY_GATE=HOLD'
    exit 2
}
trap cleanup EXIT
stage KVM_DEVICE
test -c /dev/kvm
test ! -L /dev/kvm
if ! test -r /dev/kvm || ! test -w /dev/kvm; then
    stage KVM_ACL
    # Exact local device on a fresh GitHub-hosted disposable VM only.
    # Never use chmod or modify any other user/device/host setting.
    command -v setfacl >/dev/null
    command -v getfacl >/dev/null
    acl="$root/kvm.acl"
    getfacl --absolute-names /dev/kvm > "$acl"
    sudo -n setfacl -m "u:$(id -un):rw" /dev/kvm >/dev/null 2>&1
fi
stage KVM_ACCESS
test -w /dev/kvm
test -r /dev/kvm
stage SDK_ROOT
export ANDROID_SDK_ROOT="$(realpath -e -- "${ANDROID_SDK_ROOT:-${ANDROID_HOME:?SDK unavailable}}")"
test -d "$ANDROID_SDK_ROOT"
export ANDROID_AVD_HOME="$root/avd"
export ANDROID_USER_HOME="$root/user"
stage AVD_ROOT
mkdir -m 700 "$ANDROID_AVD_HOME" "$ANDROID_USER_HOME"
avd="recovery-export-$(basename "$root" | tr -cd 'a-zA-Z0-9')"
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
[[ "$identity" =~ ^[0-9]+$ ]]
stage AVD_BOOT
deadline=$((SECONDS+360))
while test "$SECONDS" -lt "$deadline"; do
    if test ! -e "/proc/$pid/stat" || test "$(awk '{print $22}' "/proc/$pid/stat")" != "$identity"; then exit 2; fi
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
shell() { timeout 20s adb -s "$serial" shell "$@" | tr -d '\r'; }
owned() {
    test "$owned" = true || return 1
    test -n "$identity" && test -e "/proc/$pid/stat" &&
        test "$(awk '{print $22}' "/proc/$pid/stat")" = "$identity" || return 1
    test "$(timeout 8s adb -s "$serial" emu avd name | head -n1 | tr -d '\r')" = "$avd" || return 1
    test "$(timeout 10s adb devices | tr -d '\r' | sed '1d;/^[[:space:]]*$/d')" = "$serial"$'\tdevice' || return 1
    test "$(shell getprop ro.build.version.sdk)" = 34 || return 1
    test "$(shell getprop ro.hardware)" = ranchu || return 1
    test "$(shell getprop ro.product.model)" = sdk_gphone64_x86_64 || return 1
    test "$(shell getprop ro.build.fingerprint)" = 'google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys' || return 1
    test "$(shell getprop ro.build.type)" = userdebug || return 1
}
owned
printf 'QA_RECOVERY_API=34\nQA_RECOVERY_MODEL=sdk_gphone64_x86_64\nQA_RECOVERY_HARDWARE=ranchu\nQA_RECOVERY_FINGERPRINT=google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys\n'
locale="$(shell getprop persist.sys.locale)"
if test -z "$locale"; then locale="$(shell getprop ro.product.locale)"; fi
test "$locale" = en-US
shell wm size 1080x1920 >/dev/null
shell wm density 360 >/dev/null
shell settings put system font_scale 1.0 >/dev/null
shell input keyevent KEYCODE_WAKEUP >/dev/null
shell wm dismiss-keyguard >/dev/null
grep -Eq '^(Physical|Override) size: 1080x1920$' <<< "$(shell wm size | tail -n1)"
grep -Eq '^(Physical|Override) density: 360$' <<< "$(shell wm density | tail -n1)"
test "$(shell settings get system font_scale)" = 1.0
shell cmd connectivity airplane-mode enable >/dev/null
shell svc wifi disable >/dev/null
shell svc data disable >/dev/null
offline() {
    test "$(shell settings get global airplane_mode_on)" = 1 &&
    test "$(shell settings get global mobile_data)" = 0 &&
    grep -qi 'Wifi is disabled' <<< "$(shell cmd wifi status)" &&
    grep -Fxq 'Active default network: none' <<< "$(shell dumpsys connectivity | sed 's/^[[:space:]]*//')"
}
end=$((SECONDS+20))
while ! offline; do test "$SECONDS" -lt "$end"; sleep 1; done
echo QA_RECOVERY_OWNED_OFFLINE=PASS
for pkg in cn.levanll.inventory cn.levanll.inventory.test cn.levanll.inventory.next cn.levanll.inventory.next.test; do
    listed="$(shell pm list packages "$pkg")"
    if grep -Fxq "package:$pkg" <<< "$listed"; then exit 1; fi
done
app=app/build/outputs/apk/debug/app-debug.apk
testapk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
install_exact() {
    local s
    s="$(timeout 60s adb -s "$serial" install "$@" | tr -d '\r')"
    test "$(grep -Fxc Success <<< "$s")" = 1
}
install_exact "$app"
install_exact -t "$testapk"
verify_installed() {
    local p apk found listed
    for p in cn.levanll.inventory.next cn.levanll.inventory.next.test; do
        test "$(grep -Fxc "package:$p" <<< "$(shell pm list packages "$p")")" = 1
        found="$(shell pm path "$p")"
        [[ "$found" =~ ^package:/data/app/[A-Za-z0-9_./~+=-]+/base\.apk$ ]]
        if test "$p" = cn.levanll.inventory.next; then apk="$app"; else apk="$testapk"; fi
        rm -f -- "$root/installed.apk"
        timeout 45s adb -s "$serial" pull "${found#package:}" "$root/installed.apk" >/dev/null
        cmp -s -- "$apk" "$root/installed.apk"
    done
    for p in cn.levanll.inventory cn.levanll.inventory.test; do
        listed="$(shell pm list packages "$p")"
        if grep -Fxq "package:$p" <<< "$listed"; then return 1; fi
    done
    test "$(shell pm list instrumentation cn.levanll.inventory.next)" = 'instrumentation:cn.levanll.inventory.next.test/androidx.test.runner.AndroidJUnitRunner (target=cn.levanll.inventory.next)'
}
verify_installed
echo QA_RECOVERY_APK_INSTALL_EXACT=PASS
owned
offline
stage SYSTEM_PICKER_RESOLVE
# Read-only resolution of the exact system intent, outside app package
# visibility filtering. Never change permissions/queries or select alternatives.
resolved="$(shell cmd package resolve-activity --brief --user 0 -a android.intent.action.CREATE_DOCUMENT -c android.intent.category.OPENABLE -t application/json)"
component="$(printf '%s\n' "$resolved" | sed '/^[[:space:]]*$/d' | tail -n1)"
test "$(printf '%s\n' "$resolved" | grep -c '/')" = 1
case "$component" in
    com.android.documentsui/.picker.PickActivity|com.android.documentsui/com.android.documentsui.picker.PickActivity|com.google.android.documentsui/com.android.documentsui.picker.PickActivity|com.google.android.documentsui/.picker.PickActivity|com.google.android.documentsui/com.google.android.documentsui.picker.PickActivity) ;;
    *) exit 2 ;;
esac
picker="${component%%/*}"
activity="${component#*/}"
if [[ "$activity" == .* ]]; then activity="$picker$activity"; fi
component="$picker/$activity"
listed="$(shell pm list packages -s "$picker")"
test "$(grep -Fxc "package:$picker" <<< "$listed")" = 1
echo QA_RECOVERY_SYSTEM_PICKER_PIN=PASS
if version_listing="$(shell pm list packages -s --show-versioncode "$picker")" &&
   version_line="$(printf '%s\n' "$version_listing" | grep -F "package:$picker versionCode:")" &&
   [[ "$version_line" =~ ^package:[a-z.]+[[:space:]]versionCode:[0-9]+$ ]] &&
   test "${version_line%% *}" = "package:$picker"; then
    printf 'QA_RECOVERY_DOCUMENTSUI_VERSION_CODE=%s\n' "${version_line##*versionCode:}"
else
    echo QA_RECOVERY_DOCUMENTSUI_VERSION_CODE=UNAVAILABLE
fi
first=true
for profile in 240-1 320-2 400-1; do
    owned
    offline
    verify_installed
    if test "$first" = false; then
        # Only after prior exact synthetic case passed, never an existing user app/device.
        test "$(shell pm clear --user 0 cn.levanll.inventory.next)" = Success
    fi
    first=false
    case "$profile" in
        240-1) size=540x1440; font=1.0 ;;
        320-2) size=720x1440; font=2.0 ;;
        400-1) size=900x1600; font=1.0 ;;
        *) exit 1 ;;
    esac
    owned
    shell wm size "$size" >/dev/null
    shell wm density 360 >/dev/null
    shell settings put system font_scale "$font" >/dev/null
    test "$(shell wm size | tail -n1)" = "Override size: $size"
    grep -Eq '^(Physical|Override) density: 360$' <<< "$(shell wm density | tail -n1)"
    test "$(shell settings get system font_scale)" = "$font"
    printf 'QA_RECOVERY_COMPACT_HOST_PROFILE=%s;%s;360;%s\n' "$profile" "$size" "$font"
    owned
    offline
    PYTHONDONTWRITEBYTECODE=1 python3 .github/qa/recovery-export-gate.py "$ANDROID_SDK_ROOT/platform-tools/adb" "$serial" "$PWD" "$picker" "$component" "$avd" "$profile"
    owned
    testpkg=cn.levanll.inventory.next.test
    uidline="$(shell pm list packages -U "$testpkg")"
    [[ "$uidline" =~ ^package:cn\.levanll\.inventory\.next\.test[[:space:]]uid:(1[0-9]{4})$ ]]
    test "$(shell run-as "$testpkg" id -u)" = "${BASH_REMATCH[1]}"
    shell "run-as cn.levanll.inventory.next.test sh -c 'test ! -e app_qa-recovery-documents/good.json && test ! -L app_qa-recovery-documents/good.json && test ! -e app_qa-recovery-documents/denied.json && test ! -L app_qa-recovery-documents/denied.json && test ! -e shared_prefs/qa-recovery-receipts.xml && test ! -L shared_prefs/qa-recovery-receipts.xml'" >/dev/null
    echo "QA_RECOVERY_COMPACT_PROVIDER_NO_DOCUMENT=$profile;PASS"
done
echo 'QA_RECOVERY_COMPACT_RUNTIME=PASS; 3 exact methods; 6 locale/profile cases; zero skipped; no picker launch'
owned
offline
verify_installed
echo QA_RECOVERY_TERMINAL_IDENTITY_OFFLINE=PASS
