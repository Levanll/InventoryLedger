#!/usr/bin/env python3
"""Separate original-signed ordinary-shell representative UI-only continuity; no app-private data."""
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


# Only the two exact public anonymous metadata requests receive bounded
# categorical HTTPError diagnostics. No additional network request, raw
# header/body, exact count/time/IP, or authorization input/output.
PUBLIC_HTTP_STAGES=("ANON_PUBLIC_RELEASE","ANON_PUBLIC_ASSET_METADATA")


def public_rate_header(headers,name):
    try:
        values=headers.get_all(name)
        if values is None:return "ABSENT"
        if type(values) is not list or len(values)!=1:return "INVALID_OR_MULTIPLE"
        value=values[0]
        if type(value) is not str or not 1<=len(value)<=64 or not value.strip(" ") or any(not 32<=ord(c)<=126 for c in value):
            return "INVALID_OR_MULTIPLE"
        if name in ("X-RateLimit-Limit","X-RateLimit-Remaining","X-RateLimit-Reset"):
            if re.fullmatch(r"0|[1-9][0-9]{0,15}",value) is None:return "INVALID_OR_MULTIPLE"
            if name=="X-RateLimit-Remaining":return "ZERO" if value=="0" else "NONZERO"
        # Presence only for other bounded canonical headers. Never infer a
        # rate-limit cause or restart time from this classification.
        return "PRESENT"
    except Exception:
        return "INVALID_OR_MULTIPLE"


def draft_http_error(exc):
    # Same prior HTTP status vocabulary; public header data never changes
    # this HOLD or authorizes another request. Close exact response unread.
    try:
        status="HTTP_"+str(exc.code) if exc.code in (400,401,403,404,409,422,429,500,502,503,504) else "HTTP_OTHER"
        if FETCH_STAGE in PUBLIC_HTTP_STAGES:
            for label,name in (("LIMIT","X-RateLimit-Limit"),
                               ("REMAINING","X-RateLimit-Remaining"),
                               ("RESET","X-RateLimit-Reset"),
                               ("RETRY_AFTER","Retry-After")):
                print("QA_SIGNED_ESSENTIAL_PUBLIC_HTTP_"+label+"="+public_rate_header(exc.headers,name),flush=True)
        return status
    finally:
        close_http_response(exc)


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
        except TransportCleanupHold:
            raise
        except urllib.error.HTTPError as exc:
            # A forbidden Location may create a stdlib HTTPError wrapping the
            # exact old fp before callback. Close that wrapper, so its closer
            # cannot attempt the same rejected response again on destruction.
            if exc.fp is fp:
                close_http_response(exc)
            elif not getattr(fp,"closed",False):
                close_http_response(fp)
            raise
        except BaseException:
            if not getattr(fp,"closed",False):close_http_response(fp)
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
            close_http_response(fp)
            raise Hold() from None
        # Never propagate the API credential across the signed asset redirect.
        return urllib.request.Request(newurl, headers={"Accept": "application/octet-stream"})


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def http_error_302(self,req,fp,code,msg,headers):
        # Reject every redirect at the entry, not after urllib parses Location.
        # Never read the body or inspect/resolve the untrusted destination.
        close_http_response(fp)
        raise Hold()

    http_error_301=http_error_303=http_error_307=http_error_308=http_error_302

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        # Also fail closed if directly called outside the entry override.
        close_http_response(fp)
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
        code=exc.code;close_http_response(exc)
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
    fetch_stage("ANON_PUBLIC_RELEASE")
    old=json_api(REPO,"releases/"+str(p["old"]["release_id"]),"")
    print("QA_SIGNED_ESSENTIAL_PUBLIC_RELEASE_JSON=PASS",flush=True)
    fetch_stage("ANON_PUBLIC_ASSET_METADATA")
    asset=json_api(REPO,"releases/assets/"+str(p["old"]["asset_id"]),"")
    check(old["id"]==p["old"]["release_id"] and old["tag_name"]=="v1.4.4"
          and old["draft"] is False and len(old["assets"])==1
          and asset["id"]==p["old"]["asset_id"] and asset["name"]==p["old"]["asset_name"]
          and asset["size"]==p["old"]["signed_bytes"]
          and asset["digest"]=="sha256:"+p["old"]["signed_sha256"] and asset["state"]=="uploaded"
          and all(old["assets"][0].get(k)==asset[k] for k in ("id","name","size","digest","state")))
    print("QA_SIGNED_ESSENTIAL_PUBLIC_PAIR_IDENTITY=PASS",flush=True)
    for path in ("releases/"+str(p["new"]["release_id"]),
                 "releases/assets/"+str(p["new"]["asset_id"]),"releases/tags/v1.4.5"):
        fetch_stage("ANON_PRIVATE_METADATA")
        try: json_api(REPO,path,"")
        except urllib.error.HTTPError as exc:
            code=exc.code;close_http_response(exc)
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
        code=exc.code;close_http_response(exc);check(code==404)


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



SERIAL="emulator-5562"
FP="google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys"
COMPONENT=PKG+"/.MainActivity"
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
    print("QA_INVENTORY_UI_ONLY_"+kind+"="+value,flush=True)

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



def installer_session_receipt(raw):
    # AOSP android-14.0.0_r1 PackageInstallerService.ParentChildSessionMap.dump
    # prints Active/Finalized/Historical/Legacy at one exact indentation.
    # Legacy is followed by optional SilentUpdatePolicy and mandatory
    # GentleUpdateHelper same-level headers. Refuse any unknown actual layout.
    # Never emit raw session rows or claim absence of all transient activity.
    # Exact conventional framing and global reservation of malformed,
    # duplicate or split headings. Same canonical ordered history hash.
    check(reserved_lines(raw,"orphanedinstallsessions")==[])
    lines=raw.split("\r\n") if "\r" in raw else raw.split("\n")
    if lines and lines[-1]=="":lines.pop()
    check(not any(re.search(r"(?i)\borphaned install sessions\s*:",line) for line in lines))
    headers=("Active install sessions:","Finalized install sessions:",
             "Historical install sessions:","Legacy install sessions:")
    def header_rows(header):
        found=[i for i,line in enumerate(lines) if line.strip().startswith(header)]
        key=re.sub(r"[^a-z0-9]","",header.casefold())
        check(reserved_lines(raw,key)==[header]*len(found))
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



CAP=256*1024
HEADERS={
    "windows":"WINDOW MANAGER WINDOWS (dumpsys window windows)",
    "displays":"WINDOW MANAGER DISPLAY CONTENTS (dumpsys window displays)",
}
FOCUS_PKG_PATTERN=r"[A-Za-z][A-Za-z0-9_]*(?:[.][A-Za-z][A-Za-z0-9_]*)*"
FOCUS_CLS_PATTERN=r"[.]?[A-Za-z_][A-Za-z0-9_$]*(?:[.][A-Za-z_][A-Za-z0-9_$]*)*"
FOCUS=re.compile(r"  mCurrentFocus=Window\{[0-9a-f]{1,8} u0 "+FOCUS_PKG_PATTERN+"/"+FOCUS_CLS_PATTERN+r"\}")
# Reserved markers are collected before canonical grammar validation.
# A contradictory/malformed section or display header must not vanish as
# "ordinary body text". A body line merely mentioning mDisplayId without
# the reserved Display header is not a display marker.
FOCUS_KEY=re.compile(r"\bmCurrentFocus\b",re.IGNORECASE)
TOP_KEY=re.compile(r"\bmTopFocusedDisplayId\b",re.IGNORECASE)
# Recognize reserved ASCII tokens independently of the delimiter.
# A damaged/foreign line cannot escape just by changing punctuation, case,
# or position. Canonical acceptance below remains the exact AOSP spelling.
ASCII_I=re.IGNORECASE|re.ASCII
BANNER_KEY=re.compile(
    r"(?<![A-Za-z0-9])WINDOW[^A-Za-z0-9]*MANAGER(?![A-Za-z0-9])"
    r"|(?<![A-Za-z0-9])DUMPSYS[^A-Za-z0-9]*WINDOW(?![A-Za-z0-9])",ASCII_I)
DISPLAY_START=re.compile(r"^Display(?![A-Za-z0-9])",ASCII_I)
DISPLAY_ID_TOKEN=re.compile(r"(?<![A-Za-z0-9])mDisplayId(?![A-Za-z0-9])",ASCII_I)
DISPLAY_NEAR=re.compile(r"(?<![A-Za-z0-9])Display[^A-Za-z0-9]*mDisplayId(?![A-Za-z0-9])",ASCII_I)
DISPLAY_COLON=re.compile(r"^Display[^A-Za-z0-9]*:",ASCII_I)
DISPLAY_HEADER=re.compile(r"  Display: mDisplayId=0(?: \(organized\))?")

def reserved_display(line):
    # Line-start Display word plus mDisplayId token anywhere in that line,
    # or embedded near marker (including missing delimiter), or Display
    # colon heading. Ordinary body mDisplayId without Display marker is
    # not converted into a scope record.
    left=line.lstrip()
    return bool(DISPLAY_COLON.search(left) or DISPLAY_NEAR.search(line) or
                DISPLAY_START.search(left) and DISPLAY_ID_TOKEN.search(left))

def count(values):
    return "ZERO" if not values else "ONE" if len(values)==1 else "MULTIPLE"

def parse(mode,raw):
    check(mode in HEADERS)
    if type(raw) is not bytes or not 0<len(raw)<=CAP:return ("BAD_ENCODING","UNKNOWN","UNKNOWN","MALFORMED")
    if raw.endswith(b"\r\n"):
        stripped=raw.replace(b"\r\n",b"")
        if b"\r" in stripped or b"\n" in stripped:return ("BAD_ENCODING","UNKNOWN","UNKNOWN","MALFORMED")
        raw=raw.replace(b"\r\n",b"\n")
    elif not raw.endswith(b"\n") or b"\r" in raw:
        return ("BAD_ENCODING","UNKNOWN","UNKNOWN","MALFORMED")
    try:decoded=raw.decode("utf-8")
    except UnicodeDecodeError:return ("BAD_ENCODING","UNKNOWN","UNKNOWN","MALFORMED")
    if any(ord(x)<32 and x not in "\n\t" or 127<=ord(x)<=159 or x in "\u2028\u2029" for x in decoded):
        return ("BAD_ENCODING","UNKNOWN","UNKNOWN","MALFORMED")
    lines=decoded[:-1].split("\n")
    focus=[(i,x) for i,x in enumerate(lines) if FOCUS_KEY.search(x)]
    top=[(i,x) for i,x in enumerate(lines) if TOP_KEY.search(x)]
    displays=[(i,x) for i,x in enumerate(lines) if reserved_display(x)]
    banners=[(i,x) for i,x in enumerate(lines) if BANNER_KEY.search(x)]
    if banners!=[(0,HEADERS[mode])]:
        return ("WRONG_SECTION",count(displays),count(focus),"MALFORMED")
    if mode=="windows":
        # WMS windows subsection gives top-focused display ID, not actual
        # DisplayContent.mCurrentFocus. Require exact default display witness.
        scope="DEFAULT_TOP" if not displays and [x for _,x in top]==["  mTopFocusedDisplayId=0"] else "WRONG_DISPLAY_SCOPE"
    else:
        # Only sole default display; no selection from multiple/unknown displays.
        scope="SOLE_DEFAULT" if not top and len(displays)==1 and DISPLAY_HEADER.fullmatch(displays[0][1]) else "WRONG_DISPLAY_SCOPE"
    if not focus:state="ABSENT"
    elif len(focus)>1:state="DUPLICATE"
    elif mode=="displays" and (scope!="SOLE_DEFAULT" or focus[0][0]<=displays[0][0]):state="MALFORMED"
    elif focus[0][1]=="  mCurrentFocus=null":state="NULL"
    elif FOCUS.fullmatch(focus[0][1]):state="UNIQUE_COMPONENT"
    else:state="MALFORMED"
    return (scope,count(displays),count(focus),state)

