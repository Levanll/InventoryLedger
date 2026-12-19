set -euo pipefail
export LC_ALL=C
out=/tmp/circle-android-pilot
mkdir -p "$out"
exec > >(tee "$out/run.log") 2>&1
phase() { printf '\n[%s] %s\n' "$(date -u +%FT%TZ)" "$*"; }
phase "Verify checkout and tooling"
[[ "${CIRCLE_BRANCH:-}" == dot/circleci-android-pilot ]]
[[ "$(git remote get-url origin)" =~ [:/]Levanll/InventoryLedger(\.git)?$ ]]
git cat-file -e 'c861b2eb1bcc8ff599b278877db8293e4c22d5f8^{commit}' || git fetch --no-tags origin 'c861b2eb1bcc8ff599b278877db8293e4c22d5f8'
git checkout --detach 'c861b2eb1bcc8ff599b278877db8293e4c22d5f8'
[[ "$(git rev-parse HEAD)" == 'c861b2eb1bcc8ff599b278877db8293e4c22d5f8' ]]
[[ "$(git rev-parse HEAD^{tree})" == '34ca8679b288f7152d3bc11b86fa6c3334f7d0ed' ]]
git log -1 --format='source=%H tree=%T'
jvm="$(update-alternatives --list java | awk '/java-17.*\/bin\/java$/ {print; exit}')"
[[ -x "$jvm" ]]
export JAVA_HOME="$(dirname "$(dirname "$jvm")")"
export PATH="$JAVA_HOME/bin:$PATH"
java -version
gradle_zip=/tmp/gradle-8.9-bin.zip
curl --fail --show-error --silent --location --retry 1 --max-time 150 -o "$gradle_zip" 'https://services.gradle.org/distributions/gradle-8.9-bin.zip'
printf '%s  %s\n' 'd725d707bfabd4dfdc958c624003b3c80accc03f7037b5122c4b1d0ef15cecab' "$gradle_zip" | sha256sum -c -
unzip -q "$gradle_zip" -d /tmp/circle-gradle
gradle=/tmp/circle-gradle/gradle-8.9/bin/gradle
"$gradle" --version | tee "$out/gradle-version.txt"
grep -Fxq 'Gradle 8.9' "$out/gradle-version.txt"
sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
[[ -n "$sdk" && -d "$sdk" ]] || { echo 'Android SDK is missing'; exit 1; }
export ANDROID_HOME="$sdk" ANDROID_SDK_ROOT="$sdk"
emulator="$sdk/emulator/emulator"
adb="$sdk/platform-tools/adb"
"$emulator" -version
stat -c 'KVM %F %a %U:%G' /dev/kvm
test -c /dev/kvm && test -r /dev/kvm && test -w /dev/kvm
"$emulator" -accel-check
image='system-images;android-34;google_apis;x86_64'
sdkmanager="$(command -v sdkmanager)"
avdmanager="$(command -v avdmanager)"
test -x "$sdkmanager" && test -x "$avdmanager"
test -r "$sdk/licenses/android-sdk-license" || { echo 'Android SDK license missing on runner image'; exit 1; }
phase "Prepare Android SDK and emulator image (7 min)"
timeout --kill-after=15s 420 "$sdkmanager" --sdk_root="$sdk" --install 'platforms;android-34' 'build-tools;34.0.0' "$image" </dev/null
cat "$sdk/system-images/android-34/google_apis/x86_64/source.properties"
phase "Build app and instrumentation APKs without an emulator (14 min)"
timeout --kill-after=20s 840 "$gradle" --no-daemon --console=plain :app:assembleDebug :app:testDebugUnitTest :app:assembleDebugAndroidTest || {
  rc=$?
  phase "Gradle build failed (exit $rc); emulator was not started"
  exit "$rc"
}
phase "Verify the debug APK pair before starting the emulator"
app_id='cn.levanll.inventory'
runner=androidx.test.runner.AndroidJUnitRunner
aapt="$sdk/build-tools/34.0.0/aapt"
apksigner="$sdk/build-tools/34.0.0/apksigner"
mapfile -t app < <(find app/build/outputs/apk/debug -maxdepth 1 -name '*.apk')
mapfile -t test_apk < <(find app/build/outputs/apk/androidTest/debug -maxdepth 1 -name '*.apk')
[[ "${#app[@]}" == 1 && "${#test_apk[@]}" == 1 ]]
sha256sum "$app" "$test_apk" | tee "$out/debug-apk-sha256.txt"
"$aapt" dump badging "$app" >"$out/app-identity.txt"
"$aapt" dump badging "$test_apk" >"$out/test-identity.txt"
grep -Fq "package: name='$app_id'" "$out/app-identity.txt"
grep -Fxq application-debuggable "$out/app-identity.txt"
grep -Fq "package: name='$app_id.test'" "$out/test-identity.txt"
for apk in "$app" "$test_apk"; do
  "$apksigner" verify --print-certs "$apk" >"$out/$(basename "$apk").cert.txt"
  grep -E '^Signer #1 certificate DN: .*CN=Android Debug([, ]|$)' "$out/$(basename "$apk").cert.txt"
  [[ "$(grep -c '^Signer #[0-9]* certificate SHA-256 digest:' "$out/$(basename "$apk").cert.txt")" == 1 ]]
done
cmp <(grep 'certificate SHA-256 digest:' "$out/$(basename "$app").cert.txt") \
    <(grep 'certificate SHA-256 digest:' "$out/$(basename "$test_apk").cert.txt")
