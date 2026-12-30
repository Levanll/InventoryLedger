#!/usr/bin/env python3
"""One original public old APK installed-anchor observation; no app launch or private data."""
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
from contextlib import contextmanager

PKG="cn.levanll.inventory"
REPO="Levanll/InventoryLedger"
CERT="8a15bedb28f4b45fec8151a8a017c2a4ae91fee42b04d15b2d3c4a8226251fbd"
OLD_PROFILES={10:{"cert_sha256":"8a15bedb28f4b45fec8151a8a017c2a4ae91fee42b04d15b2d3c4a8226251fbd","version":"1.4.4","source":"212d9b82cb778cbda02ed96c84a349e1dd82689c","tag":"v1.4.4","release_id":502544966,"asset_id":971127028,"signed_sha256":"9070c2a68d0bd6a5dbad2e17e17362b2b2ccaaa421604a59d3fe725e877e0c98","signed_bytes":3041675,"asset_name":"InventoryLedger-1.4.4.apk","target_commitish":"original/inventory-v1.4.4-candidate-20261227","tag_ref_sha":"212d9b82cb778cbda02ed96c84a349e1dd82689c","tag_ref_type":"commit","draft":False,"prerelease":False}}
OLD_CODE=10
PHASE="START"
API="https://api.github.com/repos/"+REPO+"/"
OLD=OLD_PROFILES[10]
OLD_RELEASE=OLD["release_id"]
OLD_ASSET=OLD["asset_id"]
OLD_TAG=OLD["tag"]
OLD_SHA=OLD["signed_sha256"]
OLD_BYTES=OLD["signed_bytes"]
OLD_NAME=OLD["asset_name"]
OLD_SOURCE=OLD["source"]
CAP=256*1024

class Hold(Exception):
    pass


class TransportCleanupHold(Hold):
    """An exact HTTP error/redirect response close was not confirmed."""


def close_http_response(response):
    # One close attempt; no body read, retry, raw exception or uncertain PASS.
    try:
        response.close()
    except Exception:
        raise TransportCleanupHold() from None


def check(condition):
    if not condition:
        raise Hold()


def phase(name):
    global PHASE
    PHASE = name


def passed():
    print("QA_COMPAT_" + PHASE + "=PASS", flush=True)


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


SERIAL="emulator-5562"
FP="google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys"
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
    p=sel=stdout=stderr=stdin=None
    stdin_attempted=False
    stdin_failed=False
    start=None
    reaped=False
    pending=None
    try:
        # Acquire each actually returned resource within the finalizer scope.
        # A failed constructor/selector/handle acquisition has no proven
        # leader ownership or clean drain; never guess a process or wait.
        try:
            p=subprocess.Popen(argv,stdin=subprocess.PIPE if input_bytes is not None else subprocess.DEVNULL,stdout=subprocess.PIPE,
                               stderr=subprocess.PIPE,start_new_session=True)
            acquired={}
            acquisition_failed=False
            for name in ("stdout","stderr","stdin"):
                try:acquired[name]=getattr(p,name)
                except BaseException:
                    acquired[name]=None;acquisition_failed=True
            stdout=acquired["stdout"];stderr=acquired["stderr"];stdin=acquired["stdin"]
            need(not acquisition_failed and stdout is not None and stderr is not None
                 and stdout is not stderr and (stdin is not None)==(input_bytes is not None)
                 and stdin is not stdout and stdin is not stderr,"COMMAND_PIPE_ACQUISITION_UNCONFIRMED")
            sel=selectors.DefaultSelector()
            need(sel is not None,"COMMAND_SELECTOR_ACQUISITION_UNCONFIRMED")
            streams={stdout:bytearray(),stderr:bytearray()}
            limits={stdout:cap,stderr:errcap}
            deadline=time.monotonic()+timeout
        except CleanupHold:raise
        except BaseException:
            raise CleanupHold("COMMAND_ACQUISITION_UNCONFIRMED") from None
        # Never call poll() before residual-group proof: it reaps the leader and
        # makes a subsequent process-group signal vulnerable to PID/group reuse.
        try: start=leader_witness(p.pid)
        except CleanupHold:raise
        except BaseException:
            raise CleanupHold("COMMAND_LEADER_UNCONFIRMED") from None
        registrations_complete=False
        try:
            for stream in streams: sel.register(stream,selectors.EVENT_READ)
            registrations_complete=True
            if input_bytes is not None:
                stdin.write(input_bytes)
                stdin_attempted=True
                try:stdin.close()
                except BaseException:
                    stdin_failed=True;raise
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
        except BaseException as initial:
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
            except BaseException as cleanup:
                # An interrupted/failed owned cleanup is uncertain even when
                # the interruption is not an ordinary subprocess exception.
                # Preserve the original sticky object if one was pending;
                # otherwise preserve a newly raised sticky cleanup object.
                if isinstance(initial,CleanupHold):raise initial from None
                if isinstance(cleanup,CleanupHold):raise
                raise CleanupHold("COMMAND_RESIDUAL_CLEANUP_UNCONFIRMED") from None
            raise
        return subprocess.CompletedProcess(argv,rc,bytes(streams[stdout]),bytes(streams[stderr]))
    except BaseException as exc:
        # Record this invocation's escaping exception, not sys.exc_info()
        # inherited from a caller's unrelated active exception handler.
        if p is not None and not reaped and not isinstance(exc,CleanupHold):
            pending=CleanupHold("COMMAND_UNREAPED_EXIT_UNCONFIRMED")
            raise pending from None
        pending=exc
        raise
    finally:
        # Exact once-only independent close attempt for every acquired handle.
        # A failed close never skips later acquired handles or replaces an
        # already pending sticky cleanup exception with ordinary uncertainty.
        uncertain=stdin_failed
        attempted=[stdin] if stdin_attempted else []
        for resource in (sel,stdout,stderr,stdin):
            if resource is None or any(resource is prior for prior in attempted):continue
            attempted.append(resource)
            try:resource.close()
            except BaseException:uncertain=True
        if uncertain and not isinstance(pending,CleanupHold):
            raise CleanupHold("COMMAND_RESOURCE_CLEANUP_UNCONFIRMED") from None


def run(args, timeout=30):
    out=bounded_run(args,timeout)
    check(out.returncode==0 and not out.stderr)
    return out.stdout.decode("utf-8", errors="strict")



class OfflineMalformed(Exception):
    """Uncertain readback is terminal, not a retryable convergence state."""


def scalar(raw,values):
    # Exact one value, optional one conventional line ending only.
    for item in values:
        if raw in (item,item+"\n",item+"\r\n"):return item
    return None

def binary(raw):
    v=scalar(raw,("0","1"))
    return "ZERO" if v=="0" else "ONE" if v=="1" else "OTHER"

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

def wifi_kind(raw):
    lines=reserved_lines(raw,"wifiis")
    if not lines:return "ABSENT"
    if lines==["Wifi is disabled"]:return "UNIQUE_EXPECTED"
    if lines==["Wifi is enabled"]:return "UNIQUE_ON"
    return "OTHER_OR_MULTIPLE"

def default_kind(raw):
    lines=reserved_lines(raw,"activedefaultnetwork")
    if not lines:return "ABSENT"
    if lines==["Active default network: none"]:return "UNIQUE_EXPECTED"
    if len(lines)==1 and re.fullmatch(r"Active default network: [1-9][0-9]{0,9}",lines[0]):return "UNIQUE_ACTIVE"
    return "OTHER_OR_MULTIPLE"