def accepted(mode,result):
    # Location qualification only, no permission or actual product focus claim.
    # A literal null display focus yields informative HOLD, not authority.
    if mode not in HEADERS:return False
    return result==(("DEFAULT_TOP","ZERO","ZERO","ABSENT") if mode=="windows" else
                    ("SOLE_DEFAULT","ONE","ONE","UNIQUE_COMPONENT"))



MAX_UI=256*1024
MAX_NODES=1500
DUMP_PREFIX=b"<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>"
DUMP_SUFFIX=(b"UI hierchary dumped to: /dev/tty\n",b"UI hierchary dumped to: /dev/tty\r\n")
FLAGS=("enabled","selected","clickable","focusable","long-clickable","checkable","scrollable","focused")
ACTIONS=FLAGS[2:]
NAME_HINT="e.g. Milk"
PLUS="Add stock: "+ACTIVE
COUNT_PREFIX="Count physical stock: "
SIZE=(1080,1920)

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

def window_identity(raw,top):
    lines=framed(raw)
    key="topResumedActivity" if top else "mCurrentFocus"
    if not top:check(accepted("displays",parse("displays",raw)))
    found=[s for s in lines if re.search(r"\b"+key+r"\b",s,re.IGNORECASE)]
    check(len(found)==1)
    # Same canonical AOSP sole record, but reserve semantic variants before
    # accepting it: punctuation/spacing/case, added suffixes, partial or split
    # markers cannot coexist as invisible conflicting owner witnesses.
    normalized_key=key.casefold()
    decoded="\n".join(lines)+"\n"
    reserved=reserved_lines(decoded,normalized_key)
    compact=[re.sub(r"[^a-z0-9]","",s.casefold()) for s in lines]
    compact_matches=[s for s,x in zip(lines,compact) if normalized_key in x]
    check(reserved==[found[0].strip(" \t")] and compact_matches==found)
    # Reserve embedded fragments too. A clearly marker-specific stem with
    # no full marker is malformed. Also reject any full marker assembled
    # across line boundaries from an embedded suffix, even short splits.
    # Next-nonempty indices and finite key length bound the scan.
    stem="topresumed" if top else "mcurrentfoc"
    check(not any(stem in x and normalized_key not in x for x in compact))
    next_nonempty=[len(compact)]*(len(compact)+1)
    for i in range(len(compact)-1,-1,-1):
        next_nonempty[i]=i if compact[i] else next_nonempty[i+1]
    for i,line in enumerate(compact):
        for length in range(1,len(normalized_key)):
            if not line.endswith(normalized_key[:length]):continue
            remainder=normalized_key[length:];j=next_nonempty[i+1]
            while j<len(compact):
                part=compact[j]
                if part.startswith(remainder):raise Hold()
                if not remainder.startswith(part):break
                remainder=remainder[len(part):]
                j=next_nonempty[j+1]
    component=r"("+re.escape(PKG)+r"/(?:\.MainActivity|"+re.escape(PKG)+r"\.MainActivity))"
    if top:
        pattern=r" *topResumedActivity=ActivityRecord\{([0-9a-f]{1,8}) u0 "+component+r" t([0-9]{1,10})\}"
    else:pattern=r"  mCurrentFocus=Window\{([0-9a-f]{1,8}) u0 "+component+r"\}"
    m=re.fullmatch(pattern,found[0]);check(m is not None)
    # Exact hashes/task stay internal; no ID or raw text output.
    return (m[1],m[3]) if top else (m[1],)

def dump_envelope(raw):
    # Same official Android14 DumpCommand envelope as prior ordinary-shell
    # Stove witness. Cross-project source proof only; no fallback/temp file.
    check(type(raw) is bytes and 0<len(raw)<=MAX_UI)
    matches=[s for s in DUMP_SUFFIX if raw.endswith(s)]
    check(len(matches)==1)
    doc=raw[:-len(matches[0])]
    check(doc.startswith(DUMP_PREFIX+b"<hierarchy ") and doc.endswith(b"</hierarchy>")
          and doc.count(b"<hierarchy")==doc.count(b"</hierarchy>")==1
          and b"<!" not in doc and b"<?" not in doc[len(DUMP_PREFIX):])
    root=ET.fromstring(doc)
    check(root.tag=="hierarchy" and root.get("rotation")=="0"
          and 0<len(list(root.iter("node")))<=MAX_NODES
          and all(n.tag in ("hierarchy","node") for n in root.iter()))
    return root

def rect(node):
    m=re.fullmatch(r"\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]",node.get("bounds",""))
    if not m:return None
    a,b,c,d=map(int,m.groups())
    return (a,b,c,d) if 0<=a<c<=SIZE[0] and 0<=b<d<=SIZE[1] else None

def encloses(a,b):
    return a is not None and b is not None and a[0]<=b[0]<b[2]<=a[2] and a[1]<=b[1]<b[3]<=a[3]

def exact_label(node,value):
    a,b=node.get("text",""),node.get("content-desc","")
    return (a==value and b in ("",value)) or (b==value and a in ("",value))

