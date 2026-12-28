#!/usr/bin/env bash
set -euo pipefail
# Unique hosted debug fixture only. Synthetic TLS keys generated here,
# never existing app signing credentials, system trust, or user files.
test "$GITHUB_ACTIONS" = true
test "$RUNNER_ENVIRONMENT" = github-hosted
test "$RUNNER_OS" = Linux
test "$GITHUB_RUN_ATTEMPT" = 1
test "$(id -u)" != 0
umask 077
test -z "$(git status --porcelain --untracked-files=all)"
workspace="$(realpath -e -- "$GITHUB_WORKSPACE")"
test "$(pwd -P)" = "$workspace"
test ! -L "$workspace"
runner_temp="$(realpath -e -- "$RUNNER_TEMP")"
root="$(mktemp -d "$runner_temp/inventory-synthetic-tls-XXXXXXXX")"
root="$(realpath -e -- "$root")"
root_id="$(stat -c '%d:%i' -- "$root")"
readonly workspace runner_temp root root_id
own_root(){
  [[ -d "$root" && ! -L "$root" &&
     "$(realpath -e -- "$root")" == "$root" &&
     "$(dirname -- "$root")" == "$runner_temp" &&
     "$(basename -- "$root")" == inventory-synthetic-tls-* &&
     "$(stat -c '%d:%i' -- "$root")" == "$root_id" ]]
}
paths=(
  app/src/debug/res/raw/qa_trusted_ca.pem
  app/src/androidTest/assets/qa-server-good.p12
  app/src/androidTest/assets/qa-server-foreign.p12
)
declare -a ids hashes
cleanup(){
  local rc=$? i p actual ok=1 links
  trap - EXIT
  for i in 0 1 2; do
    p="$workspace/${paths[$i]}"
    if [[ -n "${ids[$i]:-}" ]]; then
      if [[ -f "$p" && ! -L "$p" ]] &&
           [[ "$(realpath -e -- "$p")" = "$p" ]] &&
           [[ "$(stat -c '%d:%i' -- "$p")" = "${ids[$i]}" ]] &&
           actual="$(sha256sum -- "$p")" &&
           [[ "${actual%% *}" = "${hashes[$i]}" ]]; then
        rm -- "$p" || ok=0
      else ok=0; fi
      [[ ! -e "$p" && ! -L "$p" ]] || ok=0
    else
      [[ ! -e "$p" && ! -L "$p" ]] || ok=0
    fi
  done
  if own_root && links="$(find "$root" -xdev -type l -print -quit)" && [[ -z "$links" ]] && own_root; then
    timeout 30s rm -rf --one-file-system -- "$root" || ok=0
    [[ ! -e "$root" && ! -L "$root" ]] || ok=0
  else ok=0; fi
  if ((ok)); then echo QA_TLS_EPHEMERAL_SOURCE_CLEANUP=PASS
  else echo QA_TLS_EPHEMERAL_SOURCE_CLEANUP=HOLD; rc=2; fi
  exit "$rc"
}
trap cleanup EXIT
# Existing ancestors must be exact non-link paths. Create only known new
# directories if absent. Never delete unrelated/pre-existing directories.
for d in app app/src app/src/debug app/src/debug/res app/src/androidTest; do
  test -d "$workspace/$d"
  test ! -L "$workspace/$d"
  test "$(realpath -e -- "$workspace/$d")" = "$workspace/$d"
done
for d in app/src/debug/res/raw app/src/androidTest/assets; do
  if [[ ! -e "$workspace/$d" && ! -L "$workspace/$d" ]]; then mkdir -- "$workspace/$d"; fi
  test -d "$workspace/$d"
  test ! -L "$workspace/$d"
  test "$(realpath -e -- "$workspace/$d")" = "$workspace/$d"
done
for p in "${paths[@]}"; do
  test ! -e "$workspace/$p"
  test ! -L "$workspace/$p"