def exact_offline_state(air,mobile,wifi,network):
    kinds=(binary(air),binary(mobile),wifi_kind(wifi),default_kind(network))
    if not (kinds[0] in ("ZERO","ONE") and kinds[1] in ("ZERO","ONE") and
            kinds[2] in ("UNIQUE_EXPECTED","UNIQUE_ON") and
            kinds[3] in ("UNIQUE_EXPECTED","UNIQUE_ACTIVE")):
        raise OfflineMalformed()
    return kinds==("ONE","ZERO","UNIQUE_EXPECTED","UNIQUE_EXPECTED")


def emit(kind,value="PASS"):
    print("QA_INVENTORY_OLD_ANCHOR_"+kind+"="+value,flush=True)

def sticky_emit(kind,value):
    # Best-effort fixed diagnostic only while exact CleanupHold is pending.
    # No logging exception (including broken stdout) may replace that state.
    try:emit(kind,value)
    except BaseException:pass

def stage(name):
    global PHASE
    PHASE=name
    emit("STAGE",name)

def uid_category(raw):
    return "SHELL" if scalar(raw,("2000",))=="2000" else "OTHER"

def canonical_lines(text):
    check(type(text) is str and not any((ord(c)<32 and c not in "\t\n\r") or 127<=ord(c)<=159 or c in "\u2028\u2029" for c in text))
    if "\r" in text:
        residual=text.replace("\r\n","")
        check("\r" not in residual and "\n" not in residual)
        lines=text.split("\r\n")
    else:lines=text.split("\n")
    if lines and lines[-1]=="":lines.pop()
    return lines

def parse_rows(text):
    lines=canonical_lines(text)
    check(lines and lines[0]=="List of devices attached")
    rows=[]
    for line in lines[1:]:
        if line=="":continue
        check(re.fullmatch(r"[A-Za-z0-9._:-]+[ \t]+[A-Za-z]+",line) is not None)
        rows.append(line.split())
    return rows


def identity(path, p, which):
    check(which=="old")
    phase("OLD_SIGNED_IDENTITY")
    expect_file(path, p)
    pkg=PKG
    name,code=OLD_PROFILES[OLD_CODE]["version"],OLD_CODE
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



def framed(raw,cap=CAP):
    check(type(raw) is bytes and 0<len(raw)<=cap)
    if raw.endswith(b"\r\n"):
        other=raw.replace(b"\r\n",b"")
        check(b"\r" not in other and b"\n" not in other)
        raw=raw.replace(b"\r\n",b"\n")
    else:check(raw.endswith(b"\n") and b"\r" not in raw)
    s=raw.decode("utf-8","strict")
    check(not any(ord(c)<32 and c not in "\n\t" or 127<=ord(c)<=159 or c in "\u2028\u2029" for c in s))
    return s[:-1].split("\n")

def require(ok,label):
    need(ok,label)

_response_uncertain=[]
@contextmanager
def public_response(path,binary=False):
    r=public_request(path,binary)
    try:yield r
    finally:close_response(r)
def close_response(fp):
    # Never drain a rejected or superseded response body. If close itself
    # fails, remain HOLD; never emit the exception or the response itself.
    try:fp.close()
    except BaseException:
        _response_uncertain.append(fp)
        raise CleanupHold("PUBLIC_CLOSE") from None

class NoRedirect(urllib.request.HTTPRedirectHandler):
    # Override actual stdlib HTTP status entrypoints, not just the callback:
    # the default handler parses Location and can reject/raise before callback.
    def http_error_302(self,req,fp,code,msg,headers):
        close_response(fp)
        raise Hold("PUBLIC_REDIRECT")
    http_error_301=http_error_303=http_error_307=http_error_308=http_error_302
    http_error_300=http_error_304=http_error_305=http_error_306=http_error_309=http_error_302
    def redirect_request(self,req,fp,code,msg,headers,newurl):
        close_response(fp)
        raise Hold("PUBLIC_REDIRECT")

class OldAssetRedirect(NoRedirect):
    def http_error_302(self,req,fp,code,msg,headers):
        # A single absolute, ASCII Location from the exact public old-asset
        # GET only. No URI fallback, pre-normalization, alternate URL, proxy
        # or automatic stdlib body drain. Every 30x original closes unread.
        try:
            require(code==302 and req.full_url==API+"releases/assets/"+str(OLD_ASSET) and
                    req.get_method()=="GET","PUBLIC_REDIRECT")
            locations=headers.get_all("Location",[])
            require(len(locations)==1 and not headers.get_all("URI",[]),"PUBLIC_REDIRECT")
            newurl=locations[0]
            require(type(newurl) is str and 0<len(newurl)<=16384 and all(33<=ord(c)<=126 for c in newurl)
                    and "\\" not in newurl,"PUBLIC_REDIRECT")
            try:
                u=urllib.parse.urlsplit(newurl)
                host=u.hostname
                require(u.scheme=="https" and host in {"release-assets.githubusercontent.com","objects.githubusercontent.com"} and
                        u.netloc in (host,host+":443") and u.username is None and u.password is None and u.port in (None,443) and
                        u.path.startswith("/") and not u.fragment,"PUBLIC_REDIRECT")
            except (ValueError,TypeError):raise Hold("PUBLIC_REDIRECT") from None
            new=urllib.request.Request(newurl,method="GET",headers={"Accept":"application/octet-stream"})
        finally:
            close_response(fp)
        # The exact original API URL condition above prevents every second
        # hop. This request carries only the public Accept header.
        return self.parent.open(new,timeout=req.timeout)
    http_error_301=http_error_303=http_error_307=http_error_308=http_error_302

def safe_diag(label,value="PASS"):
    # Only ordinary output errors are optional. Cancellation or unexpected
    # execution failures propagate to the guarded sticky terminal handler.
    try: emit("ANCHOR_"+label,value)
    except (OSError,ValueError): pass

def diag_check(label,condition):
    safe_diag(label,"PASS" if condition else "HOLD")
    check(condition)

def public_request(path,binary=False):
    allowed={"git/ref/tags/"+OLD_TAG,"releases/"+str(OLD_RELEASE),"releases/assets/"+str(OLD_ASSET),"releases/latest"}
    check(path in allowed and (not binary or path=="releases/assets/"+str(OLD_ASSET)))
    req=urllib.request.Request(API+path,method="GET",headers={"Accept":"application/octet-stream" if binary else "application/vnd.github+json",
        "X-GitHub-Api-Version":"2022-11-28","User-Agent":"inventory-original-old-installed-anchor"})
    try:
        return urllib.request.build_opener(urllib.request.ProxyHandler({}),OldAssetRedirect() if binary else NoRedirect()).open(req,timeout=30)
    except urllib.error.HTTPError as exc:
        try:
            safe_diag("PUBLIC_HTTP","HTTP_"+str(exc.code) if exc.code in (403,404,429,500) else "HTTP_OTHER")
        finally:close_response(exc)
        raise Hold() from None

def public_json(path):
    with public_response(path) as r:
        check(r.status==200)
        raw=r.read(1024*1024+1)
        check(0<len(raw)<=1024*1024)
        def unique(pairs):
            out={}
            for k,v in pairs:
                check(k not in out);out[k]=v
            return out
        return json.loads(raw,object_pairs_hook=unique)

def old_asset_matches(a):
    return type(a) is dict and a.get("id")==OLD_ASSET and a.get("name")==OLD_NAME and a.get("state")=="uploaded" and a.get("size")==OLD_BYTES and a.get("digest")=="sha256:"+OLD_SHA