phase "Launch fresh API 34 emulator after verified APKs"
export ANDROID_AVD_HOME="$(mktemp -d /tmp/circle-pilot-avd.XXXXXX)"
printf 'no\n' | "$avdmanager" create avd --name circle-pilot-api34 --package "$image"
"$adb" start-server
[[ -z "$("$adb" devices | sed '1d;/^[[:space:]]*$/d')" ]]
serial=emulator-5554
d=("$adb" -s "$serial")
"$emulator" -avd circle-pilot-api34 -port 5554 -accel on -no-snapshot -wipe-data \
  -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect -camera-front none -camera-back none \
  >"$out/emulator.log" 2>&1 &
emupid=$!
trap 'rc=$?; trap - EXIT; tail -n 100 "$out/emulator.log" || true; timeout 10 "$adb" devices -l || true; if [[ "$rc" -ne 0 ]]; then timeout 10 "${d[@]}" logcat -d -t 300 >"$out/logcat.txt" 2>&1 || true; fi; timeout 10 "${d[@]}" emu kill || true; kill "$emupid" 2>/dev/null || true; exit "$rc"' EXIT
phase "Wait for Android boot and package manager (320 s)"
deadline=$((SECONDS + 320))
booted=false
while (( SECONDS < deadline )); do
  kill -0 "$emupid"
  if [[ "$(timeout 6 "${d[@]}" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)" == 1 ]] &&
    timeout 8 "${d[@]}" shell pm path android 2>/dev/null | grep -q '^package:'; then
    booted=true; break
  fi
  sleep 4
done
[[ "$booted" == true ]] || { phase "Emulator boot/readiness timed out"; exit 124; }
phase "Check booted guest identity"
prop() { timeout 8 "${d[@]}" shell getprop "$1" | tr -d '\r'; }
api="$(prop ro.build.version.sdk)"; abi="$(prop ro.product.cpu.abi)"
hw="$(prop ro.hardware)"; fingerprint="$(prop ro.build.fingerprint)"
printf 'Guest SDK=%s ABI=%s hardware=%s fingerprint=%s locale=%s\n' "$api" "$abi" "$hw" "$fingerprint" "$(prop persist.sys.locale)"
[[ "$api" == 34 && "$abi" == x86_64 ]]
[[ "$fingerprint" == *sdk_gphone* ]]
installed="$(timeout 10 "${d[@]}" shell pm list packages | tr -d '\r')"
! grep -Fxq "package:$app_id" <<<"$installed" || exit 1
! grep -Fxq "package:$app_id.test" <<<"$installed" || exit 1
phase "Install the verified debug APK pair"
timeout 90 "${d[@]}" install "$app"
timeout 90 "${d[@]}" install "$test_apk"
timeout 10 "${d[@]}" shell pm list instrumentation "$app_id" | tr -d '\r' >"$out/runner-identity.txt"
grep -Fxq "instrumentation:$app_id.test/$runner (target=$app_id)" "$out/runner-identity.txt"
phase "Run and verify the three expiry-batch fixtures (5 min)"
timeout --kill-after=10s 300 "${d[@]}" shell am instrument -w -r -e class 'cn.levanll.inventory.domain.InboundExpiryRoomTest' -e 'disposableEmulator' true \
    "$app_id.test/$runner" | tee "$out/instrumentation.txt"
python3 - "$out/instrumentation.txt" 'cn.levanll.inventory.domain.InboundExpiryRoomTest' 'mixedExpiryConflictDoesNotMutateRowsRecordsOrMemos' 'equalEffectiveDeadlineMergesAndKeepsExistingExpiryTuple' 'zeroStockRefillCanClearOldExpiry' <<'PY'
from collections import Counter
import re, sys
from pathlib import Path
raw = Path(sys.argv[1]).read_text()
target = sys.argv[2]
expected = Counter(sys.argv[3:])
started, passed = Counter(), Counter()
fields = {}
def require(check, detail):
    if not check:
        raise SystemExit(detail)
for line in raw.splitlines():
    if line.startswith("INSTRUMENTATION_STATUS: "):
        key, _, value = line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
        fields[key] = value.strip()
    elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
        code = int(line.split(": ", 1)[1])
        require(code in (0, 1), f"Unexpected status ({code}) for {fields}")
        if code == 0 or "test" in fields or "class" in fields:
            require(fields.get("class") == target and fields.get("test") in expected,
                    f"Unexpected or missing fixture identity: {fields}")
            name = fields["test"]
            if code == 1:
                require(started[name] == 0, f"Duplicate start: {name}")
                started[name] += 1
            else:
                require(started[name] == 1 and passed[name] == 0, f"Unmatched pass: {name}")
                passed[name] += 1
        fields = {}
require(not fields and started == passed == expected, f"Wrong case counts: {started=}, {passed=}, {expected=}")
require(re.findall(r"(?m)^INSTRUMENTATION_CODE:\s*(-?\d+)$", raw) == ["-1"],
        "No single successful instrumentation completion")
require(re.search(rf"(?m)^(?:INSTRUMENTATION_RESULT: stream=)?\s*OK \({len(expected)} tests?\)\s*$", raw)
        and not re.search(r"FAILURES!!!|INSTRUMENTATION_FAILED|shortMsg=", raw),
        "Runner summary missing or reported failure")
for name in sorted(passed):
    print(f"PASS {target}#{name}")
PY