done
command -v openssl >/dev/null
own_root
cat > "$root/leaf.ext" <<'EOF'
basicConstraints=critical,CA:FALSE
keyUsage=critical,digitalSignature,keyEncipherment
extendedKeyUsage=serverAuth
subjectAltName=DNS:inventory-fixture.invalid
EOF
for kind in good foreign; do
  timeout 30s openssl req -new -x509 -newkey rsa:2048 -nodes -sha256 -days 2 \
    -subj "/CN=Inventory synthetic $kind CA" \
    -addext 'basicConstraints=critical,CA:TRUE,pathlen:0' \
    -addext 'keyUsage=critical,keyCertSign,cRLSign' \
    -keyout "$root/$kind-ca.key" -out "$root/$kind-ca.pem" >/dev/null 2>&1
  timeout 30s openssl req -new -newkey rsa:2048 -nodes -sha256 \
    -subj '/CN=inventory-fixture.invalid' \
    -keyout "$root/$kind-leaf.key" -out "$root/$kind-leaf.csr" >/dev/null 2>&1
  timeout 30s openssl x509 -req -sha256 -days 1 -set_serial 1 \
    -in "$root/$kind-leaf.csr" -CA "$root/$kind-ca.pem" -CAkey "$root/$kind-ca.key" \
    -extfile "$root/leaf.ext" -out "$root/$kind-leaf.pem" >/dev/null 2>&1
  timeout 10s openssl verify -no-CApath -no-CAstore -CAfile "$root/$kind-ca.pem" \
    -verify_hostname inventory-fixture.invalid "$root/$kind-leaf.pem" >/dev/null 2>&1
  timeout 20s openssl pkcs12 -export -name synthetic-server \
    -inkey "$root/$kind-leaf.key" -in "$root/$kind-leaf.pem" -certfile "$root/$kind-ca.pem" \
    -passout pass:synthetic-only -out "$root/$kind.p12" \
    -keypbe PBE-SHA1-3DES -certpbe PBE-SHA1-3DES -macalg sha1 >/dev/null 2>&1
done
# Both leaves independently valid under their own distinct CAs and same
# synthetic SAN. Check exact negative reasons, never count a timeout as proof.
set +e
wrong="$(timeout 10s openssl verify -no-CApath -no-CAstore -CAfile "$root/good-ca.pem" \
    -verify_hostname wrong-fixture.invalid "$root/good-leaf.pem" 2>&1)"; wrong_rc=$?
foreign="$(timeout 10s openssl verify -no-CApath -no-CAstore -CAfile "$root/good-ca.pem" \
    -verify_hostname inventory-fixture.invalid "$root/foreign-leaf.pem" 2>&1)"; foreign_rc=$?
set -e
test "$wrong_rc" = 2
test "$foreign_rc" = 2
grep -Fq 'error 62 at 0 depth lookup: hostname mismatch' <<< "$wrong"
grep -Fq 'error 20 at 0 depth lookup: unable to get local issuer certificate' <<< "$foreign"
test "$(sha256sum "$root/good-ca.pem" | cut -d' ' -f1)" != "$(sha256sum "$root/foreign-ca.pem" | cut -d' ' -f1)"
echo QA_TLS_SYNTHETIC_CERT_CHAIN=PASS
sources=("$root/good-ca.pem" "$root/good.p12" "$root/foreign.p12")
for i in 0 1 2; do
  own_root
  src="${sources[$i]}"; p="$workspace/${paths[$i]}"
  test -f "$src"; test ! -L "$src"
  test ! -e "$p"; test ! -L "$p"
  test "$(realpath -e -- "$(dirname -- "$p")")" = "$(dirname -- "$p")"
  (set -o noclobber; cat -- "$src" > "$p")
  test -f "$p"; test ! -L "$p"
  ids[$i]="$(stat -c '%d:%i' -- "$p")"
  actual="$(sha256sum -- "$p")"; hashes[$i]="${actual%% *}"
  cmp -s -- "$src" "$p"
done
# No raw CA private key or leaf key enters application source. Two
# disposable server PKCS12 files are scoped to androidTest assets only.
timeout 17m gradle --no-daemon --stacktrace :app:assembleDebug :app:assembleDebugAndroidTest
app=app/build/outputs/apk/debug/app-debug.apk
testapk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
test -f "$app"; test ! -L "$app"; test -f "$testapk"; test ! -L "$testapk"
python3 - "$app" "$testapk" "${sources[@]}" <<'PY'
import pathlib,sys,zipfile
app,test=map(pathlib.Path,sys.argv[1:3])
sources=list(map(pathlib.Path,sys.argv[3:]))
def exact(z,path,source):
    matches=[x for x in z.infolist() if x.filename==path]
    assert len(matches)==1 and 0<matches[0].file_size<=32768
    assert source.is_file() and not source.is_symlink() and source.stat().st_size==matches[0].file_size
    assert z.read(matches[0])==source.read_bytes()
def unique(z):
    names=z.namelist()
    assert len(names)==len(set(names))
    return set(names)
with zipfile.ZipFile(app) as a,zipfile.ZipFile(test) as t:
    an=unique(a);tn=unique(t)
    assert "res/xml/qa_tls_network_security.xml" in an
    exact(a,"res/raw/qa_trusted_ca.pem",sources[0])
    exact(t,"assets/qa-server-good.p12",sources[1])
    exact(t,"assets/qa-server-foreign.p12",sources[2])
    assert not any(x.endswith((".key",".p12")) for x in an)
    assert "res/raw/qa_trusted_ca.pem" not in tn
    assert "res/xml/qa_tls_network_security.xml" not in tn
print("QA_TLS_DEBUG_ASSET_SCOPE_EXACT=PASS")
PY