def verify_public():
    safe_diag("PUBLIC_TAG","START")
    ref=public_json("git/ref/tags/"+OLD_TAG)
    check(ref.get("ref")=="refs/tags/"+OLD_TAG and ref.get("object",{}).get("type")=="commit" and ref["object"].get("sha")==OLD_SOURCE)
    safe_diag("PUBLIC_RELEASE","START")
    rel=public_json("releases/"+str(OLD_RELEASE))
    check(rel.get("id")==OLD_RELEASE and rel.get("tag_name")==OLD_TAG and rel.get("target_commitish")==OLD["target_commitish"]
          and rel.get("draft") is False and rel.get("prerelease") is False and type(rel.get("published_at")) is str)
    assets=rel.get("assets")
    check(type(assets) is list and len(assets)==1 and old_asset_matches(assets[0]))
    safe_diag("PUBLIC_ASSET","START")
    check(old_asset_matches(public_json("releases/assets/"+str(OLD_ASSET))))
    safe_diag("PUBLIC_LATEST","START")
    latest=public_json("releases/latest")
    check(latest.get("id")==OLD_RELEASE and latest.get("tag_name")==OLD_TAG
          and latest.get("draft") is False and latest.get("prerelease") is False)
    safe_diag("PUBLIC_METADATA")

@contextmanager
def local_file(path,mode):
    f=path.open(mode)
    try:yield f
    finally:
        try:f.close()
        except BaseException:
            _response_uncertain.append(f)
            raise CleanupHold("PUBLIC_LOCAL_CLOSE") from None

def fetch_old(path):
    verify_public()
    check(not path.exists() and not path.is_symlink())
    began=time.monotonic();n=0;h=hashlib.sha256()
    with public_response("releases/assets/"+str(OLD_ASSET),True) as r:
        check(r.status==200)
        with local_file(path,"xb") as out:
            while True:
                check(time.monotonic()-began<180)
                chunk=r.read(65536)
                if not chunk:break
                n+=len(chunk);check(n<=OLD_BYTES);h.update(chunk);out.write(chunk)
    check(n==OLD_BYTES and h.hexdigest()==OLD_SHA)
    expect_file(path,OLD)
    verify_public()
    safe_diag("PUBLIC_OLD_BYTES")
def cardinality(values):
    return "ZERO" if len(values)==0 else "ONE" if len(values)==1 else "MULTIPLE"

def diag_frame(label,raw,cap=CAP):
    try:value=framed(raw,cap)
    except UnicodeDecodeError:
        safe_diag(label,"INVALID_UTF8");raise
    except Hold:
        safe_diag(label,"HOLD");raise
    safe_diag(label,"PASS")
    return value

