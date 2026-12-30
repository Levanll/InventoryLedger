#!/usr/bin/env python3
"""Actual signed original v1.4.4→v1.4.5 direct synthetic feature route; offline owned API34 only."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import selectors
import signal
import sys
import time
import urllib.request
import urllib.error
import urllib.parse
import xml.etree.ElementTree as ET

PROFILES = {"inventory": ("Levanll/InventoryLedger", "cn.levanll.inventory",
             "cn.levanll.inventory.MainActivity", "1.4.4", 10,
             "PENDING_EXACT_DRAFT_TAG", "InventoryLedger-1.4.4.apk")}
PKG="cn.levanll.inventory"
REPO="Levanll/InventoryLedger"
CERT="8a15bedb28f4b45fec8151a8a017c2a4ae91fee42b04d15b2d3c4a8226251fbd"
OLD_PROFILES={10:{"cert_sha256":"8a15bedb28f4b45fec8151a8a017c2a4ae91fee42b04d15b2d3c4a8226251fbd","version":"1.4.4","source":"212d9b82cb778cbda02ed96c84a349e1dd82689c","tag":"v1.4.4","release_id":502544966,"asset_id":971127028,"signed_sha256":"9070c2a68d0bd6a5dbad2e17e17362b2b2ccaaa421604a59d3fe725e877e0c98","signed_bytes":3041675,"asset_name":"InventoryLedger-1.4.4.apk","target_commitish":"original/inventory-v1.4.4-candidate-20261227","tag_ref_sha":"212d9b82cb778cbda02ed96c84a349e1dd82689c","tag_ref_type":"commit","draft":False,"prerelease":False}}
NEW_PROFILE={"cert_sha256":"8a15bedb28f4b45fec8151a8a017c2a4ae91fee42b04d15b2d3c4a8226251fbd","version":"1.4.5","source":"8153929efd2e41968a1b9a2e0b8bdda5ca3915b6","tag":"v1.4.5","release_id":503954985,"asset_id":971797873,"signed_sha256":"179d7476319f0bf44c947a696c70065dbf60b58698725bae022821303709c38f","signed_bytes":3074443,"asset_name":"InventoryLedger-1.4.5.apk","target_commitish":"8153929efd2e41968a1b9a2e0b8bdda5ca3915b6","tag_ref_sha":"8153929efd2e41968a1b9a2e0b8bdda5ca3915b6","tag_ref_type":"absent","draft":True,"prerelease":False}
CANDIDATE_BRANCH="main"
PRODUCT_TREE="dd1cc5862eee23e0d958a53e805a0ad526c71eca"
OLD_CODE=None
ACTIVE="UpgradeActiveA"
SHA = re.compile(r"[0-9a-f]{64}")
COMMIT = re.compile(r"[0-9a-f]{40}")
PHASE = "START"
FETCH_STAGE = "TOKEN"


def fetch_stage(name):
    global FETCH_STAGE
    FETCH_STAGE = name


def fetch_diagnostic(status):
    # Stage and status are fixed local labels, never URL, headers or body.
    print("QA_SIGNED_SMOKE_DRAFT_STAGE=" + FETCH_STAGE + ":" + status, flush=True)


class Hold(Exception):
    pass


def check(condition):
    if not condition:
        raise Hold()


def phase(name):
    global PHASE
    PHASE = name


def passed():
    print("QA_COMPAT_" + PHASE + "=PASS", flush=True)


def load_pins(path,legacy):
    global OLD_CODE
    check(legacy==10 and OLD_CODE is None)
    p=json.loads(Path(path).read_text(encoding="utf-8"))
    check(p=={"old":OLD_PROFILES[10],"new":NEW_PROFILE,
              "candidate_branch":CANDIDATE_BRANCH,"legacy_code":10})
    OLD_CODE=10
    return p


def fingerprint(path):
    h = hashlib.sha256()
    size = 0
    with open(path, "rb") as src:
        for chunk in iter(lambda: src.read(65536), b""):
            size += len(chunk)
            check(size <= 128 * 1024 * 1024)
            h.update(chunk)
    return h.hexdigest(), size


def expect_file(path, p):
    check(fingerprint(path) == (p["signed_sha256"], p["signed_bytes"]))


class AssetRedirect(urllib.request.HTTPRedirectHandler):
    def http_error_302(self,req,fp,code,msg,headers):
        # Guard urllib's entire redirect entry, including malformed Location
        # and forbidden scheme failures before redirect_request is called.
        # A successful super call already closes the OLD redirect response
        # and returns a separate live response; never close that returned one.
        try:
            return super().http_error_302(req,fp,code,msg,headers)
        except BaseException:
            if not getattr(fp,"closed",False):fp.close()
            raise

    http_error_301=http_error_303=http_error_307=http_error_308=http_error_302

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        try:
            url = urllib.parse.urlparse(newurl)
            check(code==302 and req.get_method()=="GET" and url.scheme == "https" and url.hostname in
                  {"release-assets.githubusercontent.com", "objects.githubusercontent.com"}
                  and not url.username and not url.password and url.port in (None, 443))
        except (Hold, ValueError):
            # urllib's redirect handler does not close fp if this method raises.
            # Reject without reading its body, and close the exact response.
            fp.close()
            raise Hold() from None
        # Never propagate the API credential across the signed asset redirect.
        return urllib.request.Request(newurl, headers={"Accept": "application/octet-stream"})


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def http_error_302(self,req,fp,code,msg,headers):
        # Reject every redirect at the entry, not after urllib parses Location.
        # Never read the body or inspect/resolve the untrusted destination.
        fp.close()
        raise Hold()

    http_error_301=http_error_303=http_error_307=http_error_308=http_error_302

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        # Also fail closed if directly called outside the entry override.
        fp.close()
        raise Hold()


def request(repo, path, token, accept, binary=False):
    # Fixed repo and exact IDs only; no arbitrary caller URL.
    url = "https://api.github.com/repos/" + repo + "/" + path
    check(repo==REPO)
    asset_paths={"releases/assets/971127028","releases/assets/971797873"}
    allowed=asset_paths|{"releases/502544966","releases/503954985","releases/latest",
        "releases/tags/v1.4.5","git/ref/heads/main","git/ref/tags/v1.4.4",
        "git/ref/tags/v1.4.5","git/commits/8153929efd2e41968a1b9a2e0b8bdda5ca3915b6"}
    check(path in allowed and (not binary or (path in asset_paths and token and accept=="application/octet-stream"))
          and (binary or accept=="application/vnd.github+json"))
    headers={"Accept":accept,"X-GitHub-Api-Version":"2022-11-28",
             "User-Agent":"inventory-original-release-smoke"}
    if token: headers["Authorization"]="Bearer "+token
    req=urllib.request.Request(url,method="GET",headers=headers)
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), AssetRedirect() if binary else NoRedirect())
    return opener.open(req, timeout=30)


def json_api(repo, path, token):
    with request(repo, path, token, "application/vnd.github+json") as response:
        check(response.status == 200)
        raw = response.read(2 * 1024 * 1024 + 1)
        check(len(raw) <= 2 * 1024 * 1024)
        def unique(pairs):
            out={}
            for key,value in pairs:
                check(key not in out);out[key]=value
            return out
        return json.loads(raw,object_pairs_hook=unique)


def verify_remote(p,token,which):
    old=which=="old"
    x=p[which]
    fetch_stage("OLD_REF" if old else "NEW_REF")
    if not old:
        ref=json_api(REPO,"git/ref/heads/main",token)
        check(ref["ref"]=="refs/heads/main" and ref["object"]["type"]=="commit"
              and ref["object"]["sha"]==x["source"])
        commit=json_api(REPO,"git/commits/"+x["source"],token)
        check(commit["sha"]==x["source"] and commit["tree"]["sha"]==PRODUCT_TREE)
    try:
        ref=json_api(REPO,"git/ref/tags/"+x["tag"],token)
    except urllib.error.HTTPError as exc:
        code=exc.code;exc.close()
        check(not old and code==404)
    else:
        check(old and ref["ref"]=="refs/tags/v1.4.4" and
              ref["object"]["type"]=="commit" and ref["object"]["sha"]==x["source"])
    fetch_stage("OLD_RELEASE" if old else "NEW_RELEASE")
    rel=json_api(REPO,"releases/"+str(x["release_id"]),token)
    check(rel["id"]==x["release_id"] and rel["draft"] is x["draft"] and
          rel["prerelease"] is False and rel["tag_name"]==x["tag"] and
          rel["target_commitish"]==x["target_commitish"] and
          (rel["published_at"] is None if not old else isinstance(rel["published_at"],str)))
    check(len(rel["assets"])==1)
    asset=rel["assets"][0]
    check(asset["id"]==x["asset_id"] and asset["name"]==x["asset_name"] and
          asset["state"]=="uploaded" and asset["size"]==x["signed_bytes"] and
          asset.get("digest")=="sha256:"+x["signed_sha256"])
    meta=json_api(REPO,"releases/assets/"+str(x["asset_id"]),token)
    check(all(meta.get(k)==asset.get(k) for k in ("id","name","state","size","digest")))
    latest=json_api(REPO,"releases/latest",token)
    check(latest["id"]==OLD_PROFILES[10]["release_id"] and latest["tag_name"]=="v1.4.4"
          and latest["draft"] is False and latest["prerelease"] is False)


def anonymous_admission(p):
    fetch_stage("ANON_PUBLIC_CONTROL")
    old=json_api(REPO,"releases/"+str(p["old"]["release_id"]),"")
    asset=json_api(REPO,"releases/assets/"+str(p["old"]["asset_id"]),"")
    check(old["id"]==p["old"]["release_id"] and old["tag_name"]=="v1.4.4"
          and old["draft"] is False and len(old["assets"])==1
          and asset["id"]==p["old"]["asset_id"] and asset["name"]==p["old"]["asset_name"]
          and asset["size"]==p["old"]["signed_bytes"]
          and asset["digest"]=="sha256:"+p["old"]["signed_sha256"] and asset["state"]=="uploaded"
          and all(old["assets"][0].get(k)==asset[k] for k in ("id","name","size","digest","state")))
    for path in ("releases/"+str(p["new"]["release_id"]),
                 "releases/assets/"+str(p["new"]["asset_id"]),"releases/tags/v1.4.5"):
        fetch_stage("ANON_PRIVATE_METADATA")
        try: json_api(REPO,path,"")
        except urllib.error.HTTPError as exc:
            code=exc.code;exc.close()
            check(code==404)
        else: raise Hold()
    print("QA_SIGNED_FEATURE_ANONYMOUS_EXACT_404=3/3",flush=True)
    fetch_stage("ANON_PRIVATE_OCTET")
    anonymous_octet_admission(p)
    print("QA_SIGNED_FEATURE_ANONYMOUS_PRIVATE_OCTET_404=PASS",flush=True)

def anonymous_octet_admission(p):
    check(p["new"]==NEW_PROFILE)
    req=urllib.request.Request("https://api.github.com/repos/Levanll/InventoryLedger/releases/assets/971797873",
        method="GET",headers={"Accept":"application/octet-stream",
        "X-GitHub-Api-Version":"2022-11-28","User-Agent":"inventory-original-release-smoke"})
    # Anonymous fixed private byte route, never redirect or retain/read body.
    opener=urllib.request.build_opener(urllib.request.ProxyHandler({}),NoRedirect())
    try:
        with opener.open(req,timeout=30):raise Hold()
    except urllib.error.HTTPError as exc:
        code=exc.code;exc.close();check(code==404)


def fetch(p,root):
    phase("DRAFT_ASSET")
    token=os.environ.pop("QA_READ_TOKEN","")
    check(token and not any(c in token for c in "\r\n"))
    anonymous_admission(p)
    for which,filename in (("old","old.apk"),("new","signed.apk")):
        x=p[which]
        verify_remote(p,token,which)
        target=root/filename
        check(not target.exists())
        fetch_stage("OLD_BYTES" if which=="old" else "NEW_BYTES")
        start=time.monotonic()
        with request(REPO,"releases/assets/"+str(x["asset_id"]),token,
                     "application/octet-stream",binary=True) as response:
            check(response.status==200)
            n=0
            with target.open("xb") as out:
                while True:
                    part=response.read(65536)
                    if not part:
                        break
                    n+=len(part)
                    check(n<=x["signed_bytes"] and time.monotonic()-start<180)
                    out.write(part)
        expect_file(target,x)
        verify_remote(p,token,which)
        print("QA_COMPAT_"+which.upper()+"_ASSET=PASS",flush=True)
    passed()


def need(condition,label):
    if not condition: raise Hold(label)

class CleanupHold(Hold):
    """Exact command cleanup could not be established; do not claim outer clean."""

def proc_record(pid):
    need(type(pid) is int and pid>0,"COMMAND_PID")
    with (Path("/proc")/str(pid)/"stat").open("rb") as f:
        raw=f.read(8193)
    need(len(raw)<=8192,"COMMAND_PROC_BOUND")
    prefix,sep,rest=raw.rpartition(b") ")
    fields=rest.split()
    need(sep and prefix.startswith(str(pid).encode()+b" (") and len(fields)>=20
         and all(re.fullmatch(rb"[0-9]+",fields[i]) for i in (2,3,19)),
         "COMMAND_PROC_SHAPE")
    return fields[0],int(fields[2]),int(fields[3]),int(fields[19])

def leader_witness(pid,expected=None):
    state,pgid,sid,start=proc_record(pid)
    need(pgid==sid==pid and os.getpgid(pid)==pid and os.getsid(pid)==pid
         and start>0 and (expected is None or expected==start),"COMMAND_LEADER_IDENTITY")
    # A zombie is still the exact unreaped leader and retains its PID/group identity.
    return start

def terminal_unreaped(pid):
    info=os.waitid(os.P_PID,pid,os.WEXITED|os.WNOHANG|os.WNOWAIT)
    need(info is None or info.si_pid==pid,"COMMAND_WAIT_IDENTITY")
    return info is not None

def live_session_members(pid,start):
    leader_witness(pid,start)
    found=[]
    count=0
    with os.scandir("/proc") as scan:
        for item in scan:
            if not re.fullmatch("[1-9][0-9]*",item.name): continue
            count+=1
            need(count<=8192,"COMMAND_PROC_SCAN_BOUND")
            other=int(item.name)
            if other==pid: continue
            try: state,pgid,sid,_=proc_record(other)
            except (FileNotFoundError,ProcessLookupError): continue
            if sid==pid and state not in (b"Z",b"X"): found.append((other,pgid))
    leader_witness(pid,start)
    return found

def bounded_run(cmd, timeout=30, stdout_cap=2*1024*1024, stderr_cap=1024*1024, input_bytes=None):
    need(input_bytes is None or (type(input_bytes) is bytes and len(input_bytes)<=4096),"COMMAND_INPUT_BOUND")
    argv=[str(x) for x in cmd]
    cap,errcap=stdout_cap,stderr_cap
    """Bound both pipes, keep exact leader unreaped until group cleanup is verified."""
    p=subprocess.Popen(argv,stdin=subprocess.PIPE if input_bytes is not None else subprocess.DEVNULL,stdout=subprocess.PIPE,
                       stderr=subprocess.PIPE,start_new_session=True)
    sel=selectors.DefaultSelector()
    streams={p.stdout:bytearray(),p.stderr:bytearray()}
    limits={p.stdout:cap,p.stderr:errcap}
    deadline=time.monotonic()+timeout
    start=None
    reaped=False
    try:
        # Never call poll() before residual-group proof: it reaps the leader and
        # makes a subsequent process-group signal vulnerable to PID/group reuse.
        try: start=leader_witness(p.pid)
        except (Hold,OSError):
            raise CleanupHold("COMMAND_LEADER_UNCONFIRMED") from None
        registrations_complete=False
        try:
            for stream in streams: sel.register(stream,selectors.EVENT_READ)
            registrations_complete=True
            if input_bytes is not None:
                p.stdin.write(input_bytes);p.stdin.close()
            while sel.get_map():
                remaining=deadline-time.monotonic()
                need(remaining>0,"COMMAND_WATCHDOG")
                for event,_ in sel.select(min(remaining,0.5)):
                    stream=event.fileobj
                    data=os.read(stream.fileno(),min(16384,limits[stream]-len(streams[stream])+1))
                    if not data:
                        sel.unregister(stream)
                    else:
                        streams[stream].extend(data)
                        need(len(streams[stream])<=limits[stream],"COMMAND_BYTE_BOUND")
            while not terminal_unreaped(p.pid):
                need(time.monotonic()<deadline,"COMMAND_WATCHDOG")
                time.sleep(0.02)
            need(time.monotonic()<deadline,"COMMAND_WATCHDOG")
            # A leader that exits after forking a pipe-closing child is also not
            # a normal clean command. There must be no live member of its session.
            need(not live_session_members(p.pid,start),"COMMAND_RESIDUAL_SESSION")
            need(time.monotonic()<deadline,"COMMAND_WATCHDOG")
            rc=p.wait(timeout=max(.01,deadline-time.monotonic()))
            reaped=True
        except BaseException:
            # Keep the leader unreaped and verify identity immediately before the
            # exact owned group signal, even if its parent process already exited.
            # Other sessions/groups are never signalled by guesswork.
            if reaped: raise
            try:
                leader_witness(p.pid,start)
                os.killpg(p.pid,signal.SIGKILL)
                cleanup_end=time.monotonic()+5
                drained=0
                while sel.get_map():
                    left=cleanup_end-time.monotonic()
                    need(left>0,"COMMAND_DRAIN_TIMEOUT")
                    for event,_ in sel.select(min(left,0.1)):
                        stream=event.fileobj
                        raw=os.read(stream.fileno(),min(16384,1048576-drained+1))
                        if not raw: sel.unregister(stream)
                        else:
                            drained+=len(raw)
                            need(drained<=1048576,"COMMAND_DRAIN_BOUND")
                while True:
                    need(time.monotonic()<cleanup_end,"COMMAND_REAP_TIMEOUT")
                    if terminal_unreaped(p.pid) and not live_session_members(p.pid,start):
                        break
                    time.sleep(0.05)
                leader_witness(p.pid,start)
                p.wait(timeout=max(.01,cleanup_end-time.monotonic()))
                reaped=True
                need(registrations_complete,"COMMAND_PIPE_REGISTRATION_UNCONFIRMED")
            except (Hold,OSError,subprocess.SubprocessError):
                # A changed leader, unresolved member/pipe, or failed reap is an
                # explicit cleanup-uncertain terminal. The shell must not delete
                # the private root or report a green cleanup in that case.
                raise CleanupHold("COMMAND_RESIDUAL_CLEANUP_UNCONFIRMED") from None
            raise
        return subprocess.CompletedProcess(argv,rc,bytes(streams[p.stdout]),bytes(streams[p.stderr]))
    finally:
        sel.close()
        for stream in streams: stream.close()
        if p.stdin is not None and not p.stdin.closed: p.stdin.close()


def run(args, timeout=30):
    out=bounded_run(args,timeout)
    check(out.returncode==0 and not out.stderr.strip())
    return out.stdout.decode("utf-8", errors="strict")


ROOT_RESTART=b"restarting adbd as root"
ROOT_ALREADY=b"adbd is already running as root"
ROOT_REFUSAL=b"adbd cannot run as root in production builds"


def root_reply_envelope(raw):
    if type(raw) is not bytes:return "OTHER"
    if not raw:return "EMPTY"
    if not raw.strip(b"\r\n"):return "TERMINATOR_ONLY"
    for prefix,kind in ((ROOT_RESTART,"RESTART"),(ROOT_ALREADY,"ALREADY"),(ROOT_REFUSAL,"REFUSAL")):
        if not raw.startswith(prefix):continue
        tail=raw[len(prefix):]
        if tail==b"":return kind+"_BARE"
        if tail==b"\n":return kind+"_LF"
        if tail==b"\r\n":return kind+"_CRLF"
        if re.fullmatch(rb"(?:\r\n|\n){2,}",tail):return kind+"_MULTI_EOL"
    return "OTHER"

def root_uid_category(s):
    return {"0":"ROOT","2000":"SHELL"}.get(s,"OTHER")


def root_receipt(response):
    # Fixed diagnostics only. Exact prior V4 LF/CRLF predicate unchanged.
    print("QA_SIGNED_FEATURE_ROOT_COMMAND=RETURNED",flush=True)
    print("QA_SIGNED_FEATURE_ROOT_RC="+("ZERO" if response.returncode==0 else "NONZERO"),flush=True)
    print("QA_SIGNED_FEATURE_ROOT_STDERR="+("EMPTY" if not response.stderr else "PRESENT"),flush=True)
    print("QA_SIGNED_FEATURE_ROOT_ENVELOPE="+root_reply_envelope(response.stdout),flush=True)
    ok=(response.returncode==0 and not response.stderr and response.stdout in
        (b"restarting adbd as root\n",b"restarting adbd as root\r\n"))
    print("QA_SIGNED_FEATURE_ROOT_STRICT="+("PASS" if ok else "HOLD"),flush=True)
    return ok


OLD_REOPEN_DIAGNOSTIC_PHASES={"OLD_FIXTURE_ACTIVE_SEARCH","OLD_FIXTURE_ACTIVE_RECHECK"}
OLD_REOPEN_VALUES={
    "DIRECTION":{"FORWARD","BACKWARD"},
    "SNAPSHOT":{"FIRST","SECOND","AFTER_SWIPE","FINAL"},
    "ROUTE":{"PASS","HOLD"},
    "FINDER":{"PASS","HOLD"},
    "ROW":{"FOUND","ABSENT"},
    "REGION":{"SCROLL","NO_SCROLL"},
    "MEMBERSHIP":{"PASS","HOLD"},
    "COUNT_CONTROL":{"FOUND","NOT_UNIQUE"},
    "ADD_CONTROL":{"FOUND","NOT_UNIQUE"},
    "NAME_MATCHES":{"ZERO","ONE","MULTIPLE"},
    "ROW_SCOPE":{"UNIQUE","NOT_UNIQUE"},
    "VIEWPORT":{"PRECHECK_PASS","PRECHECK_HOLD","POST_SAME","POST_MOVED"},
    "SCROLL":{"NO_REGION","ADMITTED","INPUT_RETURNED","STALE_END","FINAL_CHECK"},
    "SWIPE_GEOMETRY":{"PASS","HOLD"},
    "TYPED_CAPTURE":{"PASS"},
    "TYPED_EQUAL":{"PASS","HOLD"},
}


def old_reopen_diag(kind,value):
    # Only fixed labels, never actual accessibility/content/SQL/DB data.
    check(kind in OLD_REOPEN_VALUES and value in OLD_REOPEN_VALUES[kind])
    print("QA_SIGNED_FEATURE_OLD_REOPEN_"+kind+"="+value,flush=True)


def identity(path, p, which):
    phase("OLD_SIGNED_IDENTITY" if which=="old" else "NEW_SIGNED_IDENTITY")
    expect_file(path, p)
    pkg=PKG
    name,code=(OLD_PROFILES[OLD_CODE]["version"],OLD_CODE) if which=="old" else ("1.4.5",11)
    tools = Path(os.environ["ANDROID_SDK_ROOT"]) / "build-tools" / "34.0.0"
    v = run([tools / "apksigner", "verify", "--min-sdk-version", "24",
             "--verbose", "--print-certs", path])
    lines = v.splitlines()
    for line in ("Verifies", "Number of signers: 1",
                 "Verified using v2 scheme (APK Signature Scheme v2): true",
                 "Signer #1 certificate SHA-256 digest: " + p["cert_sha256"]):
        check(lines.count(line) == 1)
    check(sum(x.startswith("Signer #") and "certificate SHA-256 digest:" in x
              for x in lines) == 1)
    modern=run([tools/"apksigner","verify","--min-sdk-version","34","--max-sdk-version","34",
                "--verbose","--print-certs",path]).splitlines()
    check(all(modern.count(line)==1 for line in ("Verifies","Number of signers: 1",
          "Signer #1 certificate SHA-256 digest: "+p["cert_sha256"])))
    check(sum(x.startswith("Signer #") and "certificate SHA-256 digest:" in x for x in modern)==1)
    b = run([tools / "aapt", "dump", "badging", path]).splitlines()
    package = [x for x in b if x.startswith("package:")]
    check(len(package) == 1 and re.match(
        r"^package: name='" + re.escape(pkg) + r"' versionCode='" + str(code)
        + r"' versionName='" + re.escape(name) + r"'(?: |$)", package[0]) is not None)
    check(b.count("sdkVersion:'24'") == 1 and b.count("targetSdkVersion:'34'") == 1)
    check(not any(x.startswith("application-debuggable") for x in b))
    passed()


class Device:
    def __init__(self, serial, profile, work):
        self.serial = serial
        self.profile = profile
        self.work = work
        self.repo, self.pkg, self.activity, self.name, self.code, _, _ = PROFILES[profile]
        self.component = self.pkg + "/" + self.activity
        self.uid = None
        self.dumpfile = "/data/local/tmp/inventory-original-owned.xml"
        self.width, self.height = 0, 0

    def adb(self, *args, timeout=30):
        return run(["adb", "-s", self.serial, *args], timeout)

    def shell(self, *args, timeout=30):
        return self.adb("shell", *args, timeout=timeout)

    def host_pid_owned(self):
        pid=os.environ.get("QA_OWNED_PID","")
        start=os.environ.get("QA_OWNED_STARTTIME","")
        check(re.fullmatch(r"[1-9][0-9]*",pid) and re.fullmatch(r"[1-9][0-9]*",start))
        path=Path("/proc")/pid/"stat"
        check(path.stat().st_uid==os.getuid())
        raw=path.read_text(encoding="ascii")
        fields=raw.rsplit(") ",1)[-1].split()
        check(raw.startswith(pid+" (") and len(fields)>=20 and fields[0]!="Z" and fields[19]==start)

    def device_rows(self):
        lines=run(["adb","devices"],timeout=10).splitlines()
        check(lines and lines[0]=="List of devices attached")
        rows=[x.split() for x in lines[1:] if x.strip()]
        check(all(len(x)==2 for x in rows))
        return rows

    def owner_now(self):
        self.host_pid_owned()
        check(self.device_rows()==[[self.serial,"device"]])
        avd=os.environ.get("QA_OWNED_AVD","")
        check(avd=="inventory-original-"+re.sub("[^A-Za-z0-9]","",self.work.name))
        check(self.adb("emu","avd","name",timeout=10).splitlines()==[avd,"OK"])
        check(self.device_rows()==[[self.serial,"device"]])
        self.host_pid_owned()

    def exact_component(self,line):
        # Original package and activity share a namespace, so Android can
        # flatten this SAME ComponentName as package/.MainActivity.
        exact=(self.component,self.pkg+"/.MainActivity")
        return any(re.search(r"(?<![A-Za-z0-9_.$/])"+re.escape(x)+r"(?=\s|\}|$)",line) for x in exact)

    def activity_window(self):
        resumed=[l for l in self.shell("dumpsys","activity","activities").splitlines()
                 if re.search(r"(?:mResumedActivity|topResumedActivity)\s*[:=]",l)]
        focus=[l for l in self.shell("dumpsys","window").splitlines() if "mCurrentFocus=" in l]
        return resumed,focus

    def current(self):
        self.owner_now()
        resumed,focus=self.activity_window()
        check(resumed and all(self.exact_component(l) for l in resumed))
        check(len(focus)==1 and self.exact_component(focus[0]))

    def snapshot(self):
        self.current()
        self.shell("rm", "-f", self.dumpfile)
        out = self.shell("uiautomator", "dump", self.dumpfile, timeout=25)
        check("dumped to:" in out.lower())
        raw = self.shell("head","-c",str(2*1024*1024+1),self.dumpfile)
        check("<!DOCTYPE" not in raw and "<!ENTITY" not in raw)
        root = ET.fromstring(raw)
        check(root.tag == "hierarchy")
        nodes = list(root.iter("node"))
        check(0<len(nodes)<=10000 and any(n.get("package") == self.pkg for n in nodes))
        self.current()
        return root

    def bounds(self, node):
        m = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds", ""))
        check(m is not None)
        x1, y1, x2, y2 = map(int, m.groups())
        check(0 <= x1 < x2 <= self.width and 0 <= y1 < y2 <= self.height)
        return x1, y1, x2, y2

    def own(self, root):
        return [n for n in root.iter("node") if n.get("package") == self.pkg]

    @staticmethod
    def matches(n, text, attr):
        return n.get(attr) == text

    def text(self, root, value):
        return [n for n in self.own(root) if self.matches(n, value, "text")]

    def unique_node(self, root, value, attr):
        nodes = [n for n in self.own(root) if self.matches(n, value, attr)]
        return nodes[0] if len(nodes) == 1 else None

    def target(self, root, value, attr="text", editable=False):
        n = self.unique_node(root, value, attr)
        if n is None:
            return None
        parents = {child: parent for parent in root.iter() for child in parent}
        # No broad ancestor search: at most two local accessibility wrappers.
        for _ in range(3):
            if n.get("package") != self.pkg:
                return None
            if editable:
                candidates = [z for z in n.iter("node")
                              if z.get("package") == self.pkg
                              and z.get("class") == "android.widget.EditText"
                              and z.get("enabled") == "true"]
                if len(candidates) == 1:
                    return candidates[0]
                if len(candidates) > 1:
                    return None
            elif n.get("clickable") == "true" and n.get("enabled") == "true":
                return n
            n = parents.get(n)
            if n is None:
                break
        return None

    def ancestry(self, root, node):
        parents={child:parent for parent in root.iter() for child in parent}
        out=[]
        while node is not None:
            out.append(node)
            node=parents.get(node)
        return out

    def locator(self, root, node):
        parents={child:parent for parent in root.iter() for child in parent}
        path=[]
        while node in parents:
            parent=parents[node]
            path.append((list(parent).index(node),node.get("package"),node.get("class"),node.get("resource-id","")))
            node=parent
        return tuple(reversed(path))

    def common_scope(self, root, nodes):
        if not nodes or any(n is None for n in nodes):
            return None
        others=[set(self.ancestry(root,n)) for n in nodes[1:]]
        match=next((n for n in self.ancestry(root,nodes[0]) if all(n in a for a in others)),None)
        if match is None or match is root or match.get("package")!=self.pkg:
            return None
        b=self.bounds(match)
        if b==(0,0,self.width,self.height):
            return None
        for n in nodes:
            x1,y1,x2,y2=self.bounds(n)
            if not (b[0]<=x1<x2<=b[2] and b[1]<=y1<y2<=b[3]):
                return None
        return match

    def modal(self,root,title,anchors,action):
        nodes=[self.unique_node(root,title,"text")]+[self.unique_node(root,a,"text") for a in anchors]
        target=self.target(root,action)
        scope=self.common_scope(root,nodes+[target])
        if scope is None:
            return None
        # AlertDialog has an inset window; do not use a root encompassing underlying app.
        x1,y1,x2,y2=self.bounds(scope)
        if x1==0 or x2==self.width or y1==0 or y2==self.height:
            return None
        return target

    def act_scoped(self,finder):
        first=self.wait(finder)
        firstroot=self.snapshot()
        one=finder(firstroot)
        check(one is not None and self.bounds(one)==self.bounds(first))
        signature=self.locator(firstroot,one)
        b=self.bounds(one)
        secondroot=self.snapshot()
        two=finder(secondroot)
        check(two is not None and self.bounds(two)==b and self.locator(secondroot,two)==signature)
        self.current()
        self.shell("input","tap",str((b[0]+b[2])//2),str((b[1]+b[3])//2))

    def wait(self, predicate, seconds=20):
        end = time.monotonic() + seconds
        while time.monotonic() < end:
            try:
                root = self.snapshot()
            except Hold:
                time.sleep(0.6)
                continue
            result = predicate(root)
            if result is not None and result is not False:
                return result
            time.sleep(0.6)
        raise Hold()

    def visible(self, value):
        return self.wait(lambda r: len(self.text(r, value)) == 1)

    def tap(self, value, attr="text"):
        # One uniquely resolved control, stable on a fresh second dump.
        first = self.wait(lambda r: self.target(r, value, attr))
        b = self.bounds(first)
        second = self.target(self.snapshot(), value, attr)
        check(second is not None and self.bounds(second) == b)
        self.current()
        x1, y1, x2, y2 = b
        self.shell("input", "tap", str((x1+x2)//2), str((y1+y2)//2))

    def enter(self, label, value, old=None):
        check(re.fullmatch(r"[A-Za-z0-9]+", value) is not None)
        self.wait(lambda r: self.target(r, label, "text", editable=True))
        firstroot=self.snapshot()
        n=self.target(firstroot,label,"text",editable=True)
        check(n is not None)
        b=self.bounds(n)
        pre=self.locator(firstroot,n)
        secondroot=self.snapshot()
        n2=self.target(secondroot,label,"text",editable=True)
        check(n2 is not None and self.bounds(n2)==b and self.locator(secondroot,n2)==pre)
        x1,y1,x2,y2=b
        self.current()
        self.shell("input","tap",str((x1+x2)//2),str((y1+y2)//2))
        def labeled_focus(root):
            z=self.target(root,label,"text",editable=True)
            return z if z is not None and z.get("focused")=="true" and self.locator(root,z)==pre else None
        self.wait(labeled_focus)
        # Focus may legitimately scroll the same labeled field; bind its
        # stable post-focus physical bounds, never another focused edit field.
        after=self.snapshot()
        f=labeled_focus(after)
        check(f is not None)
        post=self.locator(after,f)
        fb=self.bounds(f)
        def bound(root,want):
            a=[z for z in self.own(root) if z.get("class")=="android.widget.EditText"
               and z.get("enabled")=="true" and z.get("focused")=="true"
               and self.locator(root,z)==post and self.bounds(z)==fb]
            if len(a)!=1:
                return None
            shown=a[0].get("text","")
            if want=="":
                return a[0] if shown in ("",label) else None
            return a[0] if shown==want else None
        self.wait(lambda r:bound(r,old if old is not None else ""))
        if old is not None:
            self.current()
            self.shell("input","keyevent","KEYCODE_MOVE_END")
            remaining=old
            for _ in old:
                self.wait(lambda r:bound(r,remaining))
                self.current()
                self.shell("input","keyevent","KEYCODE_DEL")
                remaining=remaining[:-1]
                self.wait(lambda r:bound(r,remaining))
        self.wait(lambda r:bound(r,""))
        self.current()
        self.shell("input","text",value)
        self.wait(lambda r:bound(r,value))

    def hide_ime(self):
        dump = self.shell("dumpsys", "input_method")
        # Back only when actual IME shown, never a generic navigation fallback.
        if re.search(r"\bmInputShown=true\b", dump):
            self.current()
            self.shell("input", "keyevent", "KEYCODE_BACK")
            self.current()

    def start(self):
        self.owner_now()
        out = self.shell("am", "start", "-W", "-n", self.component)
        check("Status: ok" in out.splitlines())
        self.wait(lambda root:True)

    def reopen(self):
        self.offline()
        self.owner_now()
        self.shell("am", "force-stop", self.pkg)
        self.start()
        self.offline()

    def offline(self):
        self.owner_now()
        wifi=[x.strip().lower() for x in self.shell("cmd","wifi","status").splitlines() if x.strip().lower().startswith("wifi is ")]
        default=[x.strip() for x in self.shell("dumpsys","connectivity").splitlines() if x.strip().startswith("Active default network:")]
        check(self.shell("settings","get","global","airplane_mode_on").strip()=="1" and
              self.shell("settings","get","global","mobile_data").strip()=="0" and
              wifi==["wifi is disabled"] and default==["Active default network: none"])
        self.owner_now()

    def full_form_save(self,root,title,values):
        # Full-screen editor is not an inset modal. Bind the one Save control
        # to the actual title and exact entered values in the same app window.
        target=self.target(root,"Save")
        nodes=[self.unique_node(root,title,"text")]+[
            self.unique_node(root,value,"text") for value in values]+[target]
        if any(n is None for n in nodes):
            return None
        others=[set(self.ancestry(root,n)) for n in nodes[1:]]
        scope=next((n for n in self.ancestry(root,nodes[0]) if all(n in a for a in others)),None)
        if scope is None or scope is root or scope.get("package")!=self.pkg:
            return None
        x1,y1,x2,y2=self.bounds(scope)
        for node in nodes:
            a,b,c,d=self.bounds(node)
            if not(x1<=a<c<=x2 and y1<=b<d<=y2):
                return None
        return target


TABLES={
 "category": ("id","name","parent_id","depth","source","icon","sort","created_at"),
 "item": ("id","name","spec","unit","barcode","category_id","quantity","low_threshold",
          "image_uri","note","expiry_enabled","production_date","shelf_life_days",
          "created_at","updated_at","deleted_at"),
 "stock_record": ("id","item_id","type","delta","before_qty","after_qty","batch_id",
                  "reason","note","reverted_by","created_at"),
 "category_rule": ("id","token","category_id","weight","source","hit_count","updated_at"),
 "form_memo": ("key","value","updated_at"),
 "barcode_memo": ("id","barcode","name","brand","spec","category_id","hit_count","source","updated_at"),
}


def typed(value,storage=None):
    import math
    if value is None:
        kind="null"; val=None
    elif type(value) is int:
        kind="integer"; val=value
    elif type(value) is float:
        check(math.isfinite(value))
        kind="real"; val=value.hex()
    elif type(value) is str:
        check(len(value.encode("utf-8"))<=65536)
        kind="text"; val=value
    elif type(value) is bytes:
        check(len(value)<=65536)
        kind="blob"; val=value.hex()
    else:
        raise Hold()
    check(storage is None or kind==storage)
    return (kind,val)


def atom(row,columns,key):
    kind,val=row[columns.index(key)]
    return float.fromhex(val) if kind=="real" else val


def rows(db,table,cols,order):
    # Every identifier is a source constant. SQLite typeof() verifies storage
    # classes independently of Python transport conversion.
    select=",".join('"'+c+'"' for c in cols)
    kinds=",".join('typeof("'+c+'")' for c in cols)
    cur=db.execute('SELECT '+select+','+kinds+' FROM "'+table+'" ORDER BY '+order)
    out=[]
    for r in cur:
        check(len(out)<100000 and len(r)==2*len(cols))
        out.append(tuple(typed(v,k) for v,k in zip(r[:len(cols)],r[len(cols):])))
    return tuple(out)


def db_snapshot(path):
    import sqlite3
    conn=sqlite3.connect(path.as_uri()+"?mode=ro",uri=True,timeout=3)
    try:
        conn.execute("PRAGMA query_only=ON")
        conn.execute("PRAGMA foreign_keys=ON")
        check(conn.execute("PRAGMA query_only").fetchone()==(1,))
        check(conn.execute("PRAGMA foreign_keys").fetchone()==(1,))
        check(conn.execute("PRAGMA user_version").fetchone()==(4,))
        check(conn.execute("PRAGMA integrity_check").fetchall()==[("ok",)])
        check(conn.execute("PRAGMA foreign_key_check").fetchall()==[])
        schema=tuple(tuple(typed(x) for x in r) for r in conn.execute(
            "SELECT type,name,tbl_name,sql FROM sqlite_schema ORDER BY type,name,tbl_name"))
        names={r[0] for r in conn.execute("SELECT name FROM sqlite_schema WHERE type='table'")}
        check(names==set(TABLES)|{"sqlite_sequence","room_master_table","android_metadata"})
        meta={}
        data={}
        for table,cols in TABLES.items():
            ti=conn.execute("SELECT * FROM pragma_table_info(?)",(table,)).fetchall()
            check(tuple(r[1] for r in ti)==cols)
            il=conn.execute("SELECT * FROM pragma_index_list(?) ORDER BY name",(table,)).fetchall()
            fk=conn.execute("SELECT * FROM pragma_foreign_key_list(?) ORDER BY id,seq",(table,)).fetchall()
            ix=[]
            for idx in il:
                name=idx[1]
                check(re.fullmatch("[A-Za-z0-9_]+",name) is not None)
                ix.append((name,conn.execute("SELECT * FROM pragma_index_xinfo(?) ORDER BY seqno",(name,)).fetchall()))
            meta[table]=(ti,il,fk,ix)
            data[table]=rows(conn,table,cols,'"key" COLLATE BINARY' if table=="form_memo" else '"id"')
        data["sqlite_sequence"]=rows(conn,"sqlite_sequence",("name","seq"),'"name" COLLATE BINARY')
        data["room_master_table"]=rows(conn,"room_master_table",("id","identity_hash"),'"id"')
        data["android_metadata"]=rows(conn,"android_metadata",("locale",),'"locale" COLLATE BINARY')
        check(len(data["room_master_table"])==1 and atom(data["room_master_table"][0],("id","identity_hash"),"id")==42)
        meta["db_pragmas"]=(conn.execute("PRAGMA user_version").fetchone(),
                            conn.execute("PRAGMA application_id").fetchone())
        return {"schema":schema,"meta":meta,"data":data}
    finally:
        conn.close()


def prefs_snapshot(path):
    raw=path.read_bytes()
    check(len(raw)<=65536 and b"<!DOCTYPE" not in raw and b"<!ENTITY" not in raw)
    root=ET.fromstring(raw)
    check(root.tag=="map" and not root.attrib and len(root)==1 and path.name=="i18n.xml")
    node=root[0]
    check(node.tag=="string" and node.attrib=={"name":"lang"} and len(node)==0
          and node.text in ("en","zh"))
    return hashlib.sha256(raw).hexdigest(),{"lang":("string",None,node.text)}

def language_only(before,after,wanted):
    import copy
    check(wanted in ("en","zh") and set(before["prefs"])==set(after["prefs"])=={"i18n.xml"})
    old=before["prefs"]["i18n.xml"]
    new=after["prefs"]["i18n.xml"]
    check(old[0]!=new[0] and old[1]["lang"][2]!=wanted and
          new[1]=={"lang":("string",None,wanted)})
    expected=copy.deepcopy(before);expected["prefs"]["i18n.xml"]=new
    check(expected==after)

def installer_session_receipt(raw):
    # AOSP android-14.0.0_r1 PackageInstallerService.ParentChildSessionMap.dump
    # prints Active/Finalized/Historical/Legacy at one exact indentation.
    # Legacy is followed by optional SilentUpdatePolicy and mandatory
    # GentleUpdateHelper same-level headers. Refuse any unknown actual layout.
    # Never emit raw session rows or claim absence of all transient activity.
    lines=raw.splitlines()
    check(not any(re.search(r"(?i)\borphaned install sessions\s*:",line) for line in lines))
    headers=("Active install sessions:","Finalized install sessions:",
             "Historical install sessions:","Legacy install sessions:")
    def header_rows(header):
        found=[i for i,line in enumerate(lines) if line.strip().startswith(header)]
        check(all(re.fullmatch(r" *"+re.escape(header),lines[i]) is not None for i in found))
        return found
    indexes=[]
    for header in headers:
        found=header_rows(header)
        check(len(found)==1)
        indexes.append(found[0])
    a,f,h,l=indexes
    indent=lines[a][:-len(headers[0])]
    check(all(lines[i]==indent+header for i,header in zip(indexes,headers)))
    check(a<f<h<l and not any(x.strip() for x in lines[a+1:f]) and
          not any(x.strip() for x in lines[f+1:h]))
    silent_header="Last silent updated Infos:"
    gentle_header="Gentle update with constraints info:"
    silent=header_rows(silent_header)
    gentle=header_rows(gentle_header)
    check(len(silent)<=1 and len(gentle)==1 and l<gentle[0])
    check(lines[gentle[0]]==indent+gentle_header)
    if silent:
        check(l<silent[0]<gentle[0] and lines[silent[0]]==indent+silent_header)
    boundary=silent[0] if silent else gentle[0]
    # The single SparseBooleanArray.toString() entry must be exactly empty.
    # No extra legacy rows, unknown boundary, or unrelated top-level line.
    legacy=[x for x in lines[l+1:boundary] if x.strip()]
    check(legacy==[indent+"  {}"])
    return hashlib.sha256("\n".join(lines[h+1:l]).encode("utf-8")).hexdigest()


def report_digest(name,snap):
    blob=json.dumps(snap,ensure_ascii=False,sort_keys=True,separators=(",",":"),allow_nan=False)
    print("QA_COMPAT_SNAPSHOT_"+name+"="+hashlib.sha256(blob.encode("utf-8")).hexdigest(),flush=True)


def find_item(snap,name):
    cols=TABLES["item"]
    matches=[r for r in snap["data"]["item"] if atom(r,cols,"name")==name]
    check(len(matches)==1)
    return matches[0]


def verify_old_seed(snap):
    # One actual old active item, three history rows; zero/delete unexercised.
    cols=TABLES["item"]; rc=TABLES["stock_record"]
    check(len(snap["data"]["item"])==1 and len(snap["data"]["stock_record"])==3)
    item=find_item(snap,ACTIVE)
    check(atom(item,cols,"quantity")==3 and atom(item,cols,"unit")=="件"
          and atom(item,cols,"spec")=="" and atom(item,cols,"deleted_at") is None)
    ident=atom(item,cols,"id")
    rec=[r for r in snap["data"]["stock_record"] if atom(r,rc,"item_id")==ident]
    check([(atom(r,rc,"type"),atom(r,rc,"delta"),atom(r,rc,"before_qty"),atom(r,rc,"after_qty"))
           for r in rec]==[("IN",1,0,1),("IN",1,1,2),("IN",1,2,3)])
    check(all(atom(r,rc,"reason")=="MANUAL" and atom(r,rc,"note")=="Quick add" for r in rec[1:]))
    for t in ("category","category_rule","form_memo"):
        check(len(snap["data"][t])>0)
    check(any(atom(r,TABLES["form_memo"],"key")=="seed_version" and
              atom(r,TABLES["form_memo"],"value")=="2" for r in snap["data"]["form_memo"]))
    check(len(snap["data"]["barcode_memo"])==0)
    print("QA_COMPAT_OLD_SEED_SCOPE=ACTIVE_ONE_THREE_HISTORY;ZERO_SOFT_DELETE_UNEXERCISED",flush=True)


def sequence(snapshot,name):
    found=[r for r in snapshot["data"]["sqlite_sequence"] if atom(r,("name","seq"),"name")==name]
    check(len(found)<=1)
    return atom(found[0],("name","seq"),"seq") if found else 0


class CompatDevice(Device):
    def uid_now(self):
        line=self.shell("pm","list","packages","-U",self.pkg).splitlines()
        matches=[re.fullmatch(r"package:"+re.escape(self.pkg)+r" uid:(\d+)",x) for x in line]
        matches=[m for m in matches if m]
        check(len(matches)==1 and all("package:"+self.pkg+".next" not in x for x in line))
        uid=int(matches[0][1]); check(10000<=uid<20000)
        return uid

    def installed(self,p,version,code):
        print("QA_COMPAT_INSTALLED_STEP=UID_RECHECK",flush=True)
        check(self.uid_now()==self.uid)
        print("QA_COMPAT_INSTALLED_STEP=PACKAGE_METADATA",flush=True)
        dump=self.shell("dumpsys","package",self.pkg)
        check(re.search(r"(?m)^\s*versionCode="+str(code)+r"(?:\s|$)",dump) and
              re.search(r"(?m)^\s*versionName="+re.escape(version)+r"\s*$",dump))
        check(not re.search(r"(?m)^\s*flags=\[[^\]]*\bDEBUGGABLE\b",dump))
        print("QA_COMPAT_INSTALLED_STEP=BASE_PATH",flush=True)
        path=self.shell("pm","path",self.pkg).strip()
        check(re.fullmatch(r"package:/data/app/[A-Za-z0-9_./~+=-]+/base\.apk",path) is not None)
        path=path.removeprefix("package:")
        check(all(part not in ("",".","..") for part in path[1:].split("/")))
        first=self.fixed_stat(path,p["signed_bytes"],True)
        check(first[0]==p["signed_bytes"])
        print("QA_COMPAT_INSTALLED_STEP=BASE_BOUNDED_READ",flush=True)
        digest=self.fixed_digest(path,first[0])
        print("QA_COMPAT_INSTALLED_STEP=BASE_DIGEST",flush=True)
        check(digest==p["signed_sha256"])
        check(self.fixed_stat(path,p["signed_bytes"],True)==first)
        check(self.shell("pm","path",self.pkg).strip()=="package:"+path and self.uid_now()==self.uid)
        print("QA_COMPAT_INSTALLED_STEP=VERIFIED",flush=True)

    def initial_device(self):
        phase("OWNED_DEVICE")
        stage=lambda s:print("QA_COMPAT_DEVICE_STEP="+s,flush=True)
        stage("SERIAL_API")
        check(self.serial=="emulator-5562")
        self.owner_now()
        check(self.shell("getprop","ro.build.version.sdk").strip()=="34")
        stage("MODEL_HARDWARE")
        check(self.shell("getprop","ro.product.model").strip()=="sdk_gphone64_x86_64")
        check(self.shell("getprop","ro.hardware").strip()=="ranchu")
        stage("FINGERPRINT")
        fp="google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys"
        check(self.shell("getprop","ro.build.fingerprint").strip()==fp)
        stage("USERDEBUG")
        check(self.shell("getprop","ro.build.type").strip()=="userdebug")
        check(self.shell("getprop","ro.debuggable").strip()=="1")
        stage("GEOMETRY")
        sizes=re.findall(r"(?:Physical|Override) size: (\d+)x(\d+)",self.shell("wm","size"))
        check(sizes and tuple(map(int,sizes[-1]))==(1080,1920)); self.width,self.height=1080,1920
        den=re.findall(r"(?:Physical|Override) density: (\d+)",self.shell("wm","density"))
        check(den and int(den[-1])==360)
        stage("FONT")
        check(self.shell("settings","get","system","font_scale").strip()=="1.0")
        stage("INITIAL_OFFLINE")
        self.owner_now();self.shell("cmd","connectivity","airplane-mode","enable")
        self.owner_now();self.shell("svc","wifi","disable")
        self.owner_now();self.shell("svc","data","disable")
        end=time.monotonic()+20
        while True:
            try:
                self.offline(); break
            except Hold:
                check(time.monotonic()<end); time.sleep(0.5)
        stage("ABSENT_PACKAGES")
        for suffix in ("",".test",".debug",".debug.test",".next",".next.test",".next.debug",".next.debug.test"):
            self.offline();self.owner_now()
            out=bounded_run(["adb","-s",self.serial,"shell","pm","list","packages","-u",self.pkg+suffix],timeout=15,stdout_cap=65536,stderr_cap=65536)
            check(out.returncode==0 and not out.stdout and not out.stderr)
            self.offline()
        print("QA_SIGNED_FEATURE_ABSENCE=8/8",flush=True)
        stage("TRUSTED_AVD")
        avd=self.adb("emu","avd","name").splitlines()
        check(avd and avd[0]=="inventory-original-"+re.sub("[^A-Za-z0-9]","",self.work.name))
        stage("ADB_ROOT")
        self.owner_now()
        print("QA_SIGNED_FEATURE_ROOT_PRE_OWNER=PASS",flush=True)
        pre_uid=self.shell("id","-u").strip()
        print("QA_SIGNED_FEATURE_ROOT_PRE_UID="+root_uid_category(pre_uid),flush=True)
        check(pre_uid=="2000")
        try:
            root_response=bounded_run(["adb","-s",self.serial,"root"],timeout=20,stdout_cap=4096,stderr_cap=4096)
        except CleanupHold:
            print("QA_SIGNED_FEATURE_ROOT_COMMAND=HOLD_CLEANUP_UNCONFIRMED",flush=True)
            raise
        except Hold as exc:
            category={"COMMAND_WATCHDOG":"TIMEOUT","COMMAND_BYTE_BOUND":"OUTPUT_CAP",
                      "COMMAND_RESIDUAL_SESSION":"RESIDUAL_SESSION"}.get(str(exc),"HOLD_OTHER")
            print("QA_SIGNED_FEATURE_ROOT_COMMAND="+category,flush=True)
            raise
        except Exception:
            print("QA_SIGNED_FEATURE_ROOT_COMMAND=HOLD_IO",flush=True)
            raise
        check(root_receipt(root_response))
        rr="restarting adbd as root"
        stage("ADB_RECONNECT")
        self.adb("wait-for-device",timeout=15)
        end=time.monotonic()+15
        def devs():
            self.host_pid_owned()
            return self.device_rows()
        while True:
            es=devs()
            if es==[[self.serial,"device"]]:
                try:
                    obs=self.adb("emu","avd","name",timeout=5).splitlines()
                    ofp=self.shell("getprop","ro.build.fingerprint",timeout=5).strip()
                    uid=self.shell("id","-u",timeout=5).strip()
                except (Hold,subprocess.TimeoutExpired):
                    pass
                else:
                    check(obs==avd and ofp==fp)
                    if uid=="0":
                        print("QA_SIGNED_FEATURE_ROOT_POST_UID=ROOT",flush=True)
                        break
                    check(uid=="2000" and rr=="restarting adbd as root")
            else:
                check(es in ([],[[self.serial,"offline"]]))
            check(time.monotonic()<end); time.sleep(0.5)
        stage("ROOT_UID_SERIAL_EXACT")
        self.owner_now()
        check(devs()==[[self.serial,"device"]])
        print("QA_SIGNED_FEATURE_ROOT_POST_OWNER=PASS",flush=True)
        stage("FINAL_OFFLINE_SETTLE")
        end=time.monotonic()+15
        while True:
            try:
                self.offline(); break
            except (Hold,subprocess.TimeoutExpired):
                check(time.monotonic()<end); time.sleep(0.5)
        print("QA_SIGNED_FEATURE_ROOT_POST_OFFLINE=PASS",flush=True)
        passed()

    def physical_owner(self,root,node):
        for i,n in enumerate(self.ancestry(root,node)):
            if i>3 or n is root or n.get("package")!=self.pkg:
                return None
            if n.get("clickable")=="true":
                return n if n.get("enabled")=="true" else None
        return None

    def new_row(self,root,qty,action=False):
        diagnose=PHASE in OLD_REOPEN_DIAGNOSTIC_PHASES
        label=f"Count physical stock: {ACTIVE}, recorded {qty} pcs"
        count=self.unique_node(root,label,"content-desc")
        if diagnose:old_reopen_diag("COUNT_CONTROL","FOUND" if count is not None else "NOT_UNIQUE")
        if count is None:
            return None
        plus=self.target(root,f"Add stock: {ACTIVE}","content-desc")
        if diagnose:old_reopen_diag("ADD_CONTROL","FOUND" if plus is not None else "NOT_UNIQUE")
        names=self.text(root,ACTIVE)
        if diagnose:old_reopen_diag("NAME_MATCHES","ZERO" if not names else "ONE" if len(names)==1 else "MULTIPLE")
        matches=[]
        for name in names:
            scope=self.common_scope(root,[name,count,plus])
            if scope is not None and scope.get("scrollable")!="true":
                match=plus if action else scope
                if match not in matches:
                    matches.append(match)
        if diagnose:old_reopen_diag("ROW_SCOPE","UNIQUE" if len(matches)==1 else "NOT_UNIQUE")
        return matches[0] if len(matches)==1 else None

    def old_add(self,name):
        self.tap("Add Stock","content-desc")
        self.visible("Add Stock")
        self.enter("e.g. Milk",name)
        self.hide_ime()
        self.act_scoped(lambda r:self.full_form_save(r,"Add Stock",[name]))
        self.wait(lambda r:self.new_row(r,1))

    def old_ui_seed(self):
        phase("OLD_UI_SEED")
        self.offline()
        self.wait(lambda r:bool(self.text(r,"库存")) and self.target(r,"入库","content-desc") is not None)
        self.act_scoped(lambda r:self.target(r,"EN"))
        self.wait(lambda r:bool(self.text(r,"Inventory")) and self.target(r,"Add Stock","content-desc") is not None)
        self.old_add(ACTIVE)
        for old in (1,2):
            self.act_scoped(lambda r:self.new_row(r,old,True))
            self.wait(lambda r:self.new_row(r,old+1))
        self.offline();passed()
    def force_stop(self):
        self.owner_now()
        self.shell("am","force-stop","--user","0",self.pkg)
        end=time.monotonic()+15
        while True:
            names=self.shell("ps","-A","-o","NAME").splitlines()
            if not any(n.strip()==self.pkg or n.strip().startswith(self.pkg+":") for n in names):
                break
            check(time.monotonic()<end); time.sleep(0.25)
        check(self.uid_now()==self.uid)

    def root_dir(self):
        check(self.shell("id","-u").strip()=="0")
        p=self.shell("readlink","-f","/data/user/0/"+self.pkg).strip()
        check(p in ("/data/user/0/"+self.pkg,"/data/data/"+self.pkg))
        check(self.shell("stat","-c","%u",p).strip()==str(self.uid))
        return p

    def fixed_stat(self,path,cap,required):
        # Callers validate exact fixed inventory path or exact PM base path.
        check(re.fullmatch(r"/[A-Za-z0-9_./~+=-]+",path) is not None)
        check(all(part not in ("",".","..") for part in path[1:].split("/")))
        cmd=("if [ -L "+path+" ]; then echo OTHER; elif [ -f "+path+
             " ]; then readlink -f "+path+" && stat -c %s:%u:%g:%a:%Y:%i "+path+
             "; elif [ -e "+path+" ]; then echo OTHER; else echo ABSENT; fi")
        self.owner_now()
        value=self.shell(cmd).splitlines()
        if value==["ABSENT"]:
            check(not required)
            return None
        check(len(value)==2 and value[0]==path)
        m=re.fullmatch(r"(\d+):(\d+):(\d+):([0-7]+):(\d+):(\d+)",value[1])
        check(m is not None and int(m[1])<=cap)
        return int(m[1]),int(m[2]),int(m[3]),m[4],int(m[5]),int(m[6])

    def fixed_digest(self,path,size):
        self.owner_now()
        out=bounded_run(["adb","-s",self.serial,"exec-out","head","-c",str(size+1),path],
                        timeout=60,stdout_cap=size,stderr_cap=1024*1024)
        check(out.returncode==0 and len(out.stdout)==size)
        return hashlib.sha256(out.stdout).hexdigest()

    def remote_meta(self,path,cap,required):
        # Exact fixed allowlisted path, owned private data only.
        check(re.fullmatch(r"/data/(?:data|user/0)/cn\.levanll\.inventory/(?:databases/inventory\.db(?:-wal|-shm|-journal)?|shared_prefs/(?:i18n|update_check)\.xml)",path) is not None)
        first=self.fixed_stat(path,cap,required)
        if first is None:return None
        check(first[1]==self.uid)
        digest=self.fixed_digest(path,first[0])
        check(self.fixed_stat(path,cap,required)==first)
        return first[0],first[1],first[3],first[4],digest,first[2],first[5]

    def directory_pin(self,path,allowed):
        self.owner_now()
        observed=self.shell("test -d "+path+" && test ! -L "+path+
                            " && readlink -f "+path+" && stat -c %d:%i:%u:%a "+path+" && ls -A "+path).splitlines()
        check(len(observed)>=2 and observed[0]==path and
              re.fullmatch(r"[0-9]+:[1-9][0-9]*:"+str(self.uid)+r":[0-7]+",observed[1]))
        names=observed[2:]
        check(len(names)==len(set(names)) and set(names)<=allowed)
        return observed[1],tuple(names)
    def exact_pref_dir(self,base):
        pin,names=self.directory_pin(base+"/shared_prefs",{"i18n.xml"})
        check(names==("i18n.xml",))
        return pin,names
    def db_dir(self,base):
        pin,names=self.directory_pin(base+"/databases",{"inventory.db","inventory.db-wal","inventory.db-shm","inventory.db-journal"})
        check("inventory.db" in names and "inventory.db-journal" not in names)
        return pin,names
    def root_pin(self,base):
        self.owner_now()
        check(self.root_dir()==base)
        val=self.shell("stat","-c","%d:%i:%u:%a",base).strip()
        check(re.fullmatch(r"[0-9]+:[1-9][0-9]*:"+str(self.uid)+r":[0-7]+",val))
        return val

    def capture(self,stop=True):
        import tempfile
        if stop: self.force_stop()
        else:
            names=self.shell("ps","-A","-o","NAME").splitlines()
            check(not any(n.strip()==self.pkg or n.strip().startswith(self.pkg+":") for n in names))
        self.offline()
        base=self.root_dir()
        root_pin=self.root_pin(base);prefs_pin=self.exact_pref_dir(base);db_pin=self.db_dir(base)
        paths={
            "inventory.db":(base+"/databases/inventory.db",32*1024*1024,True),
            "inventory.db-wal":(base+"/databases/inventory.db-wal",32*1024*1024,False),
            "inventory.db-shm":(base+"/databases/inventory.db-shm",1024*1024,False),
            "inventory.db-journal":(base+"/databases/inventory.db-journal",32*1024*1024,False),
            "i18n.xml":(base+"/shared_prefs/i18n.xml",65536,True)
        }
        first={name:self.remote_meta(*params) for name,params in paths.items()}
        check(first["inventory.db-journal"] is None)
        with tempfile.TemporaryDirectory(prefix="feature-capture-",dir=self.work) as temp:
            host=Path(temp)
            for name,meta in first.items():
                if meta is None: continue
                path,cap,_=paths[name]
                self.owner_now()
                out=bounded_run(["adb","-s",self.serial,"exec-out","head","-c",str(meta[0]+1),path],
                                timeout=30,stdout_cap=meta[0],stderr_cap=8192)
                check(out.returncode==0 and len(out.stdout)==meta[0] and not out.stderr
                      and hashlib.sha256(out.stdout).hexdigest()==meta[4])
                with (host/name).open("xb") as f: f.write(out.stdout)
            second={name:self.remote_meta(*params) for name,params in paths.items()}
            check(self.root_pin(base)==root_pin and self.exact_pref_dir(base)==prefs_pin and self.db_dir(base)==db_pin)
            check(first==second)
            names=self.shell("ps","-A","-o","NAME").splitlines()
            check(not any(n.strip()==self.pkg or n.strip().startswith(self.pkg+":") for n in names))
            data=db_snapshot(host/"inventory.db")
            data["prefs"]={"i18n.xml":prefs_snapshot(host/"i18n.xml")}
        check(self.uid_now()==self.uid)
        self.offline()
        return data

    def install_exact(self,apk,replace):
        self.offline();self.owner_now()
        args=["adb","-s",self.serial,"install"]+(["-r"] if replace else [])+[str(apk)]
        out=bounded_run(args,timeout=90,stdout_cap=4096,stderr_cap=4096)
        check(out.returncode==0 and not out.stderr and out.stdout in
              (b"Success\n",b"Performing Streamed Install\nSuccess\n",
               b"Success\r\n",b"Performing Streamed Install\r\nSuccess\r\n"))
        self.offline()

    def old_install(self,apk,p):
        phase("OLD_INSTALL_UID")
        self.install_exact(apk,False)
        self.uid=self.uid_now()
        self.installed(p,"1.4.4",10)
        self.start()
        self.wait(lambda r:bool(self.text(r,"库存")) and self.target(r,"入库","content-desc") is not None)
        self.offline();passed()

    def candidate_upgrade(self,p):
        phase("UPGRADE_SAME_UID")
        self.installed(p["old"],"1.4.4",10)
        self.install_exact(self.work/"signed.apk",True)
        self.installed(p["new"],"1.4.5",11)
        self.offline();passed()

    def installer_receipt(self):
        self.owner_now()
        self.offline()
        base=self.root_dir()
        # Exact reviewed native marker and staging root only, no directory
        # enumeration, no write/delete. Absence sampled, not proof of all effects.
        for path in (base+"/no_backup/inventory-original-install.marker-v1",
                     base+"/cache/original-update-owned"):
            self.owner_now()
            check(self.shell("if [ ! -e "+path+" ] && [ ! -L "+path+" ]; then echo ABSENT; else echo PRESENT; fi").strip()=="ABSENT")
        out=self.shell("dumpsys","package","installs",timeout=30)
        return installer_session_receipt(out)


# Fixed synthetic-only extension; actual old active row is preserved separately.
AT=1760000000000
FIRST_CODE="000aA!%_-:/+?="
PEER_CODE="000Aa!%_-:/+?="
LONG_CODE="x"*256
CATEGORIES=((10001,"QA root A",None,1,"user",None,10000,AT),
            (10002,"QA root B",None,1,"user",None,10001,AT),
            (10003,"QA leaf",10001,2,"user",None,1,AT),
            (10004,"QA leaf",10002,2,"user",None,1,AT))
def fixture_item(ident,name,cat,qty,unit="件",code=None,removed=False):
    return (ident,name,"fixture",unit,code,cat,qty,0.0,None,
            "QA-HIDDEN-NOTE-"+str(ident),0,None,None,AT,AT,AT if removed else None)
ITEMS=(fixture_item(10101,"QA duplicate",10003,2.5,code=FIRST_CODE),
       fixture_item(10102,"QA duplicate",10004,1.25,"克",PEER_CODE),
       fixture_item(10103,"QA zero",10003,0.0,code=FIRST_CODE),
       fixture_item(10104,"QA uncategorized",None,1.0,"盒"),
       fixture_item(10105,"QA removed",10004,3.0,code="QA-NEVER-DISPLAY-REMOVED",removed=True),
       fixture_item(10106,"QA unavailable",10004,1.75,code="QA code with space"),
       fixture_item(10107,"QA long",None,1.25,code=LONG_CODE))
def fixture_record(ident,item,kind,before,after):
    return (ident,item,kind,after-before,before,after,None,None,"QA hidden record",None,AT)
RECORDS=(fixture_record(10200,10103,"IN",0.0,1.0),
         fixture_record(10201,10101,"IN",0.0,3.5),
         fixture_record(10202,10102,"IN",0.0,1.25),
         fixture_record(10203,10103,"OUT",1.0,0.0),
         fixture_record(10204,10101,"OUT",3.5,2.5),
         fixture_record(10205,10105,"IN",0.0,3.0),
         fixture_record(10206,10106,"IN",0.0,1.75),
         fixture_record(10207,10107,"IN",0.0,1.25))
FIXTURE_ROWS={"category":CATEGORIES,"item":ITEMS,"stock_record":RECORDS}

def fixture_sql():
    # No caller-supplied SQL/data. Exact static tables, columns and synthetic
    # row values are independently checked against expected typed snapshots.
    def literal(x):
        if x is None: return "NULL"
        if type(x) in (int,float): return str(x)
        check(type(x) is str and len(x)<=256 and "'" not in x and
              not any(ord(c)<32 for c in x))
        return "'"+x+"'"
    stmts=["PRAGMA foreign_keys=ON;","PRAGMA foreign_keys;","BEGIN IMMEDIATE;"]
    for table,records in FIXTURE_ROWS.items():
        cols=TABLES[table]
        check(all(len(row)==len(cols) for row in records))
        values=",".join("("+",".join(literal(x) for x in row)+")" for row in records)
        stmts.append("INSERT INTO "+table+" ("+",".join(cols)+") VALUES "+values+";")
    stmts.append("COMMIT;")
    raw=("\n".join(stmts)+"\n").encode("utf-8")
    check(len(raw)<=4096)
    return raw

def expected_fixture(before):
    import copy
    expected=copy.deepcopy(before)
    item=find_item(before,ACTIVE)
    active_cat=atom(item,TABLES["item"],"category_id")
    check(type(active_cat) is int and 0<active_cat<10001)
    for table,new in FIXTURE_ROWS.items():
        idx=TABLES[table].index("id")
        prior=before["data"][table]
        check(all(type(atom(r,TABLES[table],"id")) is int and
                  atom(r,TABLES[table],"id")<new[0][0] for r in prior))
        check(0<sequence(before,table)<new[0][0])
        expected["data"][table]=tuple(sorted(prior+tuple(tuple(typed(x) for x in v) for v in new),
                                             key=lambda r:r[idx][1]))
        seq=expected["data"]["sqlite_sequence"]
        expected["data"]["sqlite_sequence"]=tuple(
            (typed(table),typed(new[-1][0])) if r[0]==typed(table) else r for r in seq)
    return expected

class FeatureDevice(CompatDevice):
    """Only original signed UI via Android's real accessibility surface.
    No testTag assumption, debug instrumentation, screenshots, or fallback coordinates.
    """
    def __init__(self,serial,profile,work):
        super().__init__(serial,profile,work)
        self.scroll_pin=None
        self.route_anchor=None

    def act_scoped(self,finder):
        self.offline()
        first=self.wait(finder)
        one_root=self.snapshot();one=finder(one_root)
        check(one is not None and self.bounds(one)==self.bounds(first))
        sig=self.locator(one_root,one);b=self.bounds(one)
        two_root=self.snapshot();two=finder(two_root)
        check(two is not None and self.bounds(two)==b and self.locator(two_root,two)==sig)
        self.offline();self.current()
        self.shell("input","tap",str((b[0]+b[2])//2),str((b[1]+b[3])//2))
        self.offline()

    def seed_feature(self,before,p):
        phase("CONTROLLED_FIXTURE")
        self.installed(p["old"],"1.4.4",10)
        expected=expected_fixture(before)
        self.offline();self.owner_now()
        base=self.root_dir();root_pin=self.root_pin(base);db_pin=self.db_dir(base)[0];directory=base+"/databases";path=directory+"/inventory.db"
        check(self.shell("test -d "+directory+" && test ! -L "+directory+
                         " && readlink -f "+directory+" && stat -c %u "+directory).splitlines()==
              [directory,str(self.uid)])
        check(self.shell("test -f /system/bin/sqlite3 && test ! -L /system/bin/sqlite3 && test -x /system/bin/sqlite3 && readlink -f /system/bin/sqlite3").splitlines()==
              ["/system/bin/sqlite3"])
        check(self.shell("su",str(self.uid),"id","-u").splitlines()==[str(self.uid)])
        names=self.shell("ps","-A","-o","NAME").splitlines()
        check(not any(n.strip()==self.pkg or n.strip().startswith(self.pkg+":") for n in names))
        first=self.fixed_stat(path,32*1024*1024,True)
        label=self.shell("ls","-Zd",path).strip()
        check(first[1]==self.uid and label.startswith("u:object_r:app_data_file:") and label.endswith(" "+path))
        self.owner_now();self.offline()
        check(self.root_pin(base)==root_pin and self.db_dir(base)[0]==db_pin and self.fixed_stat(path,32*1024*1024,True)==first and
              self.shell("ls","-Zd",path).strip()==label and
              self.shell("su",str(self.uid),"id","-u").splitlines()==[str(self.uid)])
        out=bounded_run(["adb","-s",self.serial,"shell","su",str(self.uid),
                         "/system/bin/sqlite3","-batch","-bail",path],
                        input_bytes=fixture_sql(),timeout=30,stdout_cap=64,stderr_cap=8192)
        check(out.returncode==0 and out.stdout in (b"1\n",b"1\r\n") and not out.stderr)
        self.offline();self.owner_now()
        second=self.fixed_stat(path,32*1024*1024,True)
        check(self.root_pin(base)==root_pin and self.db_dir(base)[0]==db_pin and tuple(second[i] for i in (1,2,3,5))==tuple(first[i] for i in (1,2,3,5))
              and self.shell("ls","-Zd",path).strip()==label)
        actual=self.capture(stop=False)
        check(actual==expected)
        print("QA_SIGNED_FEATURE_CONTROLLED_4_CATEGORIES_7_ITEMS_8_RECORDS=PASS",flush=True)
        passed()
        return actual

    def text_node(self,root,value,attr="text"):
        n=self.unique_node(root,value,attr)
        if n is None:return None
        self.bounds(n)
        check(n.get("enabled")=="true")
        return n

    def direct(self,value,attr="text"):
        self.act_scoped(lambda r:self.target(r,value,attr))

    def unique_scroll(self,root):
        regions=[]
        for n in self.own(root):
            if n.get("scrollable")!="true" or n.get("enabled")!="true":continue
            a,b,c,d=self.bounds(n)
            if c-a>=self.width*3//5 and d-b>=self.height//6:
                regions.append(n)
        check(len(regions)<=1)
        return regions[0] if regions else None

    def pin_route(self,anchor,attr="text"):
        self.wait(lambda r:self.text_node(r,anchor,attr))
        one=self.snapshot();two=self.snapshot()
        check(self.text_node(one,anchor,attr) is not None and self.text_node(two,anchor,attr) is not None)
        a=self.unique_scroll(one);b=self.unique_scroll(two)
        pin=(self.locator(one,a),self.bounds(a)) if a is not None else None
        check(pin==((self.locator(two,b),self.bounds(b)) if b is not None else None))
        self.scroll_pin=pin;self.route_anchor=(anchor,attr)

    def route_region(self,root):
        n=self.unique_scroll(root)
        check(self.route_anchor is not None)
        if self.scroll_pin is None:
            check(n is None and self.text_node(root,*self.route_anchor) is not None)
        else:check(n is not None and self.scroll_pin==(self.locator(root,n),self.bounds(n)))
        return n

    def candidate_in_region(self,root,finder):
        diagnose=PHASE in OLD_REOPEN_DIAGNOSTIC_PHASES
        try:
            region=self.route_region(root)
        except Hold:
            if diagnose:old_reopen_diag("ROUTE","HOLD")
            raise
        if diagnose:
            old_reopen_diag("ROUTE","PASS")
            old_reopen_diag("REGION","SCROLL" if region is not None else "NO_SCROLL")
        try:
            n=finder(root)
        except Hold:
            if diagnose:old_reopen_diag("FINDER","HOLD")
            raise
        if diagnose:
            old_reopen_diag("FINDER","PASS")
            old_reopen_diag("ROW","FOUND" if n is not None else "ABSENT")
        if n is None:return None
        try:
            if region is not None:check(region in self.ancestry(root,n))
            else:check(n.get("package")==self.pkg and self.text_node(root,*self.route_anchor) is not None)
        except Hold:
            if diagnose:old_reopen_diag("MEMBERSHIP","HOLD")
            raise
        if diagnose:old_reopen_diag("MEMBERSHIP","PASS")
        return n

    def viewport_signature(self,root):
        region=self.route_region(root)
        # Local equality only; no accessibility data or raw screenshots emitted.
        return tuple((n.get("text",""),n.get("content-desc",""),n.get("bounds",""),n.get("checked",""))
                     for n in region.iter("node") if n.get("package")==self.pkg)

    def scroll_until(self,finder):
        # A scroll is only inside a still-identical, uniquely identified app
        # scroll container, not a guessed swipe on the screen. A bounded
        # search in each direction never taps an unconfirmed target.
        diagnose=PHASE in OLD_REOPEN_DIAGNOSTIC_PHASES
        for direction in (1,-1):
            if diagnose:old_reopen_diag("DIRECTION","FORWARD" if direction==1 else "BACKWARD")
            stale=0
            for _ in range(16):
                if diagnose:old_reopen_diag("SNAPSHOT","FIRST")
                one=self.snapshot()
                n=self.candidate_in_region(one,finder)
                if n is not None:return
                if diagnose:old_reopen_diag("SNAPSHOT","SECOND")
                two=self.snapshot()
                n=self.candidate_in_region(two,finder)
                if n is not None:return
                region=self.route_region(two)
                if diagnose and region is None:old_reopen_diag("SCROLL","NO_REGION")
                check(region is not None) # no invented scroll when absent
                a,b,c,d=self.bounds(region)
                before=self.viewport_signature(two)
                stable=self.viewport_signature(one)==before
                if diagnose:old_reopen_diag("VIEWPORT","PRECHECK_PASS" if stable else "PRECHECK_HOLD")
                check(stable)
                x=(a+c)//2;lo=b+(d-b)//5;hi=b+4*(d-b)//5
                geometry=hi-lo>=96
                if diagnose:old_reopen_diag("SWIPE_GEOMETRY","PASS" if geometry else "HOLD")
                check(geometry)
                self.current();self.offline()
                if diagnose:old_reopen_diag("SCROLL","ADMITTED")
                start,end=(hi,lo) if direction==1 else (lo,hi)
                self.shell("input","swipe",str(x),str(start),str(x),str(end),"400")
                if diagnose:old_reopen_diag("SCROLL","INPUT_RETURNED")
                time.sleep(.5);self.offline()
                if diagnose:old_reopen_diag("SNAPSHOT","AFTER_SWIPE")
                post=self.snapshot()
                same=self.viewport_signature(post)==before
                if diagnose:old_reopen_diag("VIEWPORT","POST_SAME" if same else "POST_MOVED")
                stale=stale+1 if same else 0
                if stale>=2:
                    if diagnose:old_reopen_diag("SCROLL","STALE_END")
                    break
        if diagnose:
            old_reopen_diag("SCROLL","FINAL_CHECK")
            old_reopen_diag("SNAPSHOT","FINAL")
        check(self.candidate_in_region(self.snapshot(),finder) is not None)

    def see(self,value,attr="text"):
        finder=lambda r:self.text_node(r,value,attr)
        self.scroll_until(finder)
        check(self.candidate_in_region(self.snapshot(),finder) is not None)

    def click(self,value,attr="text"):
        finder=lambda r:self.target(r,value,attr)
        self.scroll_until(finder)
        self.act_scoped(lambda r:self.candidate_in_region(r,finder))

    def inventory(self,zh):
        diagnostic=PHASE=="OLD_FIXTURE_REOPEN_ROUTE"
        self.wait(lambda r:self.target(r,"入库" if zh else "Add Stock","content-desc"))
        if diagnostic:
            passed()
            phase("OLD_FIXTURE_REOPEN_PIN")
        self.pin_route("入库" if zh else "Add Stock","content-desc")
        if diagnostic:passed()

    def settings(self,zh):
        self.direct("统计" if zh else "Stats")
        self.direct("设置" if zh else "Settings","content-desc")
        self.pin_route("返回" if zh else "Back","content-desc")
        self.see("v1.4.5") # read only; never activate App version
        self.click("分类盘点工作清单" if zh else "Stocktake checklist")
        self.pin_route("返回设置" if zh else "Back to Settings")

    def return_inventory(self,zh):
        self.click("返回设置" if zh else "Back to Settings")
        self.pin_route("返回" if zh else "Back","content-desc")
        self.see("v1.4.5")
        self.direct("返回" if zh else "Back","content-desc")
        self.direct("库存" if zh else "Inventory")
        self.inventory(zh)

    def activity_identity(self):
        self.current()
        resumed,_=self.activity_window()
        ids=[]
        for line in resumed:
            found=re.findall(r"ActivityRecord\{([0-9a-fA-F]+)\s+u0\s+",
                             line)
            check(len(found)==1 and self.exact_component(line));ids.extend(found)
        check(ids and len(set(ids))==1)
        pids=self.shell("pidof",self.pkg).split()
        check(len(pids)==1 and re.fullmatch("[1-9][0-9]*",pids[0]))
        pid=pids[0]
        raw=self.shell("cat","/proc/"+pid+"/stat")
        prefix,sep,rest=raw.rpartition(") ")
        fields=rest.split()
        check(sep and prefix.startswith(pid+" (") and len(fields)>=20 and
              re.fullmatch("[1-9][0-9]*",fields[19]) and fields[0] not in ("Z","X"))
        self.current()
        return ids[0],pid,fields[19]

    def foreground_loss(self):
        phase("ACTUAL_HOME_FOREGROUND_LOSS")
        before=self.activity_identity()
        # Read the exact resolved default HOME; no external app launch or
        # guessed alternate component. Supported stock launcher only.
        outs=self.shell("cmd","package","resolve-activity","--brief","-a",
                        "android.intent.action.MAIN","-c","android.intent.category.HOME").splitlines()
        known={"com.android.launcher3/.Launcher":"com.android.launcher3/com.android.launcher3.Launcher",
               "com.google.android.apps.nexuslauncher/.NexusLauncherActivity":
                   "com.google.android.apps.nexuslauncher/com.google.android.apps.nexuslauncher.NexusLauncherActivity"}
        found=[key for line in outs for key,val in known.items() if line.strip() in (key,val)]
        check(len(found)==1)
        home=found[0];full=known[home]
        def is_home(line):
            return any(re.search(r"(?<![A-Za-z0-9_.$/])"+re.escape(x)+r"(?=\s|\}|$)",line)
                       for x in (home,full))
        self.current();self.offline()
        self.shell("input","keyevent","KEYCODE_HOME")
        end=time.monotonic()+15
        while True:
            self.owner_now()
            resumed,focus=self.activity_window()
            if resumed and all(is_home(l) for l in resumed) and len(focus)==1 and is_home(focus[0]):break
            check(time.monotonic()<end);time.sleep(.25)
        self.offline()
        self.start()
        check(self.activity_identity()==before)
        passed()

    def progress(self,zh,n,total):
        self.see(f"已查看 {n} / {total} 项" if zh else f"Reviewed {n} / {total} items")

    def read_stocktake(self,zh,n,total):
        self.click("读取清单" if zh else "Read checklist")
        self.pin_route("重新读取" if zh else "Read again")
        self.progress(zh,n,total)

    def scope(self,zh,cat,n,total):
        label={"a":"QA root A / QA leaf (#10003)",
               "b":"QA root B / QA leaf (#10004)",
               "none":"未分类" if zh else "Uncategorized",
               "all":"全部分类" if zh else "All categories"}[cat]
        self.click("选择分类" if zh else "Choose category")
        self.pin_route("返回清单" if zh else "Back to checklist")
        self.click(label)
        self.pin_route("选择分类" if zh else "Choose category")
        self.see(("范围：" if zh else "Scope: ")+label)
        self.progress(zh,n,total)

    def row_desc(self,zh,ident):
        names={
          10101:("QA duplicate","QA root A / QA leaf (#10003)","2.5","件","pcs"),
          10102:("QA duplicate","QA root B / QA leaf (#10004)","1.25","克","g"),
          10103:("QA zero","QA root A / QA leaf (#10003)","0","件","pcs"),
          10104:("QA uncategorized","未分类" if zh else "Uncategorized","1","盒","box"),
          10106:("QA unavailable","QA root B / QA leaf (#10004)","1.75","件","pcs"),
          10107:("QA long","未分类" if zh else "Uncategorized","1.25","件","pcs")}
        name,path,qty,zu,eu=names[ident]
        text=f"{name} (fixture) (#{ident}); {path}; "+(
            f"账面：{qty} {zu}" if zh else f"Recorded: {qty} {eu}")
        if ident==10103:text+="; "+("已用完（保留）" if zh else "Used up (kept)")
        return text

    def stock_row(self,zh,ident,checked,click=False):
        desc=self.row_desc(zh,ident)
        def finder(r):
            n=self.text_node(r,desc,"content-desc")
            if n is None or n.get("checkable")!="true" or n.get("checked")!=("true" if checked else "false"):
                return None
            if click and n.get("clickable")!="true":return None
            return n
        self.scroll_until(finder)
        check(self.candidate_in_region(self.snapshot(),finder) is not None)
        if click:self.act_scoped(lambda r:self.candidate_in_region(r,finder))

    def active_row(self,zh,ident):
        prefix=f"{ACTIVE} (#{ident}); "
        suffix="; 账面：3 件" if zh else "; Recorded: 3 pcs"
        def finder(r):
            nodes=[n for n in self.own(r) if n.get("content-desc","").startswith(prefix)
                   and n.get("content-desc","").endswith(suffix)
                   and n.get("checkable")=="true" and n.get("checked")=="false"]
            return nodes[0] if len(nodes)==1 else None
        self.scroll_until(finder)
        check(self.candidate_in_region(self.snapshot(),finder) is not None)

    def journal(self,zh,ident,name,code=None,unavailable=False,records=()):
        self.inventory(zh)
        desc=(f"查看流水：{name} (fixture)，商品 #{ident}" if zh else f"History: {name} (fixture), item #{ident}")
        if ident==10103:
            expand="展开已用完" if zh else "Expand used-up"
            collapse="收起已用完" if zh else "Collapse used-up"
            self.scroll_until(lambda r:self.target(r,expand,"content-desc") or self.target(r,collapse,"content-desc"))
            r=self.snapshot()
            if self.target(r,expand,"content-desc") is not None:
                self.act_scoped(lambda q:self.candidate_in_region(q,lambda x:self.target(x,expand,"content-desc")))
            else:check(self.target(r,collapse,"content-desc") is not None)
            self.inventory(zh)
        self.click(desc,"content-desc")
        title="商品库存流水" if zh else "Item stock history"
        reread="重新读取" if zh else "Read again"
        self.wait(lambda r:self.target(r,reread))
        self.pin_route(title)
        item_id=f"商品 #{ident}" if zh else f"Item #{ident}"
        self.see(item_id);self.see(name)
        if code is not None:
            self.see(code)
            self.see("本机记录，不证明实物条码或唯一归属。" if zh else
                     "Local record only; not proof of the physical barcode or unique ownership.")
        elif unavailable:
            self.see("本次无法完整安全展示登记条码。" if zh else
                     "The recorded barcode cannot be fully displayed safely in this read.")
        else:self.see("未登记" if zh else "Not recorded")
        # Exact anchored current section, no stale peer/raw unsupported text
        # in the visible value viewport. This is not a full accessibility tree
        # guarantee for materialized-offscreen rows.
        r=self.snapshot()
        for other in (FIRST_CODE,PEER_CODE,LONG_CODE,"QA code with space","QA-NEVER-DISPLAY-REMOVED"):
            if other!=code: check(not self.text(r,other))
        for record in records:
            self.see(f"流水 #{record}" if zh else f"Record #{record}")
        if records:
            self.direct(reread)
            self.wait(lambda r:self.target(r,reread))
            self.pin_route(title)
            self.see(item_id);self.see(code)
        self.direct("关闭" if zh else "Close")
        self.inventory(zh)
        check(not self.text(self.snapshot(),title))

    def feature_phase(self,zh,baseline):
        phase("SIGNED_ZH_ROUTE" if zh else "SIGNED_EN_ROUTE")
        ident=atom(find_item(baseline,ACTIVE),TABLES["item"],"id")
        self.inventory(zh);self.settings(zh)
        self.see("尚未读取。" if zh else "Not read yet.")
        self.read_stocktake(zh,0,7);self.active_row(zh,ident)
        for row in (10101,10102,10103,10104,10106,10107):
            self.stock_row(zh,row,False)
        # 7/7 expected visible identities above excludes removed 10105.
        self.scope(zh,"a",0,2);self.stock_row(zh,10101,False,True)
        self.stock_row(zh,10101,True);self.stock_row(zh,10103,False)
        self.scope(zh,"b",0,2);self.stock_row(zh,10102,False)
        self.scope(zh,"none",0,2);self.stock_row(zh,10104,False)
        self.scope(zh,"all",1,7)
        self.foreground_loss()
        phase("SIGNED_ZH_ROUTE" if zh else "SIGNED_EN_ROUTE")
        self.pin_route("返回设置" if zh else "Back to Settings")
        self.see("尚未读取。" if zh else "Not read yet.")
        self.read_stocktake(zh,0,7);self.stock_row(zh,10101,False,True)
        self.progress(zh,1,7);self.return_inventory(zh)
        self.journal(zh,10101,"QA duplicate",FIRST_CODE,records=(10204,10201))
        self.journal(zh,10102,"QA duplicate",PEER_CODE)
        self.journal(zh,10104,"QA uncategorized")
        self.journal(zh,10106,"QA unavailable",unavailable=True)
        self.journal(zh,10107,"QA long",LONG_CODE)
        self.journal(zh,10103,"QA zero",FIRST_CODE)
        self.settings(zh)
        self.see("尚未读取。" if zh else "Not read yet.")
        self.read_stocktake(zh,0,7);self.stock_row(zh,10101,False);self.stock_row(zh,10102,False)
        self.return_inventory(zh)
        self.offline();passed()

    def upgrade(self,p):
        self.initial_device()
        self.old_install(self.work/"old.apk",p["old"])
        self.old_ui_seed()
        phase("OLD_UI_BASELINE")
        before=self.capture();verify_old_seed(before)
        check(before["prefs"]["i18n.xml"][1]=={"lang":("string",None,"en")})
        report_digest("OLD_UI",before);passed()
        baseline=self.seed_feature(before,p)
        phase("OLD_FIXTURE_REOPEN_START")
        self.start();passed()
        phase("OLD_FIXTURE_REOPEN_ROUTE")
        self.inventory(False)
        phase("OLD_FIXTURE_ACTIVE_SEARCH")
        self.scroll_until(lambda r:self.new_row(r,3));passed()
        phase("OLD_FIXTURE_ACTIVE_RECHECK")
        check(self.candidate_in_region(self.snapshot(),lambda r:self.new_row(r,3)) is not None);passed()
        phase("OLD_FIXTURE_TYPED_REOPEN_EQUAL")
        reopened=self.capture()
        old_reopen_diag("TYPED_CAPTURE","PASS")
        equal=reopened==baseline
        old_reopen_diag("TYPED_EQUAL","PASS" if equal else "HOLD")
        check(equal);passed()
        self.candidate_upgrade(p)
        phase("PRELAUNCH_EQUAL")
        check(self.capture(stop=False)==baseline);sess=self.installer_receipt()
        report_digest("PRELAUNCH",baseline);passed()
        self.start();self.feature_phase(False,baseline)
        phase("SIGNED_EN_DURABLE_EQUAL")
        check(self.capture()==baseline and self.installer_receipt()==sess);passed()
        self.start();self.inventory(False)
        self.direct("中文")
        self.wait(lambda r:self.target(r,"入库","content-desc"))
        # Wait for the actual exact typed preference to be durable before
        # stopping. No preference edit from the host.
        import tempfile
        end=time.monotonic()+15
        while True:
            try:
                base=self.root_dir();pin=self.exact_pref_dir(base)
                path=base+"/shared_prefs/i18n.xml";meta=self.remote_meta(path,65536,True)
                out=bounded_run(["adb","-s",self.serial,"exec-out","head","-c",str(meta[0]+1),path],
                                timeout=15,stdout_cap=meta[0],stderr_cap=8192)
                check(out.returncode==0 and not out.stderr and len(out.stdout)==meta[0]
                      and hashlib.sha256(out.stdout).hexdigest()==meta[4]
                      and self.remote_meta(path,65536,True)==meta and self.exact_pref_dir(base)==pin)
                with tempfile.TemporaryDirectory(prefix="lang-witness-",dir=self.work) as tmp:
                    fp=Path(tmp)/"i18n.xml";fp.write_bytes(out.stdout)
                    check(prefs_snapshot(fp)[1]=={"lang":("string",None,"zh")})
                break
            except Hold:
                check(time.monotonic()<end);time.sleep(.25)
        after=self.capture();language_only(baseline,after,"zh")
        check(self.installer_receipt()==sess)
        print("QA_SIGNED_FEATURE_EXPLICIT_LANG_ONLY=PASS",flush=True)
        self.start();self.feature_phase(True,after)
        phase("SIGNED_ZH_DURABLE_EQUAL")
        check(self.capture()==after and self.installer_receipt()==sess);passed()
        self.start();self.inventory(True)
        check(self.capture()==after and self.installer_receipt()==sess)
        self.installed(p["new"],"1.4.5",11)
        expect_file(self.work/"old.apk",p["old"]);expect_file(self.work/"signed.apk",p["new"])
        self.offline()
        print("QA_SIGNED_FEATURE_ACTUAL_ORIGINAL_SAME_UID_ZH_EN_NO_SCAN_PROVIDER=PASS",flush=True)
        print("QA_SIGNED_FEATURE_DURABLE_TYPED_EQUAL_EXCEPT_EXACT_LANGUAGE=PASS",flush=True)
        print("QA_SIGNED_FEATURE_STOCKTAKE_JOURNAL_ROUTE=PASS",flush=True)


def self_test():
    import sqlite3,copy
    def reject(fn):
        try:fn()
        except CleanupHold:raise
        except Hold:return
        raise AssertionError("negative fixture admitted")
    # Fixed root diagnostic categories and unchanged V4 acceptance. No ADB.
    import contextlib,io
    for prefix,kind in ((ROOT_RESTART,"RESTART"),(ROOT_ALREADY,"ALREADY"),(ROOT_REFUSAL,"REFUSAL")):
        for tail,label in ((b"","BARE"),(b"\n","LF"),(b"\r\n","CRLF"),(b"\n\r\n","MULTI_EOL")):
            check(root_reply_envelope(prefix+tail)==kind+"_"+label)
            with contextlib.redirect_stdout(io.StringIO()) as sink:
                ok=root_receipt(subprocess.CompletedProcess([],0,prefix+tail,b""))
            check(ok==(kind=="RESTART" and label in ("LF","CRLF")))
            check(("ROOT_STRICT=PASS" in sink.getvalue())==ok)
    for rc,out,err in ((1,ROOT_RESTART+b"\n",b""),(0,ROOT_RESTART+b"\n",b"secret stderr"),
                       (0,b"secret unknown",b""),(0,ROOT_RESTART+b"\x00",b""),(0,b"",b""),(0,b"\n",b"")):
        with contextlib.redirect_stdout(io.StringIO()) as sink:
            check(not root_receipt(subprocess.CompletedProcess([],rc,out,err)))
        check("secret" not in sink.getvalue() and "ROOT_STRICT=HOLD" in sink.getvalue())
    check(root_uid_category("2000")=="SHELL" and root_uid_category("0")=="ROOT" and root_uid_category("unknown")=="OTHER")
    # Exercise the bounded existing scroll route with an inert synthetic
    # device. No real UI/provider, and no new reads or input on this path.
    class TraceScroll:
        def __init__(self):self.trace=[];self.snap=0
        def snapshot(self):
            self.snap+=1;self.trace.append(("snapshot",self.snap));return self.snap
        def candidate_in_region(self,node,finder):
            self.trace.append(("candidate",node));return node if node==4 else None
        def route_region(self,node):self.trace.append(("region",node));return 8
        def bounds(self,node):self.trace.append(("bounds",node));return (0,0,900,1000)
        def viewport_signature(self,node):self.trace.append(("signature",node));return "before" if node<=2 else "moved"
        def current(self):self.trace.append(("current",))
        def offline(self):self.trace.append(("offline",))
        def shell(self,*args):self.trace.append(args)
    trace=TraceScroll();scope=globals();previous=scope["PHASE"];sleep=time.sleep
    try:
        phase("OLD_FIXTURE_ACTIVE_SEARCH");time.sleep=lambda _:None
        with contextlib.redirect_stdout(io.StringIO()) as sink:
            FeatureDevice.scroll_until(trace,lambda _:None)
        check(trace.trace==[("snapshot",1),("candidate",1),("snapshot",2),("candidate",2),
                            ("region",2),("bounds",8),("signature",2),("signature",1),
                            ("current",),("offline",),("input","swipe","450","800","450","200","400"),("offline",),
                            ("snapshot",3),("signature",3),("snapshot",4),("candidate",4)])
        check("OLD_REOPEN_VIEWPORT=PRECHECK_PASS" in sink.getvalue() and
              "OLD_REOPEN_VIEWPORT=POST_MOVED" in sink.getvalue() and
              "OLD_REOPEN_SCROLL=INPUT_RETURNED" in sink.getvalue())
        with contextlib.redirect_stdout(io.StringIO()) as sink:
            for kind,values in OLD_REOPEN_VALUES.items():
                for value in values:old_reopen_diag(kind,value)
            reject(lambda:old_reopen_diag("TYPE_UNKNOWN","secret"))
            reject(lambda:old_reopen_diag("ROW","secret"))
        check("secret" not in sink.getvalue())
    finally:
        scope["PHASE"]=previous;time.sleep=sleep
    # In-memory SQLite affinity and exact row/sequence oracle; no app or device.
    db=sqlite3.connect(":memory:")
    db.executescript("""
    PRAGMA foreign_keys=ON;
    CREATE TABLE category(id INTEGER PRIMARY KEY AUTOINCREMENT,name TEXT,parent_id INTEGER REFERENCES category(id),depth INTEGER,source TEXT,icon TEXT,sort INTEGER,created_at INTEGER);
    CREATE TABLE item(id INTEGER PRIMARY KEY AUTOINCREMENT,name TEXT,spec TEXT,unit TEXT,barcode TEXT,category_id INTEGER REFERENCES category(id),quantity REAL,low_threshold REAL,image_uri TEXT,note TEXT,expiry_enabled INTEGER,production_date INTEGER,shelf_life_days INTEGER,created_at INTEGER,updated_at INTEGER,deleted_at INTEGER);
    CREATE TABLE stock_record(id INTEGER PRIMARY KEY AUTOINCREMENT,item_id INTEGER REFERENCES item(id),type TEXT,delta REAL,before_qty REAL,after_qty REAL,batch_id INTEGER,reason TEXT,note TEXT,reverted_by INTEGER,created_at INTEGER);
    INSERT INTO category VALUES(1,'synthetic old',NULL,1,'user',NULL,1,1);
    INSERT INTO item VALUES(1,'UpgradeActiveA','','件',NULL,1,3.0,0.0,NULL,NULL,0,NULL,NULL,1,3,NULL);
    INSERT INTO stock_record VALUES(1,1,'IN',1.0,0.0,1.0,NULL,NULL,NULL,NULL,1);
    INSERT INTO stock_record VALUES(2,1,'IN',1.0,1.0,2.0,NULL,'MANUAL','Quick add',NULL,2);
    INSERT INTO stock_record VALUES(3,1,'IN',1.0,2.0,3.0,NULL,'MANUAL','Quick add',NULL,3);
    """)
    def canon():
        d={name:rows(db,name,TABLES[name],'"id"') for name in FIXTURE_ROWS}
        d["sqlite_sequence"]=rows(db,"sqlite_sequence",("name","seq"),'"name" COLLATE BINARY')
        return {"schema":"synthetic fixed test only","meta":None,"data":d,
                "prefs":{"i18n.xml":("a"*64,{"lang":("string",None,"en")})}}
    b=canon();want=expected_fixture(b)
    db.executescript(fixture_sql().decode("utf-8"))
    check(canon()==want and db.execute("PRAGMA foreign_key_check").fetchall()==[])
    reject(lambda:expected_fixture(canon()))
    changed=copy.deepcopy(want);changed["prefs"]["i18n.xml"]=("b"*64,{"lang":("string",None,"zh")})
    language_only(want,changed,"zh")
    bad=copy.deepcopy(changed);bad["data"]["item"]=bad["data"]["item"][:-1]
    reject(lambda:language_only(want,bad,"zh"))
    bad=copy.deepcopy(changed);bad["prefs"]["unrelated.xml"]=("c"*64,{})
    reject(lambda:language_only(want,bad,"zh"))
    reject(lambda:language_only(want,want,"zh"));db.close()
    # Synthetic accessibility only; exact app-owned unique controls, reject
    # stale/ambiguous container and target outside it. No adb/network.
    dev=FeatureDevice("emulator-5562","inventory",Path("/fixture"))
    dev.width,dev.height=1080,1920
    raw='<hierarchy><node package="cn.levanll.inventory" class="android.view.View" enabled="true" bounds="[0,0][1080,1920]"><node package="cn.levanll.inventory" class="android.widget.ScrollView" enabled="true" scrollable="true" bounds="[0,100][1080,1600]"><node package="cn.levanll.inventory" class="android.widget.Button" text="Current" enabled="true" clickable="true" bounds="[30,200][900,300]"/></node><node package="cn.levanll.inventory" class="android.widget.Button" text="Anchor" enabled="true" clickable="true" bounds="[0,0][100,80]"/></node></hierarchy>'
    root=ET.fromstring(raw);reg=dev.unique_scroll(root);dev.route_anchor=("Anchor","text")
    dev.scroll_pin=(dev.locator(root,reg),dev.bounds(reg))
    check(dev.candidate_in_region(root,lambda r:dev.target(r,"Current")) is not None)
    reject(lambda:dev.candidate_in_region(root,lambda r:dev.target(r,"Anchor")))
    dup=ET.fromstring(raw.replace('text="Anchor"','text="Current"'))
    check(dev.target(dup,"Current") is None)
    stale=ET.fromstring(raw.replace("[0,100][1080,1600]","[0,101][1080,1600]"))
    reject(lambda:dev.route_region(stale))
    no_scroll=ET.fromstring(raw.replace('scrollable="true"','scrollable="false"'))
    dev.scroll_pin=None
    check(dev.candidate_in_region(no_scroll,lambda r:dev.target(r,"Current")) is not None)
    reject(lambda:dev.route_region(ET.fromstring(raw.replace('scrollable="true"','scrollable="false"').replace('text="Anchor"','text="Wrong"'))))
    # Fixed host paths and redirect auth stripping; no actual request.
    req=urllib.request.Request("https://api.github.com/repos/Levanll/InventoryLedger/releases/assets/971797873",
                               headers={"Authorization":"Bearer SYNTHETIC"})
    class UnreadResponse:
        def __init__(self):self.closed=False;self.reads=0
        def read(self,*args):self.reads+=1;raise AssertionError("rejected redirect body must not be read")
        def close(self):self.closed=True
    redirected=AssetRedirect().redirect_request(req,UnreadResponse(),302,None,{},"https://release-assets.githubusercontent.com/fixture")
    check(not redirected.has_header("Authorization") and redirected.get_method()=="GET")
    from email.message import Message
    # Exercise the real stdlib http_error_302 path, not just HTTPError mocks.
    # In urllib it closes fp only after redirect_request returns successfully.
    for status in (301,302,303,307,308):
        cases=[(NoRedirect(),"https://release-assets.githubusercontent.com/fixture"),
               (NoRedirect(),"https://[broken"),
               (NoRedirect(),"file:///private/fixture"),
               (AssetRedirect(),"https://example.com/fixture"),
               (AssetRedirect(),"https://release-assets.githubusercontent.com:bad/fixture"),
               (AssetRedirect(),"https://[broken"),
               (AssetRedirect(),"file:///private/fixture")]
        if status!=302:cases.append((AssetRedirect(),"https://release-assets.githubusercontent.com/fixture"))
        for handler,destination in cases:
            fp=UnreadResponse();headers=Message();headers["Location"]=destination
            try:getattr(handler,"http_error_"+str(status))(req,fp,status,"synthetic",headers)
            except (Hold,ValueError,urllib.error.HTTPError):
                check(fp.closed and fp.reads==0)
            else:raise AssertionError("redirect policy negative admitted")
    # The approved real stdlib 302 must drain/close only the old response,
    # remove the bearer, and leave the distinct returned live response open.
    class AllowedOld(UnreadResponse):
        def read(self,*args):self.reads+=1;return b""
    class AllowedParent:
        def __init__(self):self.returned=UnreadResponse()
        def open(self,new,timeout):
            check(new.full_url=="https://release-assets.githubusercontent.com/fixture"
                  and new.get_method()=="GET" and not new.has_header("Authorization")
                  and timeout==30)
            return self.returned
    parent=AllowedParent();handler=AssetRedirect();handler.add_parent(parent)
    oldfp=AllowedOld();headers=Message();headers["Location"]="https://release-assets.githubusercontent.com/fixture"
    approved_req=urllib.request.Request(req.full_url,headers={"Authorization":"Bearer SYNTHETIC"})
    approved_req.timeout=30
    newfp=handler.http_error_302(approved_req,oldfp,302,"synthetic",headers)
    check(oldfp.closed and oldfp.reads==1 and newfp is parent.returned
          and not newfp.closed and newfp.reads==0)
    from unittest.mock import patch
    profiles={"old":OLD_PROFILES[10],"new":NEW_PROFILE}
    for which,status in (("old",404),("old",403),("new",403),("new",429)):
        fp=UnreadResponse()
        def mock_tag(repo,path,token):
            check(repo==REPO and token=="SYNTHETIC")
            if path=="git/ref/heads/main":
                return {"ref":"refs/heads/main","object":{"type":"commit","sha":NEW_PROFILE["source"]}}
            if path=="git/commits/"+NEW_PROFILE["source"]:
                return {"sha":NEW_PROFILE["source"],"tree":{"sha":PRODUCT_TREE}}
            check(path=="git/ref/tags/"+profiles[which]["tag"])
            raise urllib.error.HTTPError("https://api.github.com/fixture",status,"synthetic",{},fp)
        with patch.dict(globals(),{"json_api":mock_tag}):
            reject(lambda:verify_remote(profiles,"SYNTHETIC",which))
        check(fp.closed and fp.reads==0)
    reject(lambda:request(REPO,"issues","SYNTHETIC","application/vnd.github+json"))
    from unittest.mock import patch
    class FakeResponse:
        def __enter__(self):return self
        def __exit__(self,*args):pass
        def read(self,*args):raise AssertionError("anonymous body must not be read")
    class FakeOpener:
        def __init__(self,status):self.status=status
        def open(self,q,timeout):
            check(q.full_url=="https://api.github.com/repos/Levanll/InventoryLedger/releases/assets/971797873"
                  and q.get_method()=="GET" and q.get_header("Accept")=="application/octet-stream"
                  and not q.has_header("Authorization") and timeout==30)
            if self.status==200:return FakeResponse()
            raise urllib.error.HTTPError(q.full_url,self.status,"synthetic",{},None)
    p={"new":NEW_PROFILE}
    for status in (404,200,302,403):
        with patch("urllib.request.build_opener",return_value=FakeOpener(status)):
            if status==404:anonymous_octet_admission(p)
            else:reject(lambda:anonymous_octet_admission(p))
    cmd=lambda code:[sys.executable,"-c",code]
    check(bounded_run(cmd("import sys;sys.stdout.buffer.write(sys.stdin.buffer.read())"),input_bytes=b"test",stdout_cap=4).stdout==b"test")
    check(bounded_run(cmd("raise SystemExit(7)")).returncode==7)
    for source,timeout,cap,errcap in (("print('x'*32)",5,8,8),
        ("import sys;sys.stderr.write('x'*32)",5,8,8),("import time;time.sleep(3)",.1,8,8),
        ("import os,time;p=os.fork();os._exit(0) if p else time.sleep(30)",.6,8192,8192),
        ("import os,time;p=os.fork();os._exit(0) if p else None;os.close(1);os.close(2);time.sleep(30)",.6,8192,8192)):
        reject(lambda:bounded_run(cmd(source),timeout=timeout,stdout_cap=cap,stderr_cap=errcap))
    print("QA_SIGNED_FEATURE_NATIVE_SYNTHETIC_FIXTURE_UI_LOCATOR_COMMAND_SCOPE=PASS",flush=True)


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument("action",choices=("fetch","smoke"))
    parser.add_argument("pins");parser.add_argument("root")
    parser.add_argument("--serial",default="emulator-5562")
    parser.add_argument("--legacy",type=int,choices=(10,),required=True)
    args=parser.parse_args()
    p=load_pins(args.pins,args.legacy)
    root=Path(args.root).resolve(strict=True)
    check(root.is_dir() and not Path(args.root).is_symlink() and root==Path(args.root)
          and root.name.startswith("inventory-original-upgrade-10-"))
    if args.action=="fetch":
        fetch(p,root);return
    check(not os.environ.get("QA_READ_TOKEN"))
    identity(root/"old.apk",p["old"],"old")
    identity(root/"signed.apk",p["new"],"new")
    FeatureDevice(args.serial,"inventory",root).upgrade(p)

if __name__=="__main__":
    try:main()
    except CleanupHold:
        print("QA_SIGNED_FEATURE_HOLD=OWNED_COMMAND_CLEANUP_UNCONFIRMED",flush=True);sys.exit(3)
    except Exception as exc:
        if PHASE=="DRAFT_ASSET":
            if isinstance(exc,urllib.error.HTTPError):
                status="HTTP_"+str(exc.code) if exc.code in (400,401,403,404,409,422,429,500,502,503,504) else "HTTP_OTHER"
                exc.close()
            elif isinstance(exc,urllib.error.URLError):status="TRANSPORT_ERROR"
            elif isinstance(exc,Hold):status="PIN_OR_POLICY_MISMATCH"
            else:status="UNEXPECTED_ERROR"
            fetch_diagnostic(status)
        print("QA_SIGNED_FEATURE_HOLD="+PHASE,flush=True);sys.exit(2)