class View:
    def __init__(self,root,window):
        self.root=root;self.window=window
        self.nodes=list(root.iter("node"))
        check(0<len(self.nodes)<=MAX_NODES and all(all(n.get(k) in ("true","false") for k in FLAGS) for n in self.nodes))
        self.parents={child:parent for parent in root.iter() for child in parent}
        content=[n for n in self.nodes if n.get("package")==PKG and n.get("resource-id")=="android:id/content"
                 and n.get("class")=="android.widget.FrameLayout" and rect(n) is not None]
        check(len(content)==1);self.content=content[0]
        check(self.owned(self.content))

    def chain(self,n):
        result=[n]
        while n in self.parents:
            n=self.parents[n];result.append(n)
        return result

    def owned(self,n):
        if n is None:return False
        chain=self.chain(n)
        if self.content not in chain or chain[-1] is not self.root:return False
        child=None
        for p in chain[:-1]:
            b=rect(p)
            if p.tag!="node" or p.get("package")!=PKG or b is None:return False
            if child is not None and not encloses(b,child):return False
            child=b
        return True

    def signature(self,n):
        check(self.owned(n))
        path=[]
        while n in self.parents:
            p=self.parents[n]
            path.append((list(p).index(n),n.get("package"),n.get("class"),n.get("resource-id","")))
            n=p
        return tuple(reversed(path))

    def pin(self,n):
        return (self.signature(n),rect(n),tuple(n.get(k) for k in FLAGS))

    def matches(self,label):
        nodes=[n for n in self.nodes if label in (n.get("text"),n.get("content-desc"))]
        check(all(exact_label(n,label) and self.owned(n) for n in nodes))
        return nodes

    def unique(self,label):
        n=self.matches(label);check(len(n)<=1)
        return n[0] if n else None

    def common(self,*nodes):
        if any(n is None for n in nodes):return None
        chains=[self.chain(n) for n in nodes]
        scope=next((p for p in chains[0] if all(p in c for c in chains)),None)
        if (scope is None or scope in nodes or scope is self.content or not self.owned(scope)
            or not all(encloses(rect(scope),rect(n)) for n in nodes)):return None
        return scope

    def focus(self,field=None):
        found=[n for n in self.nodes if n.get("focused")=="true"]
        return found==([] if field is None else [field])

    def target(self,label_node,edit=False):
        if label_node is None:return None
        if edit:
            for p in self.chain(label_node)[:3]:
                if not self.owned(p):return None
                fs=[n for n in p.iter("node") if n.get("class")=="android.widget.EditText" and n.get("enabled")=="true"]
                check(len(fs)<=1)
                if fs:
                    f=fs[0]
                    # The source OutlinedTextField owns its placeholder.
                    # A geometrically enclosed sibling under a wider body is
                    # not a field witness. Accept only the editor's own label
                    # or a finite exact descendant of that same EditText.
                    line=self.chain(label_node)
                    check(self.owned(f) and f in line[:3] and encloses(rect(f),rect(label_node))
                          and encloses(rect(p),rect(f)))
                    return f
            return None
        for p in self.chain(label_node)[:3]:
            if not self.owned(p):return None
            if p.get("clickable")=="true":return p if p.get("enabled")=="true" else None
        return None

    def hit(self,target,region=None,edit=False):
        if not self.owned(target):return False
        b=rect(target);x,y=(b[0]+b[2])//2,(b[1]+b[3])//2
        if target.get("enabled")!="true" or target.get("clickable")!="true" or target.get("scrollable")!="false" or target.get("checkable")!="false":return False
        if edit:
            if target.get("class")!="android.widget.EditText" or target.get("focusable")!="true":return False
        elif target.get("long-clickable")!="false":return False
        if region is not None and (region not in self.chain(target)[1:] or not self.owned(region)):return False
        seen=False
        for n in self.nodes:
            if n is target:continue
            nb=rect(n);foreign=n.get("package")!=PKG
            passive=all(n.get(k)=="false" for k in ACTIONS)
            if nb is None:
                if foreign or not passive:return False
                continue
            if not (nb[0]<=x<nb[2] and nb[1]<=y<nb[3]):continue
            if foreign:return False
            if passive:continue
            # Sole exact list-scroll exception; no generic actionable ancestor.
            if (n is region and not seen and n.get("enabled")=="true" and n.get("scrollable")=="true"
                and all(n.get(k)=="false" for k in ACTIONS if k!="scrollable") and encloses(nb,b)):
                seen=True;continue
            return False
        return region is None or seen

    def header(self,title,anchor,extra=None):
        # Source fixed 56dp header at 360dpi, never full-screen ancestor.
        # Only unique bounded same-row title/anchor (and one stock count).
        if anchor is None:return None
        choices=[]
        for t in self.matches(title):
            nodes=(t,anchor) if extra is None else (t,anchor,extra)
            scope=self.common(*nodes)
            if scope is None:continue
            b=rect(scope);tb=rect(t);ab=rect(anchor)
            if (scope.get("class")=="android.view.View" and all(scope.get(k)=="false" for k in ACTIONS)
                and b[3]-b[1]<=126 and b[2]-b[0]>=SIZE[0]*3//5 and b[1]<=rect(self.content)[1]+144
                and tb[2]<=ab[0] and (extra is None or tb[2]<=rect(extra)[0] and rect(extra)[2]<=ab[0])):
                choices.append((scope,t))
        check(len(choices)<=1)
        return choices[0] if choices else None

    def local_editor_descendants(self,field,hint,label):
        # Exact local OutlinedTextField witness: only explicitly empty
        # passive owned descendants or the expected unique text label.
        # For blank this is the known placeholder; for typed this is the
        # exact synthetic value. A contradictory child, foreign/unknown
        # geometry/action or unsupported clickable subtree is HOLD, not a
        # trustworthy focused editor. Do not use a trailing clear control.
        for n in field.iter("node"):
            if n is field:continue
            if (not self.owned(n) or not encloses(rect(field),rect(n))
                or any(n.get(k)!="false" for k in ACTIONS)
                or n.get("text") not in ("",hint) or n.get("content-desc") not in ("",hint)):return False
            if (n.get("text")==hint or n.get("content-desc")==hint) and n is not label:return False
        return True

    def direct_search_blank(self,english,header,footer):
        # Source OutlinedTextField is the one local state.keyword field.
        # This direct lane never touches it. A nonblank/focused/ambiguous
        # sample, Clear affordance or foreign editor is not the unfiltered
        # route; fail closed rather than typing/clearing/searching.
        hint="Name/spec/full barcode" if english else "名称/规格/完整条码"
        if any(v in (n.get("text"),n.get("content-desc")) for n in self.nodes for v in ("Clear","清空")):return None
        label=self.unique(hint)
        field=self.target(label,True)
        editors=[n for n in self.nodes if n.get("class")=="android.widget.EditText"]
        if field is None or editors!=[field] or not self.owned(field) or not self.focus():return None
        if (field.get("text") not in ("",hint) or field.get("content-desc") not in ("",hint)
            or field.get("focused")!="false" or field.get("enabled")!="true"
            or field.get("focusable")!="true" or field.get("clickable")!="true"
            or field.get("scrollable")!="false" or field.get("checkable")!="false"):return None
        if not self.local_editor_descendants(field,hint,label):return None
        b=rect(field)
        if (b[2]-b[0]<SIZE[0]*3//5 or not encloses(rect(field),rect(label))
            or not (rect(header)[3]<=b[1]<b[3]<=rect(footer)[1])):return None
        return self.pin(field)

    def inventory_footer(self,english):
        # InventoryReviewFooter has one separately sized 56dp Add Box at
        # the right end of the footer Row, with source Restock/Expiry
        # controls in a separate left branch. No large ancestor promotion.
        label=self.unique("Add Stock" if english else "入库")
        target=self.target(label)
        if target is None or label is None:return None
        scope=self.parents.get(target)
        if scope is None or not self.owned(scope) or scope is self.content:return None
        b,tb=rect(scope),rect(target)
        if (scope.get("class")!="android.view.View" or scope.get("enabled")!="true"
            or any(scope.get(k)!="false" for k in ACTIONS)
            or b[2]-b[0]<SIZE[0]*3//5 or b[3]-b[1]<144
            or tb[2]-tb[0]>126 or tb[3]-tb[1]>126
            or tb[0]<rect(self.content)[0]+(rect(self.content)[2]-rect(self.content)[0])*2//3
            or b[2]-tb[2]>36 or not encloses(tb,rect(label))):return None
        if label is not target and target not in self.chain(label)[1:3]:return None
        restock_labels=("Restock","Expiry check…","Expiry failed") if english else ("补货清单","过期检查中","过期检查失败")
        restock=[n for value in restock_labels for n in self.matches(value)]
        expiry=self.unique("Expiry" if english else "临期")
        if len(restock)!=1 or expiry is None:return None
        review=restock[0]
        if not all(scope in self.chain(n)[1:] and target not in self.chain(n) and encloses(b,rect(n))
                   and rect(n)[2]<=tb[0] for n in (review,expiry)):return None
        rbranch=self.chain(review)[self.chain(review).index(scope)-1]
        ebranch=self.chain(expiry)[self.chain(expiry).index(scope)-1]
        if rbranch is target or ebranch is target:return None
        return target,scope,review,expiry

    def inventory(self,english=True,quantity=None):
        # v144 actual earlier simple semantic seed used these exact title,
        # language and Add labels. Compose layout-only Rows/Columns need
        # not be exported as particular accessibility wrappers. Bind the
        # source controls themselves in their bounded top/bottom zones.
        content=rect(self.content)
        titles=[n for n in self.matches("Inventory" if english else "库存")
                if content[1]<=rect(n)[1] and rect(n)[3]<=content[1]+144]
        check(len(titles)<=1)
        lang=self.unique("中文" if english else "EN")
        addlabel=self.unique("Add Stock" if english else "入库")
        if not titles or lang is None or addlabel is None:return None
        title=titles[0];lt=self.target(lang);add=self.target(addlabel)
        if lt is None or add is None:return None
        tb,lb,ab=map(rect,(title,lt,add))
        if (not encloses(lb,rect(lang)) or not encloses(ab,rect(addlabel))
            or not (tb[2]<=lb[0] and max(tb[1],lb[1])<min(tb[3],lb[3])
                    and lb[3]<=content[1]+144)
            or any(b[2]-b[0]>126 or b[3]-b[1]>126 for b in (lb,ab))
            or ab[0]<content[0]+(content[2]-content[0])*2//3
            or ab[1]<content[1]+(content[3]-content[1])*2//3):return None
        # A source selected-filter or Clear affordance is incompatible with
        # the unfiltered seed/one-row route; don't touch either control.
        if any(n.get(k,"") in ("Clear","清空","Category filter · selected","分类筛选 · 已选")
               for n in self.nodes for k in ("text","content-desc")):return None
        if any(n.get(k,"").startswith(("Chosen category #","已选分类 #"))
               for n in self.nodes for k in ("text","content-desc")):return None
        counts=[n for n in self.nodes if any(re.fullmatch(
            r"(?:[1-9][0-9]* in-stock entr(?:y|ies)|[1-9][0-9]* 项有库存)",n.get(k,""))
            for k in ("text","content-desc"))]
        item_controls=[n for n in self.nodes if any(n.get(k,"").startswith(
            (COUNT_PREFIX,"Physical count unavailable:","Add stock: ","实盘盘点：","实盘盘点暂不可用：","增加库存："))
            for k in ("text","content-desc"))]
        route=(self.pin(title),self.pin(lt),self.pin(add))
        if quantity is None:
            empty=self.unique("No items yet" if english else "还没有商品")
            if empty is None or not (max(tb[3],lb[3])<=rect(empty)[1]<rect(empty)[3]<=ab[1]):return None
            # FIRST_ITEM is source-specific; a filtered/loading/failed state
            # renders different text. No global item affordance is allowed.
            check(not counts and not item_controls)
            return route+(self.pin(empty),)
        check(len(counts)<=1 and len(item_controls)<=2)
        if len(counts)!=1 or len(item_controls)!=2 or not exact_label(counts[0],"1 in-stock entry") or not self.owned(counts[0]):return None
        count=counts[0];cb=rect(count)
        if not (tb[2]<=cb[0] and cb[2]<=lb[0] and max(tb[1],cb[1],lb[1])<min(tb[3],cb[3],lb[3])):return None
        # For an existing row keep exact unfiltered blank keyword evidence,
        # but bound it to observed title/Add controls, not layout wrappers.
        search=self.direct_search_blank(english,title,add)
        if search is None:return None
        return route+(self.pin(count),search)

    def empty_action(self,english,language=False):
        route=self.inventory(english,None)
        if route is None:return None
        label=self.unique("EN" if language else "Add Stock")
        target=self.target(label)
        if target is None or not self.hit(target):return None
        if self.pin(target)!=(route[1] if language else route[2]):return None
        return target,(route,self.pin(target))

    def form_field(self,wanted,signature=None,focused=False):
        # Exact fixed old InboundScreen editor name input, not inventory search.
        value=NAME_HINT if wanted=="" else wanted
        label=self.unique(value)
        field=self.target(label,True)
        if field is None:return None
        if signature is not None and self.signature(field)!=signature:return None
        if (field.get("enabled")!="true" or field.get("clickable")!="true" or field.get("focusable")!="true"
            or field.get("checkable")!="false" or field.get("scrollable")!="false"):return None
        if not self.focus(field if focused else None):return None
        if wanted=="":
            if (field.get("text") not in ("",NAME_HINT) or field.get("content-desc") not in ("",NAME_HINT)
                or not self.local_editor_descendants(field,NAME_HINT,label)):return None
        elif (field.get("text")!=wanted or field.get("content-desc") not in ("",wanted)
              or not self.local_editor_descendants(field,wanted,label)):return None
        # Exact fixed source header, independent of body focus/IME visibility.
        save_label=self.unique("Save")
        back=self.unique("Back")
        # Back is a source title-bar anchor only, never an action in this lane.
        header=self.header("Add Stock",save_label)
        if header is None or back is None:return None
        scope,title=header
        if scope not in self.chain(back)[1:] or not encloses(rect(scope),rect(back)) or rect(back)[2]>rect(title)[0]:return None
        # Source InboundScreen Box -> outer Column -> direct header Row
        # and direct verticalScroll body Column. The exact same bounded
        # outer Column must own both sibling branches; unrelated header and
        # editor in a broad app root or independent wrappers never admit.
        outer=self.parents.get(scope);line=self.chain(field)
        if (outer is None or outer is self.content or not self.owned(outer)
            or outer.get("class")!="android.view.View" or outer.get("enabled")!="true"
            or any(outer.get(k)!="false" for k in ACTIONS)
            or outer not in line[1:] or scope in line):return None
        body=line[line.index(outer)-1]
        if body is field or body is scope or self.parents.get(body) is not outer:return None
        if list(outer)!=[scope,body]:return None
        if (not self.owned(body) or body.get("class")!="android.view.View" or body.get("enabled")!="true"
            or any(body.get(k)!="false" for k in ACTIONS if k!="scrollable")
            or rect(outer)[2]-rect(outer)[0]<SIZE[0]*3//5 or rect(body)[2]-rect(body)[0]<SIZE[0]*3//5
            or not (rect(scope)[3]<=rect(body)[1]<rect(body)[3]<=rect(outer)[3])
            or not encloses(rect(body),rect(field))):return None
        scroll=[n for n in line[1:] if self.owned(n) and n.get("scrollable")=="true"]
        if scroll not in ([],[body]):return None
        region=body if scroll else None
        if not focused and not self.hit(field,region,edit=True):return None
        return field,(self.window,self.pin(outer),self.pin(scope),self.pin(body),self.pin(title),self.pin(back),self.pin(save_label),self.pin(region) if region is not None else (),self.pin(field))

    def save_action(self,signature,field_bounds):
        witness=self.form_field(ACTIVE,signature,True)
        if witness is None:return None
        field,state=witness
        if rect(field)!=field_bounds:return None
        label=self.unique("Save")
        save=self.target(label)
        if save is None or not self.hit(save):return None
        # The click target is fully contained by the same observed header;
        # no broad app wrapper, body control or foreign/IME overlap.
        header=self.header("Add Stock",label)
        if header is None or header[0] not in self.chain(save)[1:] or not encloses(rect(header[0]),rect(save)):return None
        return save,(state,self.pin(save))

    def row(self,qty,action=False):
        route=self.inventory(True,qty)
        if route is None:return None
        label=COUNT_PREFIX+ACTIVE+", recorded "+str(qty)+" pcs"
        # Actual prior one-item UI seed used exact global count/plus/name
        # labels and a bounded non-scroll common scope. Admit only a single
        # local same-row witness, never the entire item Column or list.
        counts=[n for n in self.nodes if n.get("content-desc","").startswith((COUNT_PREFIX,"Physical count unavailable:","实盘盘点：","实盘盘点暂不可用："))]
        pluses=[n for n in self.nodes if n.get("content-desc","").startswith(("Add stock: ","增加库存："))]
        if not counts or not pluses:return None
        check(len(counts)==len(pluses)==1)
        count,pluslabel=counts[0],pluses[0]
        if not exact_label(count,label) or not exact_label(pluslabel,PLUS):return None
        check(self.owned(count) and self.owned(pluslabel))
        plus=self.target(pluslabel)
        if plus is None or rect(plus)[2]-rect(plus)[0]>126:return None
        if any(n.get("enabled")!="true" or n.get("clickable")!="true" or n.get("checkable")!="false"
               or n.get("scrollable")!="false" or n.get("long-clickable")!="false" for n in (count,plus)):return None
        regions=[n for n in self.nodes if self.owned(n) and n.get("scrollable")=="true" and n.get("enabled")=="true"
                 and rect(n)[2]-rect(n)[0]>=SIZE[0]*3//5 and rect(n)[3]-rect(n)[1]>=SIZE[1]//6
                 and n in self.chain(count)[1:] and n in self.chain(plus)[1:]]
        check(len(regions)<=1)
        region=regions[0] if regions else None
        if region is not None and not all(region.get(k)=="false" for k in ACTIONS if k!="scrollable"):return None
        all_names=self.matches(ACTIVE);matches=[]
        for name in all_names:
            scope=self.common(name,count,plus)
            if scope is None:continue
            rb=rect(scope);nb,cb,pb=map(rect,(name,count,plus))
            if (scope.get("enabled")!="true" or any(scope.get(k)!="false" for k in ACTIONS)
                or rb[3]-rb[1]>198 or rb[2]-rb[0]<SIZE[0]*3//5
                or not (route[4][1][3]<=rb[1]<rb[3]<=route[2][1][1])
                or not (nb[2]<=cb[0] and cb[2]<=pb[0] and max(nb[1],cb[1],pb[1])<min(nb[3],cb[3],pb[3]))):continue
            if region is not None and region not in self.chain(scope)[1:]:continue
            branches=[self.chain(n)[self.chain(n).index(scope)-1] for n in (name,count,plus)]
            if len(set(branches))!=3:continue
            matches.append((name,scope))
        check(len(matches)<=1)
        if not matches:return None
        name,scope=matches[0]
        # The only permitted duplicate name is the source Recent chip,
        # bounded above the actual stock row; never an alternate stock row.
        outside=[n for n in all_names if n is not name]
        if outside:
            if len(outside)!=1:return None
            recent=self.unique("Recent: ")
            if recent is None:return None
            # The earlier actual UI seed saw a duplicate Recent item but
            # the exact stock controls identify the single actual list row.
            # Do not require a layout-only Recent Row accessibility parent.
            rb,ob=rect(recent),rect(outside[0])
            if (rb[2]>ob[0] or max(rb[1],ob[1])>=min(rb[3],ob[3])
                or max(rb[3],ob[3])-min(rb[1],ob[1])>90
                or not (route[4][1][3]<=min(rb[1],ob[1])<max(rb[3],ob[3])<=rect(scope)[1])):return None
        if action and not self.hit(plus,region):return None
        node=plus if action else scope
        return node,(route,self.pin(region) if region is not None else None,self.pin(scope),self.pin(name),self.pin(count),self.pin(pluslabel),self.pin(plus))


class Device:
    def __init__(self,work):
        self.serial=SERIAL
        self.pkg=PKG
        self.work=work
        self.width,self.height=1080,1920
        self.uid=None
        self.snapshots=0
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
        print("QA_INVENTORY_UI_ONLY_PREFLIGHT_STAGE="+label,flush=True)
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
            print("QA_INVENTORY_UI_ONLY_PREFLIGHT_COMMAND="+reason,flush=True)
            raise OfflineMalformed() from None
        if result.returncode!=0 or result.stderr:
            print("QA_INVENTORY_UI_ONLY_PREFLIGHT_COMMAND="+("NONZERO" if result.returncode!=0 else "STDERR_PRESENT"),flush=True)
            raise OfflineMalformed()
        if deadline is not None and time.monotonic()>=deadline:
            print("QA_INVENTORY_UI_ONLY_PREFLIGHT_COMMAND=DEADLINE",flush=True)
            raise OfflineMalformed()
        try:
            text=result.stdout.decode("utf-8",errors="strict")
        except UnicodeDecodeError:
            print("QA_INVENTORY_UI_ONLY_PREFLIGHT_COMMAND=INVALID_UTF8",flush=True)
            raise OfflineMalformed() from None
        print("QA_INVENTORY_UI_ONLY_PREFLIGHT_COMMAND=ZERO_EMPTY_STDERR",flush=True)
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


    def raw(self,*args,timeout=30,cap=CAP,deadline=None):
        if deadline is not None:
            timeout=min(timeout,deadline-time.monotonic());check(timeout>0)
        result=bounded_run(["adb","-s",SERIAL,*args],timeout,cap,min(cap,65536))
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

    def current(self,deadline=None):
        self.owned_app(deadline)
        top=window_identity(self.raw("shell","dumpsys","activity","activities",timeout=15,deadline=deadline),True)
        focus=window_identity(self.raw("shell","dumpsys","window","displays",timeout=15,deadline=deadline),False)
        self.owned_app(deadline)
        return top,focus

    def snapshot(self,deadline):
        check(self.snapshots<144);self.snapshots+=1
        before=self.current(deadline)
        raw=self.raw("exec-out","uiautomator","dump","/dev/tty",timeout=15,cap=MAX_UI,deadline=deadline)
        root=dump_envelope(raw)
        after=self.current(deadline)
        check(before==after)
        return View(root,after)

    def wait(self,finder,seconds=30):
        deadline=time.monotonic()+seconds
        while True:
            check(time.monotonic()<deadline)
            view=self.snapshot(deadline)
            witness=finder(view)
            check(time.monotonic()<deadline)
            if witness is not None:return view,witness
            check(time.monotonic()+.5<deadline);time.sleep(.5)

    def stable(self,finder):
        first,value=self.wait(finder)
        deadline=time.monotonic()+45
        for _ in range(2):
            fresh=self.snapshot(deadline);witness=finder(fresh)
            check(witness is not None and witness==value and fresh.window==first.window)
        return value

    def admit_action(self,finder):
        first,answer=self.wait(finder)
        n,state=answer;pin=first.pin(n);deadline=time.monotonic()+45
        for _ in range(2):
            view=self.snapshot(deadline)
            found=finder(view);check(found is not None)
            target,witness=found
            check(view.window==first.window and witness==state and view.pin(target)==pin)
        # Owner/current/offline bracket immediately before the one exact touch.
        # Not an atomic Android touch-routing guarantee.
        self.offline(deadline);check(self.current(deadline)==first.window)
        x1,y1,x2,y2=rect(n)
        return (x1+x2)//2,(y1+y2)//2,state

    def tap(self,finder,label):
        x,y,state=self.admit_action(finder)
        emit(label,"ADMITTED")
        check(self.raw("shell","input","tap",str(x),str(y),timeout=15,cap=4096)==b"")
        emit(label,"ISSUED_ONCE")
        self.offline()
        return state

    def type_name(self):
        # Exact old form placeholder, sole global focus before/after, fixed
        # synthetic text only. No search, keyboard read/hide or Back.
        state=self.tap(lambda v:v.form_field("",focused=False),"OLD_NAME_FOCUS")
        signature=state[-1][0];owner=state[0]
        def focused(v):
            check(v.window==owner)
            result=v.form_field("",signature,True)
            return result[1] if result is not None else None
        witness=self.stable(focused);field_bounds=witness[-1][1]
        before=self.current();check(before==owner)
        # Re-read same field and current focus after stable admission;
        # this is a fresh read, never an additional input action.
        deadline=time.monotonic()+30
        last=self.snapshot(deadline);read=focused(last)
        check(last.window==before and read==witness)
        self.offline(deadline);check(self.current(deadline)==last.window)
        check(self.raw("shell","input","text",ACTIVE,timeout=15,cap=4096)==b"")
        emit("OLD_NAME_TEXT","ISSUED_ONCE")
        def entered(v):
            check(v.window==owner)
            result=v.form_field(ACTIVE,signature,True)
            if result is None or rect(result[0])!=field_bounds:return None
            return result[1]
        self.stable(entered)
        emit("OLD_NAME_TEXT","EXACT_VISIBLE")
        def save(v):
            check(v.window==owner)
            return v.save_action(signature,field_bounds)
        self.tap(save,"OLD_SAVE")

    def installed(self,p,code):
        self.owned_app()
        version=p["version"]
        dump=framed(self.raw("shell","dumpsys","package",PKG,timeout=15,cap=CAP))
        codes=[s for s in dump if re.match(r"^\s*versionCode\b",s,re.IGNORECASE)]
        names=[s for s in dump if re.match(r"^\s*versionName\b",s,re.IGNORECASE)]
        check(len(codes)==len(names)==1 and re.fullmatch(r" *versionCode="+str(code)+r"(?: [^\r\n]+)?",codes[0])
              and re.fullmatch(r" *versionName="+re.escape(version),names[0]))
        # Application manifest identity is established by exact installed APK bytes
        # matching the pinned artifact whose package, signer and nondebug manifest
        # identity were verified by identity() before any install. Global flags
        # text also includes permission metadata; it is not an artifact identity gate.
        raw=self.raw("shell","pm","path","--user","0",PKG,timeout=15,cap=65536)
        lines=framed(raw,65536);check(len(lines)==1)
        path_match=re.fullmatch(r"package:(/data/app/[A-Za-z0-9_./~+=-]+/base\.apk)",lines[0])
        check(path_match is not None)
        path=path_match[1]
        check(all(part not in ("",".","..") for part in path[1:].split("/")))
        def stat():
            self.owned_app()
            cmd="if [ -L "+path+" ]; then echo OTHER; elif [ -f "+path+" ]; then readlink -f "+path+" && stat -c %s:%u:%g:%a:%Y:%i "+path+"; else echo OTHER; fi"
            lines=framed(self.raw("shell",cmd,timeout=15,cap=4096),4096)
            check(len(lines)==2 and lines[0]==path)
            m=re.fullmatch(r"([1-9][0-9]*):([0-9]+):([0-9]+):([0-7]+):([0-9]+):([1-9][0-9]*)",lines[1])
            check(m is not None and int(m[1])==p["signed_bytes"])
            return tuple(m.groups())
        first=stat()
        # Public/approved APK only, no app-private pathname or data. Exact
        # installed APK bytes remain inside private hosted process memory.
        body=self.raw("exec-out","head","-c",str(p["signed_bytes"]+1),path,
                      timeout=60,cap=p["signed_bytes"])
        check(len(body)==p["signed_bytes"] and hashlib.sha256(body).hexdigest()==p["signed_sha256"])
        check(stat()==first and self.raw("shell","pm","path","--user","0",PKG,timeout=15,cap=65536)==raw)
        self.owned_app()
        emit("INSTALLED_BYTES_UID","EXACT")

    def installer(self):
        # System read-only session sample only; no app-private marker/path.
        self.owned_app();self.offline()
        raw=self.raw("shell","dumpsys","package","installs",timeout=30,cap=2*1024*1024)
        value=installer_session_receipt(raw.decode("utf-8","strict"))
        self.owned_app();return value

    def install(self,apk,replace):
        check(type(replace) is bool)
        self.offline()
        if replace:self.owned_app()
        else:self.preapp_owner()
        args=("install","-r",str(apk)) if replace else ("install",str(apk))
        raw=self.raw(*args,timeout=90,cap=4096)
        check(raw in (b"Success\n",b"Success\r\n",b"Performing Streamed Install\nSuccess\n",
                      b"Performing Streamed Install\r\nSuccess\r\n"))
        self.offline()
        if replace:self.owned_app()
        else:
            self.preapp_owner();self.uid=self.uid_now();self.owned_app()
        emit("INSTALL_R" if replace else "OLD_INSTALL","SUCCESS")

    def launch(self,restart=False):
        check(type(restart) is bool)
        self.offline();self.owned_app()
        if restart:
            check(self.raw("shell","am","force-stop","--user","0",PKG,timeout=15,cap=4096)==b"")
            self.owned_app()
        out=framed(self.raw("shell","am","start","--user","0","-W","-n",COMPONENT,timeout=30,cap=4096),4096)
        check(out.count("Status: ok")==1 and not any(x.startswith(("Error","Warning")) for x in out))
        self.owned_app();self.offline()
        emit("RELAUNCH" if restart else "LAUNCH")

    def row_stable(self,qty):
        def witness(view):
            r=view.row(qty)
            return r[1] if r is not None else None
        self.stable(witness)
        emit("VISIBLE_ROW_QTY",str(qty))

    def upgrade(self,p):
        self.preflight()
        self.full_witness("PRE_FIRST","2000")
        self.full_witness("PRE_SECOND","2000")
        phase("OLD_INSTALL")
        self.install(self.work/"old.apk",False);self.installed(p["old"],10)
        self.launch()
        phase("OLD_ENGLISH_EMPTY")
        self.stable(lambda v:v.inventory(False,None))
        self.tap(lambda v:v.empty_action(False,True),"OLD_LANGUAGE_EN")
        self.stable(lambda v:v.inventory(True,None))
        phase("OLD_ONE_ITEM")
        self.tap(lambda v:v.empty_action(True,False),"OLD_ADD_FORM")
        self.type_name()
        self.row_stable(1)
        for old in (1,2):
            self.tap(lambda v:v.row(old,True),"OLD_PLUS_"+str(old))
            self.row_stable(old+1)
        phase("OLD_RESTART_QTY3")
        self.launch(True);self.row_stable(3);self.installed(p["old"],10)
        self.installer()
        emit("OLD_UI_ACTIONS","ONE_SAVE_TWO_PLUS_QTY3")
        phase("ORIGINAL_INSTALL_R")
        self.install(self.work/"signed.apk",True);self.installed(p["new"],11)
        sess=self.installer()
        phase("FIRST_LAUNCH_QTY3")
        self.launch();self.row_stable(3);check(self.installer()==sess)
        self.installed(p["new"],11)
        phase("RESTART_QTY3")
        self.launch(True);self.row_stable(3);check(self.installer()==sess)
        self.installed(p["new"],11)
        phase("ONE_POST_UPGRADE_PLUS")
        self.tap(lambda v:v.row(3,True),"CANDIDATE_PLUS")
        self.row_stable(4);check(self.installer()==sess)
        phase("POST_WRITE_RESTART_QTY4")
        self.launch(True);self.row_stable(4)
        self.installed(p["new"],11);check(self.installer()==sess)
        self.offline();expect_file(self.work/"old.apk",p["old"]);expect_file(self.work/"signed.apk",p["new"])
        emit("PRIMARY_CONTINUITY","UI_QTY3_TO_4_SAME_UID_RESTART")
        phase("FINAL_UI_ONLY")
        self.owned_app();self.offline()
        check(self.installer()==sess)
        emit("TERMINAL","REPRESENTATIVE_UI_ONLY_NO_HISTORY_NO_TYPED_NO_PUBLICATION")

def self_test():
    import copy
    def reject(fn):
        try:fn()
        except CleanupHold:raise
        except Hold:return
        raise AssertionError("negative fixture admitted")
    # Actual stdlib HTTPError objects with unread synthetic response streams.
    # No network; exact V4 anonymous GET sequence and failure stop unchanged.
    from unittest.mock import patch
    from email.message import Message
    import contextlib,io
    class PublicUnread(io.BytesIO):
        def __init__(self):
            super().__init__(b"synthetic body forbidden")
            self.reads=0
        def read(self,*args):
            self.reads+=1
            raise AssertionError("HTTPError body must remain unread")
    def http_failure(code,headers):
        fp=PublicUnread()
        exc=urllib.error.HTTPError("https://api.github.com/synthetic",code,"synthetic secret",headers,fp)
        return exc,fp
    headers=Message()
    for k,v in (("X-RateLimit-Limit","60"),("X-RateLimit-Remaining","0"),
                ("X-RateLimit-Reset","1760000000"),("Retry-After","synthetic-private-sentinel")):
        headers[k]=v
    check(public_rate_header(headers,"X-RateLimit-Remaining")=="ZERO")
    check(public_rate_header(headers,"X-RateLimit-Limit")=="PRESENT")
    check(public_rate_header(headers,"X-RateLimit-Reset")=="PRESENT")
    check(public_rate_header(headers,"Retry-After")=="PRESENT")
    check(public_rate_header(Message(),"X-RateLimit-Remaining")=="ABSENT")
    for val,expected in (("1","NONZERO"),("9999999999999999","NONZERO"),
                         ("00","INVALID_OR_MULTIPLE"),("-1","INVALID_OR_MULTIPLE"),
                         ("0 ","INVALID_OR_MULTIPLE"),("9"*17,"INVALID_OR_MULTIPLE"),
                         ("９","INVALID_OR_MULTIPLE"),("secret raw","INVALID_OR_MULTIPLE")):
        h=Message();h["X-RateLimit-Remaining"]=val
        check(public_rate_header(h,"X-RateLimit-Remaining")==expected)
    h=Message();h["X-RateLimit-Remaining"]="0";h["x-ratelimit-remaining"]="1"
    check(public_rate_header(h,"X-RateLimit-Remaining")=="INVALID_OR_MULTIPLE")
    for val in ("", " ", "x"*65, "secret\nraw"):
        h=Message();h["Retry-After"]=val
        check(public_rate_header(h,"Retry-After")=="INVALID_OR_MULTIPLE")
    class BrokenHeaders:
        def get_all(self,name):raise RuntimeError("synthetic private exception")
    check(public_rate_header(BrokenHeaders(),"Retry-After")=="INVALID_OR_MULTIPLE")
    old_stage=FETCH_STAGE
    try:
        for stage in (*PUBLIC_HTTP_STAGES,"ANON_PRIVATE_METADATA","OLD_RELEASE"):
            fetch_stage(stage)
            for code in (403,429,500):
                exc,fp=http_failure(code,headers)
                with contextlib.redirect_stdout(io.StringIO()) as receipt:
                    status=draft_http_error(exc)
                expected="HTTP_"+str(code)
                check(status==expected and fp.closed and fp.reads==0)
                text=receipt.getvalue()
                if stage in PUBLIC_HTTP_STAGES:
                    check(text.splitlines()==[
                        "QA_SIGNED_ESSENTIAL_PUBLIC_HTTP_LIMIT=PRESENT",
                        "QA_SIGNED_ESSENTIAL_PUBLIC_HTTP_REMAINING=ZERO",
                        "QA_SIGNED_ESSENTIAL_PUBLIC_HTTP_RESET=PRESENT",
                        "QA_SIGNED_ESSENTIAL_PUBLIC_HTTP_RETRY_AFTER=PRESENT"])
                else:check(text=="")
                check("sentinel" not in text and "1760000000" not in text and "secret" not in text)
        p={"old":OLD_PROFILES[10],"new":NEW_PROFILE}
        old=p["old"];new=p["new"]
        paths=["releases/"+str(old["release_id"]), "releases/assets/"+str(old["asset_id"]),
               "releases/"+str(new["release_id"]), "releases/assets/"+str(new["asset_id"]),
               "releases/tags/v1.4.5"]
        asset={"id":old["asset_id"],"name":old["asset_name"],"size":old["signed_bytes"],
               "digest":"sha256:"+old["signed_sha256"],"state":"uploaded"}
        release={"id":old["release_id"],"tag_name":"v1.4.4","draft":False,"assets":[asset]}
        for failed in (0,1,None):
            trace=[];errors=[]
            def fake_json(repo,path,token):
                check(repo==REPO and token=="")
                n=len(trace);check(path==paths[n]);trace.append((path,FETCH_STAGE))
                if n==failed or n>=2:
                    exc,fp=http_failure(403 if n==failed else 404,headers);errors.append(fp);raise exc
                return release if n==0 else asset
            def fake_octet(value):
                check(value==p and FETCH_STAGE=="ANON_PRIVATE_OCTET")
                trace.append(("OCTET",FETCH_STAGE))
            with patch.dict(globals(),{"json_api":fake_json,"anonymous_octet_admission":fake_octet}),contextlib.redirect_stdout(io.StringIO()) as receipt:
                try:anonymous_admission(p)
                except urllib.error.HTTPError as exc:
                    check(failed is not None and draft_http_error(exc)=="HTTP_403")
                else:check(failed is None)
            check(all(fp.closed and fp.reads==0 for fp in errors))
            if failed is None:
                check(trace==[(paths[0],"ANON_PUBLIC_RELEASE"),(paths[1],"ANON_PUBLIC_ASSET_METADATA")]+
                    [(path,"ANON_PRIVATE_METADATA") for path in paths[2:]]+[("OCTET","ANON_PRIVATE_OCTET")])
                check("PUBLIC_PAIR_IDENTITY=PASS" in receipt.getvalue() and "ANONYMOUS_EXACT_404=3/3" in receipt.getvalue())
            else:
                check(len(trace)==failed+1 and trace[-1][1]==PUBLIC_HTTP_STAGES[failed])
                check(("PUBLIC_RELEASE_JSON=PASS" in receipt.getvalue())==(failed==1))
                check("PUBLIC_PAIR_IDENTITY=PASS" not in receipt.getvalue() and "ANONYMOUS_EXACT_404=3/3" not in receipt.getvalue())
    finally:fetch_stage(old_stage)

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



    # Exact source action path fixtures, no device. Synthetic hierarchy only.
    def node(parent,box,*,pkg=PKG,cl="android.view.View",rid="",t="",desc="",click=False,focus=False,focusable=False,scroll=False):
        vals={k:"false" for k in FLAGS}
        vals.update({"enabled":"true","clickable":str(click).lower(),"focused":str(focus).lower(),
                     "focusable":str(focusable).lower(),"scrollable":str(scroll).lower(),
                     "package":pkg,"class":cl,"resource-id":rid,"text":t,"content-desc":desc,
                     "bounds":"["+str(box[0])+","+str(box[1])+"]["+str(box[2])+","+str(box[3])+"]"})
        return ET.SubElement(parent,"node",vals)

    def skeleton():
        root=ET.Element("hierarchy",rotation="0")
        decor=node(root,(0,0,1080,1920),cl="android.widget.FrameLayout")
        content=node(decor,(0,0,1080,1900),cl="android.widget.FrameLayout",rid="android:id/content")
        return root,content

    def inv(qty=3,english=True,history=True):
        root,c=skeleton()
        header=node(c,(0,0,1080,126))
        node(header,(20,10,310,100),t="Inventory" if english else "库存")
        if qty is not None:node(header,(340,10,750,100),t="1 in-stock entry")
        node(header,(930,10,1050,100),t="中文" if english else "EN",click=True,focusable=True)
        node(c,(20,130,1060,210),cl="android.widget.EditText",t="Name/spec/full barcode" if english else "名称/规格/完整条码",click=True,focusable=True)
        footer=node(c,(0,1600,1080,1760))
        review=node(footer,(20,1610,880,1740))
        node(review,(30,1620,420,1730),t="Restock" if english else "补货清单",click=True,focusable=True)
        node(review,(450,1620,860,1730),t="Expiry" if english else "临期",click=True,focusable=True)
        node(footer,(918,1610,1044,1736),desc="Add Stock" if english else "入库",click=True,focusable=True)
        if qty is None:
            node(c,(220,450,850,520),t="No items yet" if english else "还没有商品")
            return root,c,None,None,None
        recent=node(c,(20,220,1060,280),scroll=True)
        node(recent,(20,220,160,280),t="Recent: ")
        node(recent,(180,220,480,280),t=ACTIVE,click=True,focusable=True)
        region=node(c,(20,300,1060,1550),scroll=True)
        item=node(region,(40,320,1040,650))
        row=node(item,(40,320,1040,518))
        node(row,(60,340,480,480),t=ACTIVE)
        count=node(row,(590,340,760,490),desc=COUNT_PREFIX+ACTIVE+", recorded "+str(qty)+" pcs",click=True,focusable=True)
        plus=node(row,(780,340,900,490),desc=PLUS,click=True,focusable=True)
        if history:node(item,(60,530,1000,640),desc="History: "+ACTIVE+", item #7",click=True,focusable=True)
        return root,c,region,row,plus

    def form(value="",focused=False):
        root,c=skeleton()
        outer=node(c,(0,0,1080,1450))
        header=node(outer,(0,0,1080,126))
        node(header,(20,10,90,110),desc="Back",click=True,focusable=True)
        node(header,(110,10,700,110),t="Add Stock")
        save=node(header,(890,10,1060,110),t="Save",click=True,focusable=True)
        body=node(outer,(0,126,1080,1450),scroll=True)
        field=node(body,(40,300,1020,440),cl="android.widget.EditText",t=value or NAME_HINT,
                   click=True,focus=focused,focusable=True)
        return root,c,field,save

    def v(root):return View(root,(("act","task"),("win",)))
    for qty in (1,2,3,4):
        root,c,region,row,plus=inv(qty)
        check(v(root).row(qty)[0] is row and v(root).row(qty,True)[0] is plus)
        check(v(root).row(qty+1,True) is None)

    # Exact known sibling row structure: a sole plus moved to the outer item
    # Column was incorrectly admitted by V1 common-ancestor promotion.
    root,c,region,row,plus=inv(3)
    item=v(root).parents[row]
    row.remove(plus);item.append(plus)
    check(v(root).row(3,True) is None and v(root).row(3) is None)
    root,c,region,row,plus=inv(3)
    count=next(n for n in row if n.get("content-desc","").startswith(COUNT_PREFIX))
    wrapper=node(row,rect(plus));row.remove(plus);wrapper.append(plus)
    # The local passive wrapper does not create a distinct action or row.
    check(v(root).row(3,True)[0] is plus)
    root,c,region,row,plus=inv(3)
    plus.set("bounds","[700,340][820,490]") # overlap count's horizontal branch
    check(v(root).row(3,True) is None and v(root).row(3) is None)
    root,c,region,row,plus=inv(3)
    row.set("bounds","[40,320][1040,519]")
    check(v(root).row(3,True) is None)
    # Exact direct route must witness unique known blank unfocused field;
    # a selected keyword, stray focus/Clear or foreign editor never admits.
    for mode in ("focused","nonblank","nonblank_with_placeholder","clear","foreign_editor","foreign_field","unknown_focus","malformed_bounds","other_focused","missing_text","missing_desc"):
        root,c,region,row,plus=inv(3)
        field=next(n for n in c if n.get("class")=="android.widget.EditText")
        if mode=="focused":field.set("focused","true")
        elif mode=="nonblank":field.set("text",ACTIVE)
        elif mode=="nonblank_with_placeholder":
            field.set("text",ACTIVE);node(field,(30,140,400,200),t="Name/spec/full barcode")
        elif mode=="clear":node(c,(930,140,1030,200),desc="Clear",click=True)
        elif mode=="foreign_editor":node(c,(200,710,500,760),pkg="foreign.synthetic",cl="android.widget.EditText",t="other",click=True,focusable=True)
        elif mode=="foreign_field":field.set("package","foreign.synthetic")
        elif mode=="unknown_focus":field.set("focused","unknown")
        elif mode=="malformed_bounds":field.set("bounds","[20,210][1060,130]")
        elif mode=="other_focused":node(c,(200,710,500,760),focus=True,focusable=True)
        elif mode=="missing_text":field.attrib.pop("text");field.set("content-desc","Name/spec/full barcode")
        elif mode=="missing_desc":field.attrib.pop("content-desc")
        try:result=v(root).row(3,True)
        except Hold:pass
        else:check(result is None)


    # Source-only simplified empty route: an accessibility dump need not
    # expose structural header/footer wrappers or the unrelated search box
    # to prove first-item screen + exact owned language/Add physical target.
    for english in (False,True):
        root,c,_,_,_=inv(None,english)
        header=next(n for n in c if any(x.get("text")==("中文" if english else "EN") for x in n))
        footer=next(n for n in c if any(x.get("content-desc")==("Add Stock" if english else "入库") for x in n))
        lang=next(n for n in header if n.get("text")==("中文" if english else "EN"))
        title=next(n for n in header if n.get("text")==("Inventory" if english else "库存"))
        add=next(n for n in footer if n.get("content-desc")==("Add Stock" if english else "入库"))
        field=next(n for n in c if n.get("class")=="android.widget.EditText")
        for n in (header,footer,field):c.remove(n)
        c.extend((title,lang,add))
        check(v(root).inventory(english,None) is not None)
        check(v(root).empty_action(english,not english) is not None)
        conflict=node(c,rect(add if english else lang),click=True)
        check(v(root).empty_action(english,not english) is None)
        c.remove(conflict)
        node(c,(100,700,500,800),desc="Add stock: unexpected",click=True)
        reject(lambda:v(root).empty_action(english,not english))

    # Selected category and explicit unexpected items fail unfiltered row.
    root,c,region,row,plus=inv(3)
    node(c,(100,220,500,260),t="Category filter · selected")
    check(v(root).row(3,True) is None)
    root,c,region,row,plus=inv(3)
    # Exact local common scope survives a missing accessibility-only list
    # layout wrapper; the same hit veto still applies to any competing node.
    item=v(root).parents[row];region.remove(item);c.remove(region);c.append(item)
    check(v(root).row(3,True)[0] is plus)
    node(c,rect(plus),click=True)
    check(v(root).row(3,True) is None)

    # V1 broad clickable wrapper promotion for passive EN: source clickable
    # Text must itself be exact header child, never wider ancestor center.
    root,c,_,_,_=inv(None,False)
    header=next(n for n in c if any(x.get("text")=="EN" for x in n))
    lang=next(n for n in header if n.get("text")=="EN")
    lang.set("clickable","false");lang.set("focusable","false")
    wrap=node(c,(0,0,1080,600),click=True,focusable=True)
    c.remove(header);wrap.append(header)
    check(v(root).empty_action(False,True) is None)
    root,c,_,_,_=inv(None,False)
    header=next(n for n in c if any(x.get("text")=="EN" for x in n))
    lang=next(n for n in header if n.get("text")=="EN")
    lang.set("bounds","[930,10][1070,100]")
    check(v(root).empty_action(False,True) is None)
    root,c,_,_,_=inv(None,True)
    footer=next(n for n in c if any(x.get("content-desc")=="Add Stock" for x in n))
    add=next(n for n in footer if n.get("content-desc")=="Add Stock")
    add.set("clickable","false");add.set("focusable","false")
    footer.set("clickable","true");footer.set("focusable","true")
    check(v(root).empty_action(True,False) is None)
    root,c,_,_,_=inv(None,True)
    footer=next(n for n in c if any(x.get("content-desc")=="Add Stock" for x in n))
    add=next(n for n in footer if n.get("content-desc")=="Add Stock")
    add.set("bounds","[800,1610][1044,1736]")
    check(v(root).empty_action(True,False) is None)
    root,c,_,_,_=inv(None,True)
    footer=next(n for n in c if any(x.get("content-desc")=="Add Stock" for x in n))
    add=next(n for n in footer if n.get("content-desc")=="Add Stock")
    add.set("package","foreign.synthetic");reject(lambda:v(root).empty_action(True,False))


    # V2 contradictory visible local descendant under a blank outer field
    # with the exact own placeholder child. Only the passive exact
    # placeholder or explicitly empty passive descendants are admitted.
    root,c,region,row,plus=inv(3)
    field=next(n for n in c if n.get("class")=="android.widget.EditText")
    field.set("text","")
    placeholder=node(field,(30,140,400,200),t="Name/spec/full barcode")
    check(v(root).row(3,True) is not None)
    for mode in ("contradictory_text","contradictory_desc","foreign_child","unknown_action","actionable_child","missing_text","missing_desc","malformed_bounds"):
        child=node(field,(420,140,500,200))
        if mode=="contradictory_text":child.set("text",ACTIVE)
        elif mode=="contradictory_desc":child.set("content-desc",ACTIVE)
        elif mode=="foreign_child":child.set("package","foreign.synthetic")
        elif mode=="unknown_action":child.set("clickable","unknown")
        elif mode=="actionable_child":child.set("clickable","true")
        elif mode=="missing_text":child.attrib.pop("text")
        elif mode=="missing_desc":child.attrib.pop("content-desc")
        elif mode=="malformed_bounds":child.set("bounds","[420,200][500,140]")
        try:result=v(root).row(3,True)
        except Hold:pass
        else:check(result is None)
        field.remove(child)
    check(v(root).row(3,True) is not None)

    root,c,_,_,_=inv(None,False);check(v(root).empty_action(False,True) is not None)
    root,c,_,_,_=inv(None,True);check(v(root).empty_action(True,False) is not None)
    for foreign in (True,False):
        root,c,region,row,plus=inv(3)
        node(c,(820,400,860,430),pkg="foreign.synthetic" if foreign else PKG,focus=True)
        check(v(root).row(3,True) is None)
    root,c,region,row,plus=inv(3)
    node(c,(200,710,500,760),desc=PLUS,click=True);reject(lambda:v(root).row(3,True))
    root,c,region,row,plus=inv(3)
    node(c,(200,710,500,760),desc=COUNT_PREFIX+"other, recorded 2 pcs",click=True);reject(lambda:v(root).row(3,True))
    root,c,region,row,plus=inv(3);row.set("bounds","[40,320][1040,330]")
    reject(lambda:v(root).row(3,True))
    root,c,region,row,plus=inv(3);plus.set("focused","unknown");reject(lambda:v(root))


    # V1 exact counterexample: unrelated passive name placeholder sibling
    # directly under broad scroll body, geometry inside a blank EditText.
    root,c,field,save=form("",False);field.set("text","")
    body=v(root).parents[field]
    sibling=node(body,(50,310,400,400),t=NAME_HINT)
    reject(lambda:v(root).form_field("",focused=False))
    body.remove(sibling)
    # Finite actual editor descendant is admissible; unrelated nested branch
    # or a foreign descendant is not the OutlinedTextField's own placeholder.
    placeholder=node(field,(50,310,400,400),t=NAME_HINT)
    check(v(root).form_field("",focused=False) is not None)
    del field.attrib["text"];check(v(root).form_field("",focused=False) is None);field.set("text","")
    del field.attrib["content-desc"];check(v(root).form_field("",focused=False) is None);field.set("content-desc","")
    placeholder.set("package","foreign.synthetic")
    reject(lambda:v(root).form_field("",focused=False))
    placeholder.set("package",PKG);field.remove(placeholder)
    wrong=node(body,(50,310,400,400));node(wrong,(60,320,390,390),t=NAME_HINT)
    reject(lambda:v(root).form_field("",focused=False))

    root,c,field,save=form("",False);view=v(root);result=view.form_field("",focused=False)
    # Exactly the source's one full-width body scroll-only ancestor is
    # permitted; no actual scroll effect or arbitrary wrapper exception.
    check(result is not None)
    body=view.parents[field];body.set("focusable","true")
    check(v(root).form_field("",focused=False) is None)
    body.set("focusable","false")
    view=v(root);result=view.form_field("",focused=False);check(result is not None)
    signature=view.signature(field);fb=rect(field)
    field.set("focused","true")
    check(v(root).form_field("",signature,True) is not None)
    field.set("text",ACTIVE)
    field.set("content-desc",NAME_HINT)
    reject(lambda:v(root).save_action(signature,fb))
    field.set("content-desc","")
    check(v(root).save_action(signature,fb)[0] is save)
    field.set("text","wrong");check(v(root).save_action(signature,fb) is None);field.set("text",ACTIVE)
    other=node(c,(500,500,550,550),focus=True,focusable=True)
    check(v(root).save_action(signature,fb) is None);c.remove(other)
    for pkg in (PKG,"foreign.synthetic"):
        other=node(c,(940,50,1000,90),pkg=pkg,click=True)
        check(v(root).save_action(signature,fb) is None);c.remove(other)
    header=v(root).parents[save];header.set("bounds","[0,0][1080,300]")
    check(v(root).save_action(signature,fb) is None);header.set("bounds","[0,0][1080,126]")

    # V2 exact unrelated form header and body under broad root: both local
    # predicates were independently valid but not one source Column.
    root,c,field,save=form(ACTIVE,True);view=v(root);signature=view.signature(field);fb=rect(field)
    check(view.save_action(signature,fb) is not None)
    body=view.parents[field];header=view.parents[save];outer=view.parents[header]
    outer.remove(body);c.append(body)
    check(v(root).form_field(ACTIVE,v(root).signature(field),True) is None)
    check(v(root).save_action(v(root).signature(field),fb) is None)
    # Separate wrapper with itself valid geometry but wrong direct source
    # sibling; a third source-unknown branch or foreign body also fails.
    for mode in ("nested_body","extra_branch","foreign_body","body_overlap","outer_content","foreign_outer"):
        root,c,field,save=form(ACTIVE,True);view=v(root)
        body=view.parents[field];header=view.parents[save];outer=view.parents[header]
        fb=rect(field)
        if mode=="nested_body":
            outer.remove(body);wrapper=node(outer,(0,126,1080,1450));wrapper.append(body)
        elif mode=="extra_branch":node(outer,(10,130,20,140))
        elif mode=="foreign_body":body.set("package","foreign.synthetic")
        elif mode=="body_overlap":body.set("bounds","[0,110][1080,1450]")
        elif mode=="outer_content":
            outer.remove(header);outer.remove(body);c.remove(outer);c.append(header);c.append(body)
        elif mode=="foreign_outer":outer.set("package","foreign.synthetic")
        try:
            v0=v(root);sig=v0.signature(field);result=v0.save_action(sig,fb)
        except Hold:pass
        else:check(result is None)
    # Focused exact field flags are invariant at each focused text/Save
    # witness, not merely checked at the original focus action.
    for flag,bad in (("enabled","false"),("clickable","false"),("focusable","false"),
                     ("checkable","true"),("scrollable","true")):
        root,c,field,save=form(ACTIVE,True);view=v(root);sig=view.signature(field);fb=rect(field)
        field.set(flag,bad)
        check(v(root).form_field(ACTIVE,sig,True) is None and v(root).save_action(sig,fb) is None)


    # V3 counterexamples: exact outer ACTIVE and focus did not establish
    # actual local descendant ownership/text/action. Each contradictory
    # descendant must reject before Save's physical admission.
    root,c,field,save=form(ACTIVE,True);view=v(root);sig=view.signature(field);fb=rect(field)
    child=node(field,(50,310,400,400))
    check(v(root).form_field(ACTIVE,sig,True) is not None and v(root).save_action(sig,fb) is not None)
    field.remove(child)
    for mode in ("other_text","other_desc","stale_hint","stale_hint_desc","foreign_child","clickable_child",
                 "focused_child","unknown_action","missing_text","missing_desc","malformed_bounds","outside_bounds","duplicate_active"):
        child=node(field,(50,310,400,400))
        if mode=="other_text":child.set("text","unrelated")
        elif mode=="other_desc":child.set("content-desc","unrelated")
        elif mode=="stale_hint":child.set("text",NAME_HINT)
        elif mode=="stale_hint_desc":child.set("content-desc",NAME_HINT)
        elif mode=="foreign_child":child.set("package","foreign.synthetic")
        elif mode=="clickable_child":child.set("clickable","true")
        elif mode=="focused_child":child.set("focused","true")
        elif mode=="unknown_action":child.set("clickable","unknown")
        elif mode=="missing_text":child.attrib.pop("text")
        elif mode=="missing_desc":child.attrib.pop("content-desc")
        elif mode=="malformed_bounds":child.set("bounds","[50,400][400,310]")
        elif mode=="outside_bounds":child.set("bounds","[20,310][400,400]")
        elif mode=="duplicate_active":child.set("text",ACTIVE)
        for fn in (lambda:v(root).form_field(ACTIVE,sig,True),lambda:v(root).save_action(sig,fb)):
            try:result=fn()
            except Hold:pass
            else:check(result is None)
        field.remove(child)
    check(v(root).save_action(sig,fb) is not None)

    # Exact envelope/parser negatives. No file or alternate dump method.
    root,c,_,_,_=inv(3)
    doc=DUMP_PREFIX+ET.tostring(root,encoding="utf-8")
    for suffix in DUMP_SUFFIX:check(dump_envelope(doc+suffix).tag=="hierarchy")
    for bad in (doc,doc+ DUMP_SUFFIX[0]+b"x",b"prefix"+doc+DUMP_SUFFIX[0],
                doc.replace(b"<hierarchy",b"<!DOCTYPE x><hierarchy",1)+DUMP_SUFFIX[0],
                doc+doc+DUMP_SUFFIX[0]):
        reject(lambda:dump_envelope(bad))
    top=b"  topResumedActivity=ActivityRecord{123abc u0 cn.levanll.inventory/.MainActivity t5}\n"
    current=(b"WINDOW MANAGER DISPLAY CONTENTS (dumpsys window displays)\n"
             b"  Display: mDisplayId=0\n  mCurrentFocus=Window{45abc u0 cn.levanll.inventory/.MainActivity}\n")
    check(window_identity(top,True)==("123abc","5") and window_identity(current,False)==("45abc",))
    for raw,istop in ((top+top,True),(top.replace(b"u0",b"u1"),True),
                      (current.replace(b"45abc",b"unknown"),False),(current+current,False),
                      (current.replace(b"mDisplayId=0",b"mDisplayId=1"),False)):
        reject(lambda:window_identity(raw,istop))

    for extra in (b"  top ResumedActivity=ActivityRecord{ab u0 foreign.synthetic/.Other t9}\n",
                  b"  topResumedActivityX=ActivityRecord{ab u0 foreign.synthetic/.Other t9}\n",
                  b"  topResumed\n  Activity=ActivityRecord{ab u0 foreign.synthetic/.Other t9}\n",
                  b"  TOPRESUMEDACTIVITY=ActivityRecord{ab u0 foreign.synthetic/.Other t9}\n",
                  b"  prefix top ResumedActivity=ActivityRecord{ab u0 foreign.synthetic/.Other t9}\n",
                  b"  prefix topResumed\n Activity=ActivityRecord{ab u0 foreign.synthetic/.Other t9}\n",
                  b"  prefix topResumedActivit\n y=ActivityRecord{ab u0 foreign.synthetic/.Other t9}\n",
                  b"  prefix top\n\n ResumedActivity=ActivityRecord{ab u0 foreign.synthetic/.Other t9}\n"):
        reject(lambda:window_identity(top+extra,True))
    for extra in (b"  m CurrentFocus=Window{ab u0 foreign.synthetic/.Other}\n",
                  b"  mCurrentFocusX=Window{ab u0 foreign.synthetic/.Other}\n",
                  b"  mCurrent\n  Focus=Window{ab u0 foreign.synthetic/.Other}\n",
                  b"  prefix mCurrent\n  Focus=Window{ab u0 foreign.synthetic/.Other}\n",
                  b"  prefix mCurrentFoc\n  us=Window{ab u0 foreign.synthetic/.Other}\n"):
        reject(lambda:window_identity(current+extra,False))
    check(window_identity(top.replace(b"\n",b"\r\n"),True)==("123abc","5"))

    # Actual strict action method: each fresh view pin and final owner must
    # match; one command only after all, no retry if the command fails.
    for mode in ("ok","second_window","third_geometry","final_owner","sticky","command_fail"):
        device=Device(Path("/fixture"));trace=[];error=CleanupHold("private synthetic")
        root,c,region,row,plus=inv(3);views=[v(root)]
        for i in (1,2):
            r,cc,rg,rr,pp=inv(3)
            window=(("other","task"),("win",)) if mode=="second_window" and i==1 else views[0].window
            if mode=="third_geometry" and i==2:pp.set("bounds","[790,340][900,490]")
            views.append(View(r,window))
        device.wait=lambda finder:(views[0],finder(views[0]))
        def snapshot(deadline):
            trace.append("snapshot")
            if mode=="sticky":raise error
            return views[trace.count("snapshot")]
        device.snapshot=snapshot
        device.offline=lambda *a:trace.append("offline")
        device.current=lambda *a:trace.append("current") or ((("other","task"),("win",)) if mode=="final_owner" else views[0].window)
        def raw(*args,**kw):
            trace.append(("raw",args))
            if mode=="command_fail":raise Hold()
            return b""
        device.raw=raw
        with contextlib.redirect_stdout(io.StringIO()) as output:
            try:device.tap(lambda w:w.row(3,True),"SYNTHETIC_ACTION")
            except CleanupHold as exc:check(mode=="sticky" and exc is error)
            except Hold:check(mode not in ("ok","sticky"))
            else:check(mode=="ok")
        commands=[x for x in trace if isinstance(x,tuple)]
        check(len(commands)==(1 if mode in ("ok","command_fail") else 0))
        if commands:check(commands[0]==("raw",("shell","input","tap","840","415")))
        check("private synthetic" not in output.getvalue())


    # Actual fixed old form text sequence, using inert real View predicates
    # with exact same owner before focus, before text and before Save.
    for mode in ("ok","focus_owner_changed","last_owner_changed","text_readback_changed","save_owner_changed","sticky"):
        device=Device(Path("/fixture"));trace=[];error=CleanupHold("private synthetic")
        owner=(("act","task"),("win",));other=(("newact","task"),("newwin",))
        def form_view(value="",focused=False,window=owner):
            root,c,field,save=form(value,focused);return View(root,window)
        def tap(finder,label):
            trace.append(("admit",label))
            if label=="OLD_NAME_FOCUS":current=form_view()
            else:current=form_view(ACTIVE,True,other if mode=="save_owner_changed" else owner)
            r=finder(current);check(r is not None)
            trace.append(("tap",label));return r[1]
        def stable(finder):
            if mode=="sticky":raise error
            after_text=any(x[0]=="raw" for x in trace)
            current=form_view("wrong" if after_text and mode=="text_readback_changed" else ACTIVE if after_text else "",
                              True,other if not after_text and mode=="focus_owner_changed" else owner)
            result=finder(current);check(result is not None);return result
        device.tap=tap;device.stable=stable
        device.snapshot=lambda deadline:form_view("",True,other if mode=="last_owner_changed" else owner)
        device.current=lambda *a:owner
        device.offline=lambda *a:None
        def raw(*args,**kw):trace.append(("raw",args));return b""
        device.raw=raw
        with contextlib.redirect_stdout(io.StringIO()) as output:
            try:device.type_name()
            except CleanupHold as exc:check(mode=="sticky" and exc is error)
            except Hold:check(mode not in ("ok","sticky"))
            else:check(mode=="ok")
        commands=[x for x in trace if x[0]=="raw"]
        check(commands==([("raw",("shell","input","text",ACTIVE))] if mode in ("ok","text_readback_changed","save_owner_changed") else []))
        check(("tap","OLD_SAVE") in trace if mode=="ok" else ("tap","OLD_SAVE") not in trace)
        check("private synthetic" not in output.getvalue())

    # Exact high-level representative lane ordering and one candidate plus.
    # Stub effects only; no actual APK/device or private data.
    dev=Device(Path("/fixture"));trace=[]
    def record(name,*args):trace.append((name,*args))
    dev.preflight=lambda:record("preflight")
    dev.full_witness=lambda *a:record("full",*a)
    dev.install=lambda apk,replace:record("install",apk.name,replace)
    dev.installed=lambda p,code:record("installed",code)
    dev.launch=lambda restart=False:record("launch",restart)
    dev.stable=lambda finder:record("stable")
    dev.tap=lambda finder,label:record("tap",label)
    dev.type_name=lambda:record("name")
    dev.row_stable=lambda qty:record("row",qty)
    dev.installer=lambda:record("installer") or "fixed"
    dev.offline=lambda *a:record("offline")
    dev.owned_app=lambda *a:record("owned")
    def unexpected_snapshot(deadline):raise AssertionError("no optional history snapshot")
    dev.snapshot=unexpected_snapshot
    with patch.dict(globals(),{"expect_file":lambda *a:record("file")}),contextlib.redirect_stdout(io.StringIO()) as output:
        dev.upgrade({"old":OLD_PROFILES[10],"new":NEW_PROFILE})
    check([x for x in trace if x[0]=="install"]==[("install","old.apk",False),("install","signed.apk",True)])
    check([x for x in trace if x[0]=="tap"]==[("tap","OLD_LANGUAGE_EN"),("tap","OLD_ADD_FORM"),
          ("tap","OLD_PLUS_1"),("tap","OLD_PLUS_2"),("tap","CANDIDATE_PLUS")])
    check([x for x in trace if x[0]=="row"]==[("row",1),("row",2),("row",3),("row",3),("row",3),("row",3),("row",4),("row",4)])
    check("PRIMARY_CONTINUITY=UI_QTY3_TO_4_SAME_UID_RESTART" in output.getvalue() and "TERMINAL=REPRESENTATIVE_UI_ONLY_NO_HISTORY_NO_TYPED_NO_PUBLICATION" in output.getvalue() and "HISTORY_OPEN" not in output.getvalue())


    # Actual ordinary-shell installed APK method: exact user0 package path,
    # exact version, same stat/path/UID and complete bytes hash. Manifest nondebug
    # and signer are verified separately by identity() before any install.
    payload=b"synthetic-installed-public-apk"
    profile={"version":"1.4.5","signed_bytes":len(payload),"signed_sha256":hashlib.sha256(payload).hexdigest()}
    path="/data/app/~~synthetic/cn.levanll.inventory-synthetic/base.apk"
    for mode in ("ok","permission_flags","no_flags","duplicate_version","wrong_version","multiple_paths","wrong_path","digest","short_bytes","uid_drift","stat_drift","read_sticky"):
        dev=Device(Path("/fixture"));trace=[];stats=[0];err=CleanupHold("private synthetic")
        dev.uid=10001
        dev.preapp_owner=lambda *a:trace.append(("owner",))
        dev.uid_now=lambda *a:10002 if mode=="uid_drift" else 10001
        def raw(*args,**kw):
            trace.append(args)
            if args==("shell","dumpsys","package",PKG):
                return ((b"Permissions:\n    flags=0x0\n" if mode=="permission_flags" else b"")
                        +b"  versionCode="+(b"10" if mode=="wrong_version" else b"11")
                        +b" minSdk=24 targetSdk=34\n  versionName=1.4.5\n"
                        +(b"" if mode=="no_flags" else b"  flags=[ HAS_CODE ]\n")
                        +(b"  versionCode=11\n" if mode=="duplicate_version" else b""))
            if args==("shell","pm","path","--user","0",PKG):
                return ("package:"+("/data/app/../base.apk" if mode=="wrong_path" else path)+"\n"+("package:"+path+"\n" if mode=="multiple_paths" else "")).encode()
            if args[0:2]==("exec-out","head"):
                check(args==("exec-out","head","-c",str(len(payload)+1),path))
                if mode=="read_sticky":raise err
                return b"X"*len(payload) if mode=="digest" else payload[:-1] if mode=="short_bytes" else payload
            check(len(args)==2 and args[0]=="shell" and args[1].startswith("if [ -L "+path+" ]") and "stat -c %s:%u:%g:%a:%Y:%i "+path in args[1])
            stats[0]+=1
            return (path+"\n"+str(len(payload))+":1000:1000:644:1:"+str(2 if mode=="stat_drift" and stats[0]>1 else 1)+"\n").encode()
        dev.raw=raw
        with contextlib.redirect_stdout(io.StringIO()) as output:
            try:dev.installed(profile,11)
            except CleanupHold as exc:check(mode=="read_sticky" and exc is err)
            except Hold:check(mode not in ("ok","permission_flags","no_flags","read_sticky"))
            else:check(mode in ("ok","permission_flags","no_flags"))
        reads=[x for x in trace if x[:2]==("exec-out","head")]
        check(len(reads)==(1 if mode in ("ok","permission_flags","no_flags","digest","short_bytes","stat_drift","read_sticky") else 0))
        if mode in ("digest","short_bytes","read_sticky"):check(trace[-1]==reads[0] and stats[0]==1)
        check(("INSTALLED_BYTES_UID=EXACT" in output.getvalue())==(mode in ("ok","permission_flags","no_flags")))
        check("synthetic" not in output.getvalue())
    # Exact existing host manifest/certificate gate: any positive installed
    # byte identity is meaningful only after both host identity calls pass.
    for mode in ("ok","bad_cert","debug_manifest","bad_package","bad_version","bad_digest"):
        p=NEW_PROFILE
        cert=p["cert_sha256"]
        sig="Verifies\nNumber of signers: 1\nVerified using v2 scheme (APK Signature Scheme v2): true\nSigner #1 certificate SHA-256 digest: "+("0"*64 if mode=="bad_cert" else cert)+"\n"
        badge=("package: name='"+("cn.synthetic" if mode=="bad_package" else PKG)+"' versionCode='"+("10" if mode=="bad_version" else "11")+"' versionName='1.4.5'\nsdkVersion:'24'\ntargetSdkVersion:'34'\n"+("application-debuggable\n" if mode=="debug_manifest" else ""))
        def fake_run(args):
            return badge if str(args[0]).endswith("aapt") else sig
        def fake_fingerprint(path):
            return ("0"*64 if mode=="bad_digest" else p["signed_sha256"],p["signed_bytes"])
        with patch.dict(globals(),{"run":fake_run,"fingerprint":fake_fingerprint}),patch.dict(os.environ,{"ANDROID_SDK_ROOT":"/fixture/SDK"}),contextlib.redirect_stdout(io.StringIO()):
            if mode=="ok":identity(Path("/fixture/signed.apk"),p,"new")
            else:reject(lambda:identity(Path("/fixture/signed.apk"),p,"new"))
    for replace in (False,True):
        for result in (b"Success\n",b"Performing Streamed Install\nSuccess\n",b"Success\nError\n",b""):
            dev=Device(Path("/fixture"));trace=[]
            dev.offline=lambda *a:trace.append(("offline",))
            dev.owned_app=lambda *a:trace.append(("owner",))
            dev.preapp_owner=lambda *a:trace.append(("shell_owner",))
            dev.uid_now=lambda *a:10001
            dev.raw=lambda *args,**kw:trace.append(args) or result
            with contextlib.redirect_stdout(io.StringIO()):
                try:dev.install(Path("/fixture/apk"),replace)
                except Hold:check(result not in (b"Success\n",b"Performing Streamed Install\nSuccess\n"))
                else:check(result in (b"Success\n",b"Performing Streamed Install\nSuccess\n"))
            commands=[x for x in trace if x[0]=="install"]
            check(commands==[("install","-r","/fixture/apk") if replace else ("install","/fixture/apk")])
    check(uid_category("2000\n")=="SHELL" and uid_category("0\n")=="OTHER")

    # Actual outer compiled terminal handler in isolated inert children.
    # Sticky and unexpected interruptions must retain exit3 even if stdout
    # fails; ordinary safe HOLD and success keep prior terminal statuses.
    import marshal,base64
    functions=(emit,sticky_emit,run_main)
    definitions=[(fn.__name__,base64.b64encode(marshal.dumps(fn.__code__)).decode("ascii")) for fn in functions]
    child="""import os,sys,base64,marshal,types
class Hold(Exception):pass
class CleanupHold(Hold):pass
class TransportCleanupHold(Hold):pass
PHASE='TEST'
for name,code in """+repr(definitions)+""":
    globals()[name]=types.FunctionType(marshal.loads(base64.b64decode(code)),globals(),name)
mode=sys.argv[1]
def main():
    if mode=='normal':return
    if mode=='ordinary':raise Hold()
    if mode=='transport':raise TransportCleanupHold()
    if mode=='unexpected':raise KeyboardInterrupt()
    raise CleanupHold()
if mode=='broken':
    def print(*args,**kw):raise OSError('private synthetic output')
elif mode=='closed':
    os.close(1)
sys.exit(run_main())
"""
    for mode,rc,out in (
        ("normal",0,b""),("ordinary",2,b"QA_INVENTORY_UI_ONLY_HOLD=TEST\n"),
        ("sticky",3,b"QA_INVENTORY_UI_ONLY_HOLD=CLEANUP_UNCONFIRMED\n"),
        ("transport",3,b"QA_INVENTORY_UI_ONLY_HOLD=CLEANUP_UNCONFIRMED\n"),
        ("unexpected",3,b"QA_INVENTORY_UI_ONLY_HOLD=UNEXPECTED_TERMINAL_UNCONFIRMED\n"),
        ("broken",3,b""),("closed",3,b"")):
        response=bounded_run([sys.executable,"-c",child,mode],timeout=10,stdout_cap=4096,stderr_cap=4096)
        check(response.returncode==rc and response.stdout==out and response.stderr==b"")
    emit("SOURCE_SELF_TEST")


def main():
    if sys.argv[1:]==["self-test"]:self_test();return
    check(len(sys.argv)==6 or len(sys.argv)==8)
    action,pins,root_arg=sys.argv[1:4]
    check(action in ("fetch","smoke"))
    extra=sys.argv[4:]
    check(extra==["--legacy","10"] if action=="fetch" else extra==["--serial",SERIAL,"--legacy","10"])
    check(os.environ.get("GITHUB_ACTIONS")=="true" and os.environ.get("GITHUB_REPOSITORY")==REPO
          and os.environ.get("GITHUB_RUN_ATTEMPT")=="1" and os.environ.get("GITHUB_EVENT_NAME")=="push"
          and os.environ.get("RUNNER_ENVIRONMENT")=="github-hosted" and os.environ.get("RUNNER_OS")=="Linux"
          and os.environ.get("RUNNER_ARCH")=="X64" and os.getuid()!=0
          and os.environ.get("GITHUB_REF")=="refs/heads/qa/inventory-original-v145-signed-ordinary-shell-ui-20261231-v6")
    check(pins==".github/qa/original-v145-signed-feature-pins.json")
    p=load_pins(pins,10)
    root=Path(root_arg)
    check(root.is_absolute() and root.resolve(strict=True)==root and root.is_dir() and not root.is_symlink()
          and root.name.startswith("inventory-original-upgrade-10-") and root.parent==Path(os.environ["RUNNER_TEMP"]))
    if action=="fetch":
        fetch(p,root);return
    check(all(k not in os.environ for k in ("QA_READ_TOKEN","GH_TOKEN","GITHUB_TOKEN")))
    sdk=Path(os.environ["ANDROID_SDK_ROOT"])
    check(sdk.is_absolute() and sdk.resolve(strict=True)==sdk and sdk.is_dir())
    import shutil
    adb=sdk/"platform-tools/adb"
    for tool in (adb,sdk/"build-tools/34.0.0/apksigner",sdk/"build-tools/34.0.0/aapt"):
        check(tool.is_file() and not tool.is_symlink() and tool.resolve(strict=True)==tool and os.access(tool,os.X_OK))
    check(shutil.which("adb")==str(adb))
    for file in (root/"old.apk",root/"signed.apk"):
        check(file.is_file() and not file.is_symlink() and file.resolve(strict=True)==file)
    dev=Device(root);dev.root_owned()
    identity(root/"old.apk",p["old"],"old")
    identity(root/"signed.apk",p["new"],"new")
    dev.upgrade(p)

def run_main():
    # Fixed diagnostics only. Sticky command/transport errors and unexpected
    # interruptions must never become an ordinary exit or leak traceback.
    try:
        try:main()
        except (CleanupHold,TransportCleanupHold):raise
        except Exception as exc:
            if PHASE=="DRAFT_ASSET":
                if isinstance(exc,urllib.error.HTTPError):status=draft_http_error(exc)
                elif isinstance(exc,urllib.error.URLError):status="TRANSPORT_ERROR"
                elif isinstance(exc,Hold):status="PIN_OR_POLICY_MISMATCH"
                else:status="UNEXPECTED_ERROR"
                fetch_diagnostic(status)
            emit("HOLD",PHASE)
            return 2
        else:return 0
    except (CleanupHold,TransportCleanupHold):
        try:sticky_emit("HOLD","CLEANUP_UNCONFIRMED")
        finally:os._exit(3)
    except BaseException:
        try:sticky_emit("HOLD","UNEXPECTED_TERMINAL_UNCONFIRMED")
        finally:os._exit(3)

if __name__=="__main__":
    sys.exit(run_main())