class Device:
    def __init__(self,work):
        self.serial=SERIAL
        self.pkg=PKG
        self.work=work
        self.width,self.height=1080,1920
        self.uid=None
    def root_owned(self):
        # Same host exact scratch/parent pins, fresh before each PID bracket.
        import stat
        root=self.work;parent=root.parent
        check(root.is_absolute() and root.resolve(strict=True)==root and not root.is_symlink()
              and root.is_dir() and parent.resolve(strict=True)==parent and not parent.is_symlink()
              and str(parent)==os.environ.get("RUNNER_TEMP"))
        a=root.lstat();b=parent.lstat()
        def pin(s):return f"{s.st_dev}:{s.st_ino}:{s.st_uid}:{stat.S_IMODE(s.st_mode):o}"
        check(stat.S_ISDIR(a.st_mode) and a.st_uid==os.getuid() and stat.S_IMODE(a.st_mode)==0o700
              and stat.S_ISDIR(b.st_mode) and pin(a)==os.environ.get("QA_ROOT_PIN")
              and pin(b)==os.environ.get("QA_ROOT_PARENT_PIN"))

    def host_pid_owned(self):
        self.root_owned()
        pid=os.environ.get("QA_OWNED_PID","")
        start=os.environ.get("QA_OWNED_STARTTIME","")
        check(re.fullmatch(r"[1-9][0-9]*",pid) and re.fullmatch(r"[1-9][0-9]*",start))
        path=Path("/proc")/pid/"stat"
        check(path.stat().st_uid==os.getuid())
        raw=path.read_text(encoding="ascii")
        fields=raw.rsplit(") ",1)[-1].split()
        check(raw.startswith(pid+" (") and len(fields)>=20 and fields[0]!="Z" and fields[19]==start)

    def preapp_command(self,label,argv,deadline=None,timeout=15,cap=65536):
        # Exact no-app provider command bounds; fixed labels only.
        print("QA_INVENTORY_OLD_ANCHOR_PREFLIGHT_STAGE="+label,flush=True)
        if deadline is not None:
            timeout=min(timeout,deadline-time.monotonic())
            if timeout<=0:raise OfflineMalformed()
        try:
            result=bounded_run(argv,timeout,cap,min(cap,65536))
        except CleanupHold:
            sticky_emit("PREFLIGHT_COMMAND","HOLD_CLEANUP_UNCONFIRMED")
            raise
        except Hold as exc:
            reason={"COMMAND_WATCHDOG":"TIMEOUT","COMMAND_BYTE_BOUND":"OUTPUT_CAP",
                    "COMMAND_RESIDUAL_SESSION":"RESIDUAL_SESSION"}.get(str(exc),"HOLD_OTHER")
            print("QA_INVENTORY_OLD_ANCHOR_PREFLIGHT_COMMAND="+reason,flush=True)
            raise OfflineMalformed() from None
        if result.returncode!=0 or result.stderr:
            print("QA_INVENTORY_OLD_ANCHOR_PREFLIGHT_COMMAND="+("NONZERO" if result.returncode!=0 else "STDERR_PRESENT"),flush=True)
            raise OfflineMalformed()
        if deadline is not None and time.monotonic()>=deadline:
            print("QA_INVENTORY_OLD_ANCHOR_PREFLIGHT_COMMAND=DEADLINE",flush=True)
            raise OfflineMalformed()
        try:
            text=result.stdout.decode("utf-8",errors="strict")
        except UnicodeDecodeError:
            print("QA_INVENTORY_OLD_ANCHOR_PREFLIGHT_COMMAND=INVALID_UTF8",flush=True)
            raise OfflineMalformed() from None
        print("QA_INVENTORY_OLD_ANCHOR_PREFLIGHT_COMMAND=ZERO_EMPTY_STDERR",flush=True)
        return text

    def preapp_shell(self,label,*args,deadline=None,cap=65536):
        return self.preapp_command(label,["adb","-s",self.serial,"shell",*args],deadline,cap=cap)

    def strict_rows(self,label,deadline=None):
        text=self.preapp_command(label,["adb","devices"],deadline,10,4096)
        return parse_rows(text)

    def preapp_owner(self,deadline=None,uid="2000"):
        check(uid=="2000")
        self.host_pid_owned()
        check(self.strict_rows("SERIAL_PRE",deadline)==[[self.serial,"device"]])
        avd=os.environ.get("QA_OWNED_AVD","")
        check(avd=="inventory-original-"+re.sub("[^A-Za-z0-9]","",self.work.name))
        text=self.preapp_command("AVD",["adb","-s",self.serial,"emu","avd","name"],deadline,10,4096)
        check(canonical_lines(text)==[avd,"OK"])
        check(self.strict_rows("SERIAL_POST",deadline)==[[self.serial,"device"]])
        self.host_pid_owned()
        observed=uid_category(self.preapp_shell("SHELL_UID","id","-u",deadline=deadline,cap=64))
        emit("UID_WITNESS",observed)
        check(observed=="SHELL")
        check(scalar(self.preapp_shell("CURRENT_USER","am","get-current-user",deadline=deadline,cap=64),("0",))=="0")
        emit("CURRENT_USER","ZERO")
        # Re-admit same host/serial/AVD after exact UID/user reads, not just
        # the owner sample from before them. No connection reset or effect.
        self.host_pid_owned()
        check(self.strict_rows("SERIAL_UID_POST_PRE",deadline)==[[self.serial,"device"]])
        text=self.preapp_command("AVD_UID_POST",["adb","-s",self.serial,"emu","avd","name"],deadline,10,4096)
        check(canonical_lines(text)==[avd,"OK"])
        check(self.strict_rows("SERIAL_UID_POST_FINAL",deadline)==[[self.serial,"device"]])
        self.host_pid_owned()
        if deadline is not None:check(time.monotonic()<deadline)
        emit("OWNER")

    def offline_sample(self,deadline,uid):
        self.preapp_owner(deadline,uid)
        air=self.preapp_shell("AIRPLANE_READ","settings","get","global","airplane_mode_on",deadline=deadline,cap=64)
        mobile=self.preapp_shell("MOBILE_READ","settings","get","global","mobile_data",deadline=deadline,cap=64)
        wifi=self.preapp_shell("WIFI_READ","cmd","wifi","status",deadline=deadline,cap=4096)
        network=self.preapp_shell("DEFAULT_NETWORK_READ","dumpsys","connectivity",deadline=deadline,cap=2*1024*1024)
        self.preapp_owner(deadline,uid)
        kinds=(binary(air),binary(mobile),wifi_kind(wifi),default_kind(network))
        for label,value in zip(("AIRPLANE","MOBILE_DATA","WIFI","DEFAULT_NETWORK"),kinds):
            emit("READBACK_"+label,value)
        return exact_offline_state(air,mobile,wifi,network)

    def configure_offline(self):
        self.preapp_owner()
        for label,args in (
            ("CONFIG_AIRPLANE",("cmd","connectivity","airplane-mode","enable")),
            ("CONFIG_WIFI",("svc","wifi","disable")),
            ("CONFIG_DATA",("svc","data","disable")),
            ("CONFIG_GLOBAL_MOBILE_DATA",("settings","put","global","mobile_data","0"))):
            self.preapp_owner()
            self.preapp_shell(label,*args)
            emit(label)
        # Same current shared45s, strict malformed stop, two stable samples.
        deadline=time.monotonic()+45
        prior=None
        while True:
            check(time.monotonic()<deadline)
            stable=self.offline_sample(deadline,"2000")
            observed=time.monotonic();check(observed<deadline)
            if stable:
                if prior is not None and observed-prior>=.5:
                    emit("OFFLINE_STABLE","TWO");return
                prior=observed
            else:prior=None
            check(time.monotonic()+.5<deadline)
            time.sleep(.5)

    def exact_prop(self,key,value,deadline=None):
        check(key in ("ro.build.version.sdk","ro.product.model","ro.hardware","ro.build.fingerprint",
                      "ro.build.type","ro.debuggable","ro.secure"))
        check(scalar(self.preapp_shell("PRODUCT_PROPERTY","getprop",key,deadline=deadline,cap=4096),(value,))==value)

    def absence(self,label,deadline,uid):
        for suffix in ("",".test",".debug",".debug.test",".next",".next.test",".next.debug",".next.debug.test"):
            check(self.offline_sample(deadline,uid))
            timeout=min(15,deadline-time.monotonic());check(timeout>0)
            result=bounded_run(["adb","-s",self.serial,"shell","pm","list","packages","-u","--user","0",self.pkg+suffix],
                               timeout=timeout,stdout_cap=65536,stderr_cap=65536)
            check(result.returncode==0 and result.stdout==b"" and result.stderr==b"")
            emit("ABSENCE_OUTCOME","EMPTY")
            check(self.offline_sample(deadline,uid))
        emit(label+"_ABSENCE","8/8")

    def full_witness(self,label,uid):
        stage(label)
        deadline=time.monotonic()+45
        self.preapp_owner(deadline,uid)
        self.exact_prop("ro.build.fingerprint",FP,deadline)
        self.exact_prop("ro.build.version.sdk","34",deadline)
        check(self.offline_sample(deadline,uid))
        self.absence(label,deadline,uid)
        check(self.offline_sample(deadline,uid))
        self.preapp_owner(deadline,uid)
        check(time.monotonic()<deadline)
        emit(label,"USER0_SHELL_OFFLINE_ABSENT")

    def preflight(self):
        stage("SERIAL_API")
        check(self.serial==SERIAL)
        self.preapp_owner()
        self.exact_prop("ro.build.version.sdk","34")
        stage("MODEL_HARDWARE")
        self.exact_prop("ro.product.model","sdk_gphone64_x86_64")
        self.exact_prop("ro.hardware","ranchu")
        stage("FINGERPRINT")
        self.exact_prop("ro.build.fingerprint",FP)
        stage("USERDEBUG")
        self.exact_prop("ro.build.type","userdebug")
        self.exact_prop("ro.debuggable","1")
        self.exact_prop("ro.secure","1")
        stage("GEOMETRY")
        sizes=re.findall(r"(?:Physical|Override) size: (\d+)x(\d+)",self.preapp_shell("GEOMETRY_SIZE","wm","size",cap=4096))
        check(sizes and tuple(map(int,sizes[-1]))==(1080,1920))
        den=re.findall(r"(?:Physical|Override) density: (\d+)",self.preapp_shell("GEOMETRY_DENSITY","wm","density",cap=4096))
        check(den and int(den[-1])==360)
        stage("FONT")
        check(scalar(self.preapp_shell("FONT_SIZE","settings","get","system","font_scale",cap=64),("1.0",))=="1.0")
        stage("INITIAL_OFFLINE")
        self.configure_offline()
        emit("PREFLIGHT")


    def raw(self,*args,timeout=30,cap=CAP,deadline=None,receipt=None):
        if deadline is not None:
            timeout=min(timeout,deadline-time.monotonic());check(timeout>0)
        if receipt is not None:safe_diag(receipt,"START")
        try:
            result=bounded_run(["adb","-s",SERIAL,*args],timeout,cap,min(cap,65536))
        except CleanupHold:
            # Protect the exact already-pending cleanup exception even when
            # the receipt sink itself is interrupted.
            if receipt is not None:sticky_emit("ANCHOR_"+receipt,"CLEANUP_UNCONFIRMED")
            raise
        except Hold:
            if receipt is not None:safe_diag(receipt,"COMMAND_HOLD")
            raise
        if receipt is not None:
            safe_diag(receipt,"NONZERO" if result.returncode!=0 else "STDERR_PRESENT" if result.stderr!=b"" else "ZERO_EMPTY_STDERR")
        check(result.returncode==0 and result.stderr==b"")
        if deadline is not None:check(time.monotonic()<deadline)
        return result.stdout

    def offline(self,deadline=None):
        if deadline is None:deadline=time.monotonic()+30
        check(self.offline_sample(deadline,"2000"))

    def uid_now(self,deadline=None):
        raw=self.raw("shell","pm","list","packages","-U","--user","0",PKG,timeout=15,cap=65536,deadline=deadline)
        lines=framed(raw,65536)
        check(len(lines)==1)
        m=re.fullmatch(r"package:"+re.escape(PKG)+r" uid:([1-9][0-9]{4})",lines[0])
        check(m is not None and 10000<=int(m[1])<20000)
        return int(m[1])

    def owned_app(self,deadline=None):
        self.preapp_owner(deadline,"2000")
        check(self.uid is not None and self.uid_now(deadline)==self.uid)
        self.preapp_owner(deadline,"2000")

    def installed(self,p,code):
        self.owned_app()
        safe_diag("INSTALLED_OWNER_DONE")
        version=p["version"]
        dump=diag_frame("PM_DUMP_FRAME",self.raw("shell","dumpsys","package",PKG,timeout=15,cap=CAP,receipt="PM_DUMP"))
        codes=[s for s in dump if re.match(r"^\s*versionCode\b",s,re.IGNORECASE)]
        names=[s for s in dump if re.match(r"^\s*versionName\b",s,re.IGNORECASE)]
        safe_diag("CODE_COUNT",cardinality(codes));safe_diag("NAME_COUNT",cardinality(names))
        diag_check("VERSION_COUNTS",len(codes)==len(names)==1)
        diag_check("CODE_GRAMMAR",re.fullmatch(r" *versionCode="+str(code)+r"(?: [^\r\n]+)?",codes[0]) is not None)
        diag_check("NAME_GRAMMAR",re.fullmatch(r" *versionName="+re.escape(version),names[0]) is not None)
        flags=[s for s in dump if re.match(r"^\s*flags\b",s,re.IGNORECASE)]
        safe_diag("FLAGS_COUNT",cardinality(flags))
        diag_check("FLAGS_PRESENT",len(flags)>=1)
        # Keep exact original per-row short circuit.
        diag_check("FLAGS_NONDEBUG_GRAMMAR",all(re.fullmatch(r" *flags=\[[A-Z0-9_ ]*\]",s) and re.search(r"\bDEBUGGABLE\b",s) is None for s in flags))
        raw=self.raw("shell","pm","path","--user","0",PKG,timeout=15,cap=65536,receipt="PM_PATH")
        lines=diag_frame("PM_PATH_FRAME",raw,65536);safe_diag("PM_PATH_COUNT",cardinality(lines));diag_check("PM_PATH_ONE",len(lines)==1)
        path_match=re.fullmatch(r"package:(/data/app/[A-Za-z0-9_./~+=-]+/base\.apk)",lines[0])
        diag_check("PM_PATH_GRAMMAR",path_match is not None)
        path=path_match[1]
        diag_check("PM_PATH_COMPONENTS",all(part not in ("",".","..") for part in path[1:].split("/")))
        def stat(label):
            safe_diag(label+"_OWNER","START")
            self.owned_app()
            safe_diag(label+"_OWNER")
            cmd="if [ -L "+path+" ]; then echo OTHER; elif [ -f "+path+" ]; then readlink -f "+path+" && stat -c %s:%u:%g:%a:%Y:%i "+path+"; else echo OTHER; fi"
            lines=diag_frame(label+"_FRAME",self.raw("shell",cmd,timeout=15,cap=4096,receipt=label),4096)
            safe_diag(label+"_COUNT",cardinality(lines))
            diag_check(label+"_ROWS",len(lines)==2 and lines[0]==path)
            m=re.fullmatch(r"([1-9][0-9]*):([0-9]+):([0-9]+):([0-7]+):([0-9]+):([1-9][0-9]*)",lines[1])
            diag_check(label+"_GRAMMAR",m is not None)
            diag_check(label+"_SIZE",int(m[1])==p["signed_bytes"])
            return tuple(m.groups())
        first=stat("FIRST_STAT")
        body=self.raw("exec-out","head","-c",str(p["signed_bytes"]+1),path,
                      timeout=60,cap=p["signed_bytes"],receipt="APK_READ")
        diag_check("APK_BYTE_COUNT",len(body)==p["signed_bytes"])
        diag_check("APK_SHA_MATCH",hashlib.sha256(body).hexdigest()==p["signed_sha256"])
        diag_check("SECOND_STAT_MATCH",stat("SECOND_STAT")==first)
        diag_check("PM_PATH_REPEAT_MATCH",self.raw("shell","pm","path","--user","0",PKG,timeout=15,cap=65536,receipt="PM_PATH_REPEAT")==raw)
        safe_diag("FINAL_OWNER","START")
        self.owned_app()
        emit("INSTALLED_BYTES_UID","EXACT")

    def install(self,apk):
        self.offline()
        self.preapp_owner()
        raw=self.raw("install",str(apk),timeout=90,cap=4096)
        check(raw in (b"Success\n",b"Success\r\n",b"Performing Streamed Install\nSuccess\n",
                      b"Performing Streamed Install\r\nSuccess\r\n"))
        self.offline()
        self.preapp_owner();self.uid=self.uid_now();self.owned_app()
        emit("OLD_INSTALL","SUCCESS")

    def observe(self,p):
        self.preflight()
        self.full_witness("PRE_FIRST","2000")
        self.full_witness("PRE_SECOND","2000")
        phase("OLD_INSTALL")
        self.install(self.work/"old.apk")
        self.installed(p,10)
        emit("TERMINAL","OLD_PUBLIC_INSTALLED_ANCHOR_ONLY_NO_APP_LAUNCH")

def self_test():
    import copy
    def reject(fn):
        try:fn()
        except CleanupHold:raise
        except Hold:return
        raise AssertionError("negative fixture admitted")
    from unittest.mock import patch
    import contextlib,io
    cmd=lambda code:[sys.executable,"-c",code]
    check(bounded_run(cmd("import sys;sys.stdout.buffer.write(sys.stdin.buffer.read())"),input_bytes=b"test",stdout_cap=4).stdout==b"test")
    check(bounded_run(cmd("raise SystemExit(7)")).returncode==7)
    for code,timeout,cap,errcap in (("print('x'*32)",5,8,8),("import sys;sys.stderr.write('x'*32)",5,8,8),("import time;time.sleep(3)",.1,8,8),("import os,time;p=os.fork();os._exit(0) if p else time.sleep(30)",.6,8192,8192),("import os,time;p=os.fork();os._exit(0) if p else None;os.close(1);os.close(2);time.sleep(30)",.6,8192,8192)):
        reject(lambda:bounded_run(cmd(code),timeout=timeout,stdout_cap=cap,stderr_cap=errcap))

    from types import SimpleNamespace
    # Exact bounded_run finalizer/acquisition tests, all host process calls
    # inert fakes. Each acquired resource independently attempted once.
    def command_resource_case(mode,fail_closes=(),acquisition=None,cleanup_failure=None,cleanup_exception=None,gap_error=None):
        trace=[];sticky=CleanupHold("private-synthetic-sticky");ordinary=Hold("private-synthetic-ordinary")
        class Pipe:
            def __init__(self,name,fd):self.name=name;self.fd=fd
            def fileno(self):return self.fd
            def write(self,data):
                trace.append(("write",self.name))
                if mode=="write_hold":raise ordinary
            def close(self):
                trace.append(("close",self.name))
                if self.name in fail_closes:raise OSError("private-synthetic-close")
        out=Pipe("stdout",10);err=Pipe("stderr",11);inp=Pipe("stdin",12)
        class Proc:
            pid=12345
            @property
            def stdout(self):
                trace.append(("acquire","stdout"))
                if acquisition=="stdout":raise OSError("private-synthetic-acquire")
                return out
            @property
            def stderr(self):
                trace.append(("acquire","stderr"))
                if acquisition=="stderr":raise OSError("private-synthetic-acquire")
                return err
            @property
            def stdin(self):
                trace.append(("acquire","stdin"))
                if acquisition=="stdin":raise OSError("private-synthetic-acquire")
                return inp
            def wait(self,timeout):
                trace.append(("wait",));event("cleanup_wait" if any(x[0]=="kill" for x in trace) else "initial_wait");return 0
        class Sel:
            def __init__(self):self.rows={};self.selected=0
            def register(self,stream,events):trace.append(("register",stream.name));self.rows[stream]=events
            def get_map(self):return self.rows
            def select(self,timeout):
                self.selected+=1;trace.append(("select",))
                if self.selected==1:
                    if mode=="ordinary":raise ordinary
                    if mode=="sticky_owned":raise sticky
                event("drain_select" if self.selected>1 else "initial_select")
                return [(SimpleNamespace(fileobj=stream),selectors.EVENT_READ) for stream in self.rows]
            def unregister(self,stream):self.rows.pop(stream)
            def close(self):
                trace.append(("close","selector"))
                if "selector" in fail_closes:raise OSError("private-synthetic-close")
        def event(label):
            trace.append(("event",label))
            if cleanup_failure==label:raise cleanup_exception
        def popen(*args,**kwargs):
            trace.append(("popen",))
            if acquisition=="popen":raise OSError("private-synthetic-acquire")
            return Proc()
        def selector():
            trace.append(("selector",))
            if acquisition=="selector":raise OSError("private-synthetic-acquire")
            return Sel()
        def leader(pid,expected=None):
            trace.append(("leader",))
            if mode=="sticky":raise sticky
            if expected is not None:event("cleanup_leader_before" if not any(x[0]=="kill" for x in trace) else "cleanup_leader_after")
            return 1
        def killpg(pid,sig):
            trace.append(("kill",pid,sig));event("cleanup_kill")
        def read(fd,size):
            event("cleanup_read" if any(x[0]=="kill" for x in trace) else "initial_read");return b""
        def terminal(pid):
            event("cleanup_terminal" if any(x[0]=="kill" for x in trace) else "initial_terminal");return True
        def members(pid,start):
            event("cleanup_members" if any(x[0]=="kill" for x in trace) else "initial_members");return []
        with patch.object(subprocess,"Popen",side_effect=popen),patch.object(selectors,"DefaultSelector",side_effect=selector), \
             patch.dict(globals(),{"leader_witness":leader,"terminal_unreaped":terminal,
                                   "live_session_members":members}),patch.object(os,"killpg",side_effect=killpg),patch.object(os,"read",side_effect=read):
            import dis
            gap_line=next(x.positions.lineno for x in dis.get_instructions(bounded_run) if x.opname=="STORE_FAST" and x.argval=="registrations_complete")
            def trigger(frame,event_name,arg):
                if frame.f_code is bounded_run.__code__ and event_name=="line" and frame.f_lineno==gap_line:
                    trace.append(("gap",));raise gap_error
                return trigger
            previous_trace=sys.gettrace()
            try:
                if gap_error is not None:sys.settrace(trigger)
                try:result=bounded_run(["synthetic"],input_bytes=b"x")
                except CleanupHold as exc:state="STICKY_EXACT" if exc is sticky else "STICKY_CLEANUP" if exc is cleanup_exception or exc is gap_error else "STICKY_NEW"
                except Hold as exc:check(exc is ordinary);state="ORDINARY"
                else:check(result.returncode==0 and result.stdout==result.stderr==b"");state="PASS"
            finally:sys.settrace(previous_trace)
        return trace,state
    for mode in ("sticky","ordinary","normal","write_hold"):
        trace,state=command_resource_case(mode)
        expected="STICKY_EXACT" if mode=="sticky" else "ORDINARY" if mode in ("ordinary","write_hold") else "PASS"
        check(state==expected)
        check([x[1] for x in trace if x[0]=="close"]==
              (["selector","stdout","stderr","stdin"] if mode in ("sticky","write_hold") else ["stdin","selector","stdout","stderr"]))
        for failed in ("selector","stdout","stderr","stdin"):
            trace,state=command_resource_case(mode,(failed,))
            check(state==("STICKY_EXACT" if mode=="sticky" else "STICKY_NEW"))
            closes=[x[1] for x in trace if x[0]=="close"]
            check(len(closes)==4 and set(closes)=={"selector","stdout","stderr","stdin"})
            if mode=="sticky":check(not any(x[0] in ("register","kill","wait") for x in trace))
        trace,state=command_resource_case(mode,("selector","stdout","stderr","stdin"))
        check(state==("STICKY_EXACT" if mode=="sticky" else "STICKY_NEW"))
        check(len([x for x in trace if x[0]=="close"])==4)
    # Actual owned cleanup failure checkpoints: any BaseException at an
    # existing owned operation stops immediately, with independent finalizers.
    checkpoints=("cleanup_leader_before","cleanup_kill","drain_select","cleanup_read",
                 "cleanup_terminal","cleanup_members","cleanup_leader_after","cleanup_wait")
    for mode in ("ordinary","sticky_owned"):
        trace,state=command_resource_case(mode)
        check(state==("ORDINARY" if mode=="ordinary" else "STICKY_EXACT"))
        for label in checkpoints:
            for error in (KeyboardInterrupt(),ValueError("private-synthetic-cleanup"),CleanupHold("private-synthetic-cleanup")):
                for closes in ((),("selector","stdout","stderr")):
                    observed,actual=command_resource_case(mode,closes,cleanup_failure=label,cleanup_exception=error)
                    boundary=trace.index(("event",label))
                    expected=trace[:boundary+1]+[("close",name) for name in ("selector","stdout","stderr")]
                    check(observed==expected)
                    check(actual==("STICKY_EXACT" if mode=="sticky_owned" else
                                   "STICKY_CLEANUP" if isinstance(error,CleanupHold) else "STICKY_NEW"))

    # Exact actual bounded_run uncovered pre-registration instruction gap.
    # No guessed cleanup actions; finalizers close returned handles once.
    for error in (KeyboardInterrupt(),ValueError("private-synthetic-gap"),CleanupHold("private-synthetic-gap")):
        for closes in ((),("selector","stdout","stderr","stdin")):
            trace,state=command_resource_case("normal",closes,gap_error=error)
            check(state==("STICKY_CLEANUP" if isinstance(error,CleanupHold) else "STICKY_NEW"))
            check(trace[-5:]==[("gap",),("close","selector"),("close","stdout"),("close","stderr"),("close","stdin")])
            check(not any(x[0] in ("register","kill","wait") for x in trace))
    try:raise CleanupHold("private-synthetic-caller-context")
    except CleanupHold:
        # A successful invocation's failed finalizer must still be sticky,
        # even when its caller is handling an unrelated CleanupHold.
        trace,state=command_resource_case("normal",("selector",))
        check(state=="STICKY_NEW")
    # Constructor failure has no returned handle. Selector/partial handle
    # acquisition failures close only known acquired resources, no leader,
    # guessed signal or wait; all are sticky uncertainty.
    for failure,names in (("popen",[]),("selector",["stdout","stderr","stdin"]),
                          ("stdout",["stderr","stdin"]),("stderr",["stdout","stdin"]),
                          ("stdin",["stdout","stderr"])):
        for fail_closes in ((),tuple(names)):
            trace,state=command_resource_case("normal",fail_closes,failure)
            check(state=="STICKY_NEW" and [x[1] for x in trace if x[0]=="close"]==names)
            check(not any(x[0] in ("leader","register","kill","wait") for x in trace))


    # Actual exact installed() callable compares original read order and
    # stops at every failed predicate. No device, APK or external request.
    payload=b"synthetic-old-apk"
    path="/data/app/synthetic/base.apk"
    profile={"version":"1.4.4","signed_bytes":len(payload),"signed_sha256":hashlib.sha256(payload).hexdigest()}
    for mode in ("ok","debug","duplicate_version","wrong_name","missing_flags","multiple_paths","wrong_path","stat_shape","digest","stat_drift","read_sticky","bad_frame","repeat_path"):
        dev=Device(Path("/fixture"));trace=[];stats=[0];paths=[0];err=CleanupHold("private synthetic")
        dev.owned_app=lambda *a:trace.append(("owner",))
        def raw(*args,**kw):
            trace.append(args)
            if args==("shell","dumpsys","package",PKG):
                if mode=="bad_frame":return b"bad\r"
                return (b"  versionCode=10 minSdk=24 targetSdk=34\n  versionName="+(b"1.0" if mode=="wrong_name" else b"1.4.4")+b"\n"
                        +(b"" if mode=="missing_flags" else b"  flags=["+(b"DEBUGGABLE" if mode=="debug" else b" HAS_CODE ")+b"]\n")
                        +(b"  versionCode=10\n" if mode=="duplicate_version" else b""))
            if args==("shell","pm","path","--user","0",PKG):
                paths[0]+=1
                return ("package:"+(path if mode!="wrong_path" and not(mode=="repeat_path" and paths[0]>1) else "/data/app/other/base.apk/..")+"\n"+("package:"+path+"\n" if mode=="multiple_paths" else "")).encode()
            if args[0:2]==("exec-out","head"):
                check(args==("exec-out","head","-c",str(len(payload)+1),path))
                if mode=="read_sticky":raise err
                return b"X"*len(payload) if mode=="digest" else payload
            check(len(args)==2 and args[0]=="shell" and args[1].startswith("if [ -L "+path+" ]") and "stat -c %s:%u:%g:%a:%Y:%i "+path in args[1])
            stats[0]+=1
            if mode=="stat_shape":return b"OTHER\n"
            return (path+"\n"+str(len(payload))+":1000:1000:644:1:"+str(2 if mode=="stat_drift" and stats[0]>1 else 1)+"\n").encode()
        dev.raw=raw
        with contextlib.redirect_stdout(io.StringIO()) as output:
            try:dev.installed(profile,10)
            except CleanupHold as exc:check(mode=="read_sticky" and exc is err)
            except Hold:check(mode not in ("ok","read_sticky"))
            else:check(mode=="ok")
        reads=[x for x in trace if x[:2]==("exec-out","head")]
        check(len(reads)==(1 if mode in ("ok","digest","stat_drift","read_sticky","repeat_path") else 0))
        if mode in ("digest","read_sticky"):check(trace[-1]==reads[0] and stats[0]==1)
        check(("INSTALLED_BYTES_UID=EXACT" in output.getvalue())==(mode=="ok"))
        check("synthetic" not in output.getvalue())
    # Diagnostic output failures do not change predicate success/failure or
    # the original sticky object. No real pipe, network or command.
    for result in (True,False):
        with patch.dict(globals(),{"emit":lambda *a:(_ for _ in ()).throw(OSError("private synthetic"))}):
            try:diag_check("FIXED",result)
            except Hold:check(not result)
            else:check(result)
    for err in (Hold("synthetic"),CleanupHold("synthetic")):
        dev=Device(Path("/fixture"))
        with patch.dict(globals(),{"bounded_run":lambda *a:(_ for _ in ()).throw(err),"emit":lambda *a:(_ for _ in ()).throw(OSError("private synthetic"))}):
            try:dev.raw("synthetic",receipt="FIXED")
            except BaseException as exc:check(exc is err)
            else:raise AssertionError("original failure lost")
    for result in (b"Success\n",b"Performing Streamed Install\nSuccess\n",b"Success\nError\n",b""):
        dev=Device(Path("/fixture"));trace=[]
        dev.offline=lambda *a:trace.append(("offline",))
        dev.owned_app=lambda *a:trace.append(("owner",))
        dev.preapp_owner=lambda *a:trace.append(("shell_owner",))
        dev.uid_now=lambda *a:10001
        dev.raw=lambda *args,**kw:trace.append(args) or result
        with contextlib.redirect_stdout(io.StringIO()):
            try:dev.install(Path("/fixture/apk"))
            except Hold:check(result not in (b"Success\n",b"Performing Streamed Install\nSuccess\n"))
            else:check(result in (b"Success\n",b"Performing Streamed Install\nSuccess\n"))
        check([x for x in trace if x[0]=="install"]==[("install","/fixture/apk")])
    # Fixed anonymous old publication identity, no actual HTTP request.
    asset={"id":OLD_ASSET,"name":OLD_NAME,"size":OLD_BYTES,"state":"uploaded","digest":"sha256:"+OLD_SHA}
    release={"id":OLD_RELEASE,"tag_name":OLD_TAG,"target_commitish":OLD["target_commitish"],"draft":False,"prerelease":False,"published_at":"synthetic","assets":[asset]}
    ref={"ref":"refs/tags/"+OLD_TAG,"object":{"type":"commit","sha":OLD_SOURCE}}
    expected=["git/ref/tags/"+OLD_TAG,"releases/"+str(OLD_RELEASE),"releases/assets/"+str(OLD_ASSET),"releases/latest"]
    for fail in range(5):
        trace=[]
        def fake(path):
            i=len(trace);trace.append(path)
            if i==fail:raise Hold()
            return [ref,release,asset,release][i]
        with patch.dict(globals(),{"public_json":fake}),contextlib.redirect_stdout(io.StringIO()):
            try:verify_public()
            except Hold:check(fail<4)
            else:check(fail==4)
        check(trace==expected[:min(fail+1,4)])
    # Actual redirect entry accepts exactly one HTTPS original old API 302;
    # no response body is read, rejected redirects never issue a follow-up.
    from email.message import Message
    import io
    class Unread(io.BytesIO):
        def read(self,*a):raise AssertionError("redirect body read")
    class Follow:
        def __init__(self):self.calls=[]
        def open(self,req,timeout):self.calls.append(req);return "synthetic-response"
    url=API+"releases/assets/"+str(OLD_ASSET)
    for status,location,admit in ((302,"https://release-assets.githubusercontent.com/fixture",True),
        (301,"https://release-assets.githubusercontent.com/fixture",False),(307,"https://release-assets.githubusercontent.com/fixture",False),
        (302,"https://foreign.synthetic/fixture",False),(302,"http://objects.githubusercontent.com/fixture",False),
        (302,"https://[malformed",False),(302,"https://objects.githubusercontent.com:444/fixture",False)):
        handler=OldAssetRedirect();parent=Follow();handler.add_parent(parent)
        req=urllib.request.Request(url,method="GET");req.timeout=30
        fp=Unread(b"synthetic");headers=Message();headers["Location"]=location
        try:r=handler.http_error_302(req,fp,status,"synthetic",headers)
        except Hold:check(not admit)
        else:check(admit and r=="synthetic-response")
        check(fp.closed and len(parent.calls)==int(admit))
        if admit:check(parent.calls[0].get_method()=="GET" and not parent.calls[0].has_header("Authorization"))
    # Public response error handling closes unread, once; a failed close
    # remains sticky and does not authorize a follow-up request.
    for status in (403,429,500):
        fp=Unread(b"synthetic");headers=Message()
        exc=urllib.error.HTTPError(url,status,"synthetic sentinel",headers,fp)
        class Denied:
            def open(self,*a,**k):raise exc
        with patch.object(urllib.request,"build_opener",lambda *a:Denied()),contextlib.redirect_stdout(io.StringIO()) as out:
            reject(lambda:public_request("releases/"+str(OLD_RELEASE)))
        check(fp.closed and "sentinel" not in out.getvalue())
    class BadClose:
        def close(self):raise OSError("synthetic close sentinel")
    old_uncertain=list(_response_uncertain)
    failed=BadClose();handler=OldAssetRedirect();parent=Follow();handler.add_parent(parent)
    req=urllib.request.Request(url,method="GET");req.timeout=30
    headers=Message();headers["Location"]="https://release-assets.githubusercontent.com/fixture"
    try:handler.http_error_302(req,failed,302,"synthetic",headers)
    except CleanupHold:check(_response_uncertain[-1] is failed and not parent.calls)
    else:raise AssertionError("unconfirmed close admitted")
    _response_uncertain[:]=old_uncertain

    # Normal optional receipts must not consume real cancellation or
    # unexpected runtime faults. Pending CleanupHold still keeps exact identity.
    for fault in (KeyboardInterrupt(),RuntimeError("synthetic unexpected")):
        with patch.dict(globals(),{"emit":lambda *a:(_ for _ in ()).throw(fault)}):
            try:safe_diag("FIXED")
            except BaseException as exc:check(exc is fault)
            else:raise AssertionError("unexpected output failure swallowed")
        dev=Device(Path("/fixture"));sticky=CleanupHold("synthetic sticky");calls=[]
        def fail_after_start(*a):
            calls.append("emit")
            if len(calls)>1:raise fault
        with patch.dict(globals(),{"bounded_run":lambda *a:(_ for _ in ()).throw(sticky),"emit":fail_after_start}):
            try:dev.raw("synthetic",receipt="FIXED")
            except BaseException as exc:check(exc is sticky)
            else:raise AssertionError("pending cleanup exception replaced")
        check(calls==["emit","emit"])

    # Exact outer handler terminal semantics, actual child faults and closed
    # stdout. Required terminal receipt failure cannot masquerade as exit2.
    import marshal,base64
    functions=(emit,sticky_emit,safe_diag,run_main)
    definitions=[(fn.__name__,base64.b64encode(marshal.dumps(fn.__code__)).decode("ascii")) for fn in functions]
    child="""import os,sys,base64,marshal,types,json
class Hold(Exception):pass
class CleanupHold(Hold):pass
class TransportCleanupHold(Hold):pass
class OfflineMalformed(Exception):pass
PHASE='TEST'
_response_uncertain=[]
for name,code in __DEFINITIONS__:
    globals()[name]=types.FunctionType(marshal.loads(base64.b64decode(code)),globals(),name)
mode=sys.argv[1]
def main():
    if mode=='normal':return
    if mode in ('ordinary','ordinary_closed'):raise Hold()
    if mode=='offline':raise OfflineMalformed()
    if mode=='decode':raise UnicodeDecodeError('utf8',b'\\xff',0,1,'synthetic')
    if mode=='json':raise json.JSONDecodeError('synthetic','x',0)
    if mode=='transport':raise TransportCleanupHold()
    if mode=='unexpected':raise KeyboardInterrupt()
    if mode=='runtime':raise RuntimeError('synthetic secret')
    if mode in ('optional_cancel','optional_runtime'):safe_diag('FIXED');return
    if mode=='pending_normal':_response_uncertain.append(None);return
    if mode=='pending_ordinary':_response_uncertain.append(None);raise Hold()
    raise CleanupHold()
if mode=='broken':
    def print(*args,**kw):raise OSError('private synthetic output')
elif mode in ('closed','ordinary_closed'):
    os.close(1)
elif mode in ('optional_cancel','optional_runtime'):
    old_print=print
    def print(*args,**kw):
        if any('ANCHOR_FIXED' in str(a) for a in args):
            if mode=='optional_cancel':raise KeyboardInterrupt()
            raise RuntimeError('synthetic optional secret')
        return old_print(*args,**kw)
sys.exit(run_main())
""".replace("__DEFINITIONS__",repr(definitions))
    known=b"QA_INVENTORY_OLD_ANCHOR_HOLD=TEST\n"
    sticky=b"QA_INVENTORY_OLD_ANCHOR_HOLD=CLEANUP_UNCONFIRMED\n"
    unexpected=b"QA_INVENTORY_OLD_ANCHOR_HOLD=UNEXPECTED_TERMINAL_UNCONFIRMED\n"
    for mode,rc,out in (
        ("normal",0,b""),("ordinary",2,known),("offline",2,known),("decode",2,known),("json",2,known),
        ("sticky",3,sticky),("transport",3,sticky),("pending_normal",3,sticky),("pending_ordinary",3,sticky),
        ("unexpected",3,unexpected),("runtime",3,unexpected),("optional_cancel",3,unexpected),("optional_runtime",3,unexpected),
        ("broken",3,b""),("closed",3,b""),("ordinary_closed",3,b"")):
        response=bounded_run([sys.executable,"-c",child,mode],timeout=10,stdout_cap=4096,stderr_cap=4096)
        check(response.returncode==rc and response.stdout==out and response.stderr==b"")
    emit("SOURCE_SELF_TEST")

def main():
    check(all(k not in os.environ for k in ("QA_READ_TOKEN","GH_TOKEN","GITHUB_TOKEN")))
    if sys.argv[1:]==["self-test"]:self_test();return
    check(len(sys.argv) in (3,5))
    action,root_arg=sys.argv[1:3]
    check(action in ("fetch","observe"))
    check(sys.argv[3:]==([] if action=="fetch" else ["--serial",SERIAL]))
    check(os.environ.get("GITHUB_ACTIONS")=="true" and os.environ.get("GITHUB_REPOSITORY")==REPO
          and os.environ.get("GITHUB_RUN_ATTEMPT")=="1" and os.environ.get("GITHUB_EVENT_NAME")=="push"
          and os.environ.get("RUNNER_ENVIRONMENT")=="github-hosted" and os.environ.get("RUNNER_OS")=="Linux"
          and os.environ.get("RUNNER_ARCH")=="X64" and os.getuid()!=0
          and os.environ.get("GITHUB_REF")=="refs/heads/qa/inventory-original-old-installed-anchor-diagnostic-20261231-v2")
    root=Path(root_arg)
    check(root.is_absolute() and root.resolve(strict=True)==root and root.is_dir() and not root.is_symlink()
          and root.name.startswith("inventory-original-upgrade-10-") and root.parent==Path(os.environ["RUNNER_TEMP"]))
    dev=Device(root);dev.root_owned()
    if action=="fetch":
        phase("PUBLIC_OLD");fetch_old(root/"old.apk");dev.root_owned();return
    sdk=Path(os.environ["ANDROID_SDK_ROOT"])
    check(sdk.is_absolute() and sdk.resolve(strict=True)==sdk and sdk.is_dir())
    import shutil
    adb=sdk/"platform-tools/adb"
    for tool in (adb,sdk/"build-tools/34.0.0/apksigner",sdk/"build-tools/34.0.0/aapt"):
        check(tool.is_file() and not tool.is_symlink() and tool.resolve(strict=True)==tool and os.access(tool,os.X_OK))
    check(shutil.which("adb")==str(adb))
    file=root/"old.apk"
    check(file.is_file() and not file.is_symlink() and file.resolve(strict=True)==file)
    identity(file,OLD,"old")
    dev.observe(OLD)

def run_main():
    try:
        try:main()
        except (CleanupHold,TransportCleanupHold):raise
        except (Hold,OfflineMalformed,UnicodeDecodeError,json.JSONDecodeError):
            # Only explicit known ordinary gate/parser outcomes can admit
            # host cleanup. The enclosing operations have already unwound;
            # response/command cleanup uncertainty is never ordinary.
            if _response_uncertain:raise CleanupHold() from None
            # The terminal HOLD receipt is mandatory, not an optional
            # stage. If it cannot be delivered, preserve unknown terminal3.
            emit("HOLD",PHASE)
            return 2
        else:
            if _response_uncertain:raise CleanupHold() from None
            return 0
    except (CleanupHold,TransportCleanupHold):
        try:sticky_emit("HOLD","CLEANUP_UNCONFIRMED")
        finally:os._exit(3)
    except BaseException:
        try:sticky_emit("HOLD","UNEXPECTED_TERMINAL_UNCONFIRMED")
        finally:os._exit(3)

if __name__=="__main__":
    def unraisable(_):
        _response_uncertain.append(None)
        sticky_emit("FINALIZER","HOLD")
    sys.unraisablehook=unraisable
    sys.exit(run_main())
