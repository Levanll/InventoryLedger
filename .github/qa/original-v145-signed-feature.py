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
        search_diag(self,"CURRENT_OWNER_ENTRY")
        self.owner_now()
        search_diag(self,"CURRENT_OWNER_RETURNED")
        resumed,focus=self.activity_window()
        search_diag(self,"CURRENT_WINDOW_RETURNED")
        check(resumed and all(self.exact_component(l) for l in resumed))
        search_diag(self,"CURRENT_RESUMED_EXACT")
        check(len(focus)==1 and self.exact_component(focus[0]))
        search_diag(self,"CURRENT_FOCUS_EXACT")

    def snapshot(self):
        search_diag(self,"SNAPSHOT_CURRENT_PRE")
        self.current()
        search_diag(self,"SNAPSHOT_REMOVE_ENTRY")
        self.shell("rm", "-f", self.dumpfile)
        search_diag(self,"SNAPSHOT_DUMP_ENTRY")
        out = self.shell("uiautomator", "dump", self.dumpfile, timeout=25)
        check("dumped to:" in out.lower())
        search_diag(self,"SNAPSHOT_DUMP_EXACT")
        raw = self.shell("head","-c",str(2*1024*1024+1),self.dumpfile)
        search_diag(self,"SNAPSHOT_READ_RETURNED")
        check("<!DOCTYPE" not in raw and "<!ENTITY" not in raw)
        root = ET.fromstring(raw)
        check(root.tag == "hierarchy")
        nodes = list(root.iter("node"))
        check(0<len(nodes)<=10000 and any(n.get("package") == self.pkg for n in nodes))
        search_diag(self,"SNAPSHOT_SHAPE_EXACT")
        self.current()
        search_diag(self,"SNAPSHOT_CURRENT_POST_EXACT")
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
            search_diag(self,"WAIT_SNAPSHOT_ENTRY")
            try:
                root = self.snapshot()
            except CleanupHold:
                search_diag(self,"WAIT_SNAPSHOT_CLEANUP_HOLD")
                raise
            except Hold:
                search_diag(self,"WAIT_SNAPSHOT_HOLD")
                time.sleep(0.6)
                continue
            search_diag(self,"WAIT_PREDICATE_ENTRY")
            try:result = predicate(root)
            except CleanupHold:
                search_diag(self,"WAIT_PREDICATE_CLEANUP_HOLD");raise
            except Hold:
                search_diag(self,"WAIT_PREDICATE_HOLD");raise
            if result is not None and result is not False:
                search_diag(self,"WAIT_PREDICATE_ACCEPT")
                return result
            search_diag(self,"WAIT_PREDICATE_REJECT")
            time.sleep(0.6)
        search_diag(self,"WAIT_DEADLINE_HOLD")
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
        def read(*argv):
            # Same four fixed argv, order, default timeout and pipe caps as
            # the former run() path. Check raw rc/stderr before strict decode.
            try:
                result=bounded_run(["adb","-s",self.serial,"shell",*argv],30)
            except CleanupHold:
                raise
            except Hold:
                raise OfflineMalformed() from None
            if result.returncode!=0 or result.stderr:
                raise OfflineMalformed()
            try:
                return result.stdout.decode("utf-8",errors="strict")
            except UnicodeDecodeError:
                raise OfflineMalformed() from None
        wifi=read("cmd","wifi","status")
        network=read("dumpsys","connectivity")
        air=read("settings","get","global","airplane_mode_on")
        mobile=read("settings","get","global","mobile_data")
        # Only canonical but not-yet-offline values may reach the existing
        # bounded convergence loop. Malformed/readback errors never retry.
        check(exact_offline_state(air,mobile,wifi,network))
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

    def preapp_command(self,label,argv,deadline=None,timeout=15,cap=65536):
        # Exact no-app provider command bounds; fixed labels only.
        print("QA_SIGNED_ESSENTIAL_PREFLIGHT_STAGE="+label,flush=True)
        if deadline is not None:
            timeout=min(timeout,deadline-time.monotonic())
            if timeout<=0:raise OfflineMalformed()
        try:
            result=bounded_run(argv,timeout,cap,min(cap,65536))
        except CleanupHold:
            print("QA_SIGNED_ESSENTIAL_PREFLIGHT_COMMAND=HOLD_CLEANUP_UNCONFIRMED",flush=True)
            raise
        except Hold as exc:
            reason={"COMMAND_WATCHDOG":"TIMEOUT","COMMAND_BYTE_BOUND":"OUTPUT_CAP",
                    "COMMAND_RESIDUAL_SESSION":"RESIDUAL_SESSION"}.get(str(exc),"HOLD_OTHER")
            print("QA_SIGNED_ESSENTIAL_PREFLIGHT_COMMAND="+reason,flush=True)
            raise OfflineMalformed() from None
        if result.returncode!=0 or result.stderr:
            print("QA_SIGNED_ESSENTIAL_PREFLIGHT_COMMAND="+("NONZERO" if result.returncode!=0 else "STDERR_PRESENT"),flush=True)
            raise OfflineMalformed()
        if deadline is not None and time.monotonic()>=deadline:
            print("QA_SIGNED_ESSENTIAL_PREFLIGHT_COMMAND=DEADLINE",flush=True)
            raise OfflineMalformed()
        try:
            text=result.stdout.decode("utf-8",errors="strict")
        except UnicodeDecodeError:
            print("QA_SIGNED_ESSENTIAL_PREFLIGHT_COMMAND=INVALID_UTF8",flush=True)
            raise OfflineMalformed() from None
        print("QA_SIGNED_ESSENTIAL_PREFLIGHT_COMMAND=ZERO_EMPTY_STDERR",flush=True)
        return text

    def preapp_shell(self,label,*args,deadline=None,cap=65536):
        return self.preapp_command(label,["adb","-s",self.serial,"shell",*args],deadline,cap=cap)

    def preapp_owner(self,deadline=None,uid="2000"):
        # Same exact host-PID, serial and owned AVD bracket as owner_now,
        # with strict command bounds/current-user/shell UID witnesses.
        check(uid in ("2000","0"))
        self.host_pid_owned()
        def rows(label):
            text=self.preapp_command(label,["adb","devices"],deadline,10,4096)
            lines=text.splitlines()
            check(lines and lines[0]=="List of devices attached")
            check([x.split() for x in lines[1:] if x.strip()]==[[self.serial,"device"]])
        rows("SERIAL_PRE")
        avd=os.environ.get("QA_OWNED_AVD","")
        check(avd=="inventory-original-"+re.sub("[^A-Za-z0-9]","",self.work.name))
        text=self.preapp_command("AVD",["adb","-s",self.serial,"emu","avd","name"],deadline,10,4096)
        check(text.splitlines()==[avd,"OK"])
        rows("SERIAL_POST");self.host_pid_owned()
        check(scalar(self.preapp_shell("SHELL_UID","id","-u",deadline=deadline,cap=64),(uid,))==uid)
        print("QA_SIGNED_ESSENTIAL_PREFLIGHT_UID="+("SHELL" if uid=="2000" else "ROOT"),flush=True)
        check(scalar(self.preapp_shell("CURRENT_USER","am","get-current-user",deadline=deadline,cap=64),("0",))=="0")
        print("QA_SIGNED_ESSENTIAL_PREFLIGHT_CURRENT_USER=ZERO",flush=True)
        if deadline is not None:check(time.monotonic()<deadline)
        print("QA_SIGNED_ESSENTIAL_PREFLIGHT_OWNER=PASS",flush=True)

    def preapp_sample(self,deadline):
        self.preapp_owner(deadline)
        air=self.preapp_shell("AIRPLANE_READ","settings","get","global","airplane_mode_on",deadline=deadline,cap=64)
        mobile=self.preapp_shell("MOBILE_READ","settings","get","global","mobile_data",deadline=deadline,cap=64)
        wifi=self.preapp_shell("WIFI_READ","cmd","wifi","status",deadline=deadline,cap=4096)
        network=self.preapp_shell("DEFAULT_NETWORK_READ","dumpsys","connectivity",deadline=deadline,cap=2*1024*1024)
        self.preapp_owner(deadline)
        kinds=(binary(air),binary(mobile),wifi_kind(wifi),default_kind(network))
        for label,value in zip(("AIRPLANE","MOBILE_DATA","WIFI","DEFAULT_NETWORK"),kinds):
            print("QA_SIGNED_ESSENTIAL_PREFLIGHT_READBACK_"+label+"="+value,flush=True)
        return exact_offline_state(air,mobile,wifi,network)

    def preapp_configure_offline(self):
        self.preapp_owner()
        for label,args in (
            ("CONFIG_AIRPLANE",("cmd","connectivity","airplane-mode","enable")),
            ("CONFIG_WIFI",("svc","wifi","disable")),
            ("CONFIG_DATA",("svc","data","disable")),
            ("CONFIG_GLOBAL_MOBILE_DATA",("settings","put","global","mobile_data","0"))):
            self.preapp_owner()
            self.preapp_shell(label,*args)
            print("QA_SIGNED_ESSENTIAL_PREFLIGHT_"+label+"=PASS",flush=True)
        # Same shared absolute45s and two sample convergence as no-app.
        deadline=time.monotonic()+45
        prior=None
        while True:
            check(time.monotonic()<deadline)
            stable=self.preapp_sample(deadline)
            observed=time.monotonic();check(observed<deadline)
            if stable:
                if prior is not None and observed-prior>=.5:
                    print("QA_SIGNED_ESSENTIAL_PREFLIGHT_OFFLINE_STABLE=TWO",flush=True)
                    return
                prior=observed
            else:prior=None
            check(time.monotonic()+.5<deadline)
            time.sleep(.5)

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
        self.preapp_configure_offline()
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
        self.preapp_owner(uid="2000")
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
                except CleanupHold:
                    raise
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
        self.preapp_owner(uid="0")
        print("QA_SIGNED_FEATURE_ROOT_POST_OWNER=PASS",flush=True)
        stage("FINAL_OFFLINE_SETTLE")
        end=time.monotonic()+15
        while True:
            try:
                self.offline(); break
            except CleanupHold:
                raise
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
        label=f"Count physical stock: {ACTIVE}, recorded {qty} pcs"
        count=self.unique_node(root,label,"content-desc")
        if count is None:
            return None
        plus=self.target(root,f"Add stock: {ACTIVE}","content-desc")
        names=self.text(root,ACTIVE)
        matches=[]
        for name in names:
            scope=self.common_scope(root,[name,count,plus])
            if scope is not None and scope.get("scrollable")!="true":
                match=plus if action else scope
                if match not in matches:
                    matches.append(match)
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
        # Same fixed existing read-only adb argv, timeout and pipe bounds.
        # Do not normalize whitespace stderr or decode invalid stdout.
        out=bounded_run(["adb","-s",self.serial,"shell","dumpsys","package","installs"],30)
        check(out.returncode==0 and not out.stderr)
        return installer_session_receipt(out.stdout.decode("utf-8",errors="strict"))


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

SEARCH_PLACEHOLDER="Name/spec/full barcode"
SEARCH_FLAGS=("clickable","long-clickable","checkable","scrollable","focusable","focused")


def search_ime_shown(raw,device=None):
    # Same exact Android 14 r1/r53 canonical parser. Observations classify
    # this already-captured string only; no new read, raw line/value, or
    # acceptance of a noncanonical/global ambiguous witness.
    observed=reserved_lines(raw,"minputshown")
    if observed==["<malformed_reserved_header>"]:
        # Same prior reserved_lines early rejects, in their exact order.
        # The final category means its partial reserved-key rejection, not a
        # reconstruction of any actual malformed line.
        if type(raw) is not str:search_diag(device,"IME_RAW_TYPE_REJECT")
        elif any((ord(c)<32 and c not in "\t\n\r") or 127<=ord(c)<=159 or c in "\u2028\u2029" for c in raw):
            search_diag(device,"IME_RAW_CONTROL_REJECT")
        elif "\r" in raw and ("\r" in raw.replace("\r\n","") or "\n" in raw.replace("\r\n","")):
            search_diag(device,"IME_RAW_FRAMING_REJECT")
        else:search_diag(device,"IME_RESERVED_PARTIAL_REJECT")
    else:
        search_diag(device,"IME_RAW_FRAMING_"+("CRLF" if "\r" in raw else "LF" if "\n" in raw else "NO_EOL"))
        if not observed:search_diag(device,"IME_RESERVED_ZERO")
        elif len(observed)==1:
            search_diag(device,"IME_RESERVED_SINGLE_CANONICAL" if observed[0] in ("mInputShown=true","mInputShown=false")
                        else "IME_RESERVED_SINGLE_NONCANONICAL")
        else:
            if all(x in ("mInputShown=true","mInputShown=false") for x in observed):
                search_diag(device,"IME_RESERVED_MULTIPLE_BOOLEAN_CONFLICT" if len(set(observed))>1
                            else "IME_RESERVED_MULTIPLE_SAME_BOOLEAN")
            else:search_diag(device,"IME_RESERVED_MULTIPLE_NONCANONICAL")
    if observed not in (["mInputShown=true"],["mInputShown=false"]):raise Hold()
    lines=raw.replace("\r\n","\n").split("\n")
    canonical="  "+observed[0]
    exact_count=lines.count(canonical)
    search_diag(device,"IME_CANONICAL_LINE_"+("ZERO" if not exact_count else "ONE" if exact_count==1 else "MULTIPLE"))
    check(exact_count==1)
    tokens=[line for line in lines if "minputshown" in re.sub(r"[^a-z0-9]","",line.casefold())]
    search_diag(device,"IME_GLOBAL_TOKEN_"+("ZERO" if not tokens else "ONE" if len(tokens)==1 else "MULTIPLE"))
    token_exact=tokens==[canonical]
    search_diag(device,"IME_GLOBAL_TOKEN_EXACT_"+("YES" if token_exact else "NO"))
    check(token_exact)
    return observed[0]=="mInputShown=true"


def search_stage(label):
    if PHASE in ("ESSENTIAL_POST_WRITE_EXACT_DELTA","ESSENTIAL_POST_WRITE_RESTART_EQUAL"):
        print("QA_SIGNED_ESSENTIAL_SEARCH_STAGE="+label,flush=True)


def search_diag_emit(state,line):
    # A new optional diagnostic output cannot mask an already pending sticky
    # command cleanup exception. No raw output error, retry or new effect.
    if state.get("output_failed"):return
    try:print(line,flush=True)
    except Exception:state["output_failed"]=True


def search_diag_stage(device,label):
    # V10-added phase markers are optional diagnostics too. The original
    # V9 search_stage call sites retain their exact prior behavior.
    state=getattr(device,"_search_diagnostics",None)
    if state is not None:
        search_diag_emit(state,"QA_SIGNED_ESSENTIAL_SEARCH_STAGE="+label)


def search_diag(device,label):
    # All call sites use fixed enums only, never data, values, coordinates,
    # query prefixes, identifiers, exception text, or actual timestamps.
    state=getattr(device,"_search_diagnostics",None)
    if state is None:return
    state["last"]=label
    if label.startswith(("FIELD_","GLOBAL_FOCUS_","FILLED_")):state["field"]=label
    if label.startswith(("SNAPSHOT_","CURRENT_","WAIT_SNAPSHOT_")):state["snapshot"]=label
    if label.startswith("IME_"):state["ime"]=label
    if state["count"]<128:
        search_diag_emit(state,"QA_SIGNED_ESSENTIAL_SEARCH_DIAG="+label)
        state["count"]+=1
    elif state["count"]==128:
        search_diag_emit(state,"QA_SIGNED_ESSENTIAL_SEARCH_DIAG=OUTPUT_CAPPED")
        state["count"]+=1


def search_diag_pin(device,prefix,a,b):
    # Pure already captured witness comparison; no locator or geometry read.
    if (type(a) is tuple and len(a)==2 and type(b) is tuple and len(b)==2):
        search_diag(device,prefix+"_LOCATOR_"+("YES" if a[0]==b[0] else "NO"))
        search_diag(device,prefix+"_BOUNDS_"+("YES" if a[1]==b[1] else "NO"))
    else:search_diag(device,prefix+"_WITNESS_UNAVAILABLE")


def post_write_stage(label):
    # All callers use fixed source labels; no actual data, locator, time,
    # identifier, coordinate, hierarchy, exception, or command output.
    if PHASE=="ESSENTIAL_POST_WRITE_EXACT_DELTA":
        print("QA_SIGNED_ESSENTIAL_POST_WRITE_STAGE="+label,flush=True)


def post_write_condition(label,condition):
    if PHASE=="ESSENTIAL_POST_WRITE_EXACT_DELTA":
        print("QA_SIGNED_ESSENTIAL_POST_WRITE_"+label+"="+("YES" if condition else "NO"),flush=True)
    return condition


def post_write_delta_evidence(before,after,expected,item,new,changed):
    # Already captured in-memory typed witnesses only, no more device/data
    # reads or writes. Classification is diagnostic, never substitutes for
    # the complete V6 equality predicate below.
    if PHASE!="ESSENTIAL_POST_WRITE_EXACT_DELTA":return
    try:
        for label,key in (("SCHEMA","schema"),("META","meta"),("PREFS","prefs")):
            post_write_condition(label+"_EXACT",key in expected and key in after and expected[key]==after[key])
        a=after["data"];b=before["data"];e=expected["data"]
        post_write_condition("ACTIVE_ITEM_EXACT",tuple(changed)==new)
        post_write_condition("PEER_ITEMS_EXACT",
            tuple(r for r in b["item"] if r!=item)==tuple(r for r in a["item"] if r!=new))
        for label,key in (("ITEM_ROWS","item"),("STOCK_RECORD_ROWS","stock_record"),
                          ("SEQUENCES","sqlite_sequence"),("CATEGORY_ROWS","category"),
                          ("CATEGORY_RULE_ROWS","category_rule"),("FORM_MEMO_ROWS","form_memo"),
                          ("BARCODE_MEMO_ROWS","barcode_memo"),("ROOM_METADATA","room_master_table"),
                          ("ANDROID_METADATA","android_metadata")):
            post_write_condition(label+"_EXACT",key in e and key in a and e[key]==a[key])
        post_write_condition("ALL_TYPED_EQUAL",expected==after)
    except Exception:
        # An unavailable classification does not replace the original check.
        post_write_stage("TYPED_DIAGNOSTIC_UNAVAILABLE")


def expected_plus(before,after,lower,upper):
    import copy
    post_write_stage("EXPECTED_COPY")
    expected=copy.deepcopy(before)
    post_write_stage("BASELINE_ACTIVE_ITEM")
    item=find_item(before,ACTIVE)
    cols=TABLES["item"]; rc=TABLES["stock_record"]
    check(post_write_condition("BASELINE_QUANTITY_EXACT",atom(item,cols,"quantity")==3))
    old_id=atom(item,cols,"id")
    post_write_stage("AFTER_ACTIVE_ITEM")
    new=find_item(after,ACTIVE)
    post_write_stage("DELTA_TIMESTAMP_CHECK")
    now=atom(new,cols,"updated_at")
    check(post_write_condition("DELTA_TIMESTAMP_EXACT",type(now) is int and lower<=now<=upper and now>=atom(item,cols,"updated_at")))
    post_write_stage("EXPECTED_ITEM_ASSEMBLY")
    changed=list(item)
    changed[cols.index("quantity")]=typed(4.0)
    changed[cols.index("updated_at")]=typed(now)
    expected["data"]["item"]=tuple(tuple(changed) if r==item else r for r in before["data"]["item"])
    post_write_stage("EXPECTED_SEQUENCE_AND_RECORD_ASSEMBLY")
    eid=sequence(before,"stock_record")+1
    expected["data"]["stock_record"]=before["data"]["stock_record"]+(tuple(typed(x) for x in
        (eid,old_id,"IN",1.0,3.0,4.0,None,"MANUAL","Quick add",None,now)),)
    expected["data"]["sqlite_sequence"]=tuple((typed("stock_record"),typed(eid)) if
        atom(r,("name","seq"),"name")=="stock_record" else r for r in before["data"]["sqlite_sequence"])
    post_write_delta_evidence(before,after,expected,item,new,changed)
    post_write_stage("FINAL_TYPED_EQUALITY")
    check(expected==after)


class FeatureDevice(CompatDevice):
    """Only original signed UI via Android's real accessibility surface.
    No testTag assumption, debug instrumentation, screenshots, or fallback coordinates.
    """
    def __init__(self,serial,profile,work):
        super().__init__(serial,profile,work)
        self.scroll_pin=None
        self.route_anchor=None

    def act_scoped(self,finder):
        post_write_stage("LOCATOR_INITIAL_OFFLINE")
        self.offline()
        post_write_stage("LOCATOR_INITIAL_WAIT")
        first=self.wait(finder)
        post_write_stage("LOCATOR_FIRST_SNAPSHOT")
        one_root=self.snapshot();one=finder(one_root)
        check(post_write_condition("LOCATOR_FIRST_BOUNDS_EXACT",one is not None and self.bounds(one)==self.bounds(first)))
        post_write_stage("LOCATOR_FIRST_SIGNATURE")
        sig=self.locator(one_root,one);b=self.bounds(one)
        post_write_stage("LOCATOR_SECOND_SNAPSHOT")
        two_root=self.snapshot();two=finder(two_root)
        check(post_write_condition("LOCATOR_SECOND_BOUNDS_SIGNATURE_EXACT",two is not None and self.bounds(two)==b and self.locator(two_root,two)==sig))
        post_write_stage("LOCATOR_FINAL_OFFLINE_OWNER")
        self.offline();self.current()
        post_write_stage("TAP_SHELL_ENTRY")
        self.shell("input","tap",str((b[0]+b[2])//2),str((b[1]+b[3])//2))
        post_write_stage("TAP_SHELL_RETURNED")
        self.offline()
        post_write_stage("TAP_POST_OFFLINE_RETURNED")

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
        region=self.route_region(root)
        n=finder(root)
        if n is None:return None
        if region is not None:check(region in self.ancestry(root,n))
        else:check(n.get("package")==self.pkg and self.text_node(root,*self.route_anchor) is not None)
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
        for direction in (1,-1):
            stale=0
            for _ in range(16):
                one=self.snapshot()
                n=self.candidate_in_region(one,finder)
                if n is not None:return
                two=self.snapshot()
                n=self.candidate_in_region(two,finder)
                if n is not None:return
                region=self.route_region(two)
                check(region is not None) # no invented scroll when absent
                a,b,c,d=self.bounds(region)
                before=self.viewport_signature(two)
                check(self.viewport_signature(one)==before)
                x=(a+c)//2;lo=b+(d-b)//5;hi=b+4*(d-b)//5
                check(hi-lo>=96)
                self.current();self.offline()
                start,end=(hi,lo) if direction==1 else (lo,hi)
                self.shell("input","swipe",str(x),str(start),str(x),str(end),"400")
                time.sleep(.5);self.offline()
                post=self.snapshot()
                stale=stale+1 if self.viewport_signature(post)==before else 0
                if stale>=2:break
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
        self.wait(lambda r:self.target(r,"入库" if zh else "Add Stock","content-desc"))
        self.pin_route("入库" if zh else "Add Stock","content-desc")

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

    def search_bounds(self,node):
        # Pure read of one already captured accessibility node. Unknown
        # geometry never admits a possibly competing action.
        if node is None:return None
        try:return self.bounds(node)
        except CleanupHold:raise
        except Hold:return None

    @staticmethod
    def search_contains(outer,inner):
        return (outer is not None and inner is not None and
                outer[0]<=inner[0]<inner[2]<=outer[2] and outer[1]<=inner[1]<inner[3]<=outer[3])

    def search_owned_chain(self,root,node):
        # Entire sampled ancestry to the exact hierarchy sentinel. No
        # package/bounds exception for intermediate semantic containers.
        chain=self.ancestry(root,node)
        if not chain or chain[-1] is not root or root.tag!="hierarchy" or len(chain)<2:return False
        child=None
        for n in chain[:-1]:
            b=self.search_bounds(n)
            if n.tag!="node" or n.get("package")!=self.pkg or b is None:return False
            if child is not None and not self.search_contains(b,child):return False
            child=b
        return True

    def search_focus(self,root,field,wanted):
        # Exact complete sampled focus flags, including owned and foreign
        # nodes of every class. Text/known IME Back require *only* this field.
        focused=[]
        for n in root.iter("node"):
            value=n.get("focused")
            if value not in ("true","false"):
                search_diag(self,"GLOBAL_FOCUS_FLAGS_UNKNOWN");return False
            if value=="true":focused.append(n)
        search_diag(self,"GLOBAL_FOCUS_"+("ZERO" if not focused else "ONE" if len(focused)==1 else "MULTIPLE"))
        if wanted is True:accepted=focused==[field]
        elif wanted is False:accepted=focused==[]
        else:accepted=focused==[] or focused==[field]
        search_diag(self,"GLOBAL_FOCUS_SCOPE_"+("YES" if accepted else "NO"))
        return accepted

    def search_hit(self,root,target,region=None):
        # Unique physical center action; search EditText may support long
        # press but no competing action. Only exact known list scroll ancestor
        # may enclose the +1 target, never an arbitrary actionable wrapper.
        b=self.search_bounds(target)
        if (b is None or target.get("package")!=self.pkg or target.get("enabled")!="true"
            or target.get("clickable")!="true" or target.get("focusable") not in ("true","false")
            or target.get("checkable")!="false" or target.get("scrollable")!="false"
            or target.get("focused") not in ("true","false") or not self.search_owned_chain(root,target)):
            return False
        if region is None:
            if (target.get("class")!="android.widget.EditText" or target.get("focusable")!="true"
                or target.get("long-clickable") not in ("true","false")):return False
        elif target.get("long-clickable")!="false" or region not in self.ancestry(root,target)[1:]:
            return False
        x,y=(b[0]+b[2])//2,(b[1]+b[3])//2
        seen_region=False
        for n in root.iter("node"):
            if n is target:continue
            nb=self.search_bounds(n)
            owned=n.get("package")==self.pkg
            passive=(n.get("enabled") in ("true","false") and all(n.get(k)=="false" for k in SEARCH_FLAGS))
            if nb is None:
                if not owned or not passive:return False
                continue
            if not (nb[0]<=x<nb[2] and nb[1]<=y<nb[3]):continue
            if not owned:return False
            if passive:continue
            if (region is not None and n is region and not seen_region and n.get("enabled")=="true"
                and n.get("scrollable")=="true" and all(n.get(k)=="false" for k in SEARCH_FLAGS if k!="scrollable")
                and self.search_contains(nb,b)):
                seen_region=True;continue
            return False
        return region is None or seen_region

    def search_field(self,root,query,signature=None,focused=None):
        # Exact owned Inventory and fixed Add Stock anchors, one EditText in
        # the observed hierarchy. Label may be within the exact local target;
        # once filled use the EditText class rather than item/recent text.
        def global_unique(value,attr):
            nodes=[n for n in root.iter("node") if n.get(attr)==value]
            return nodes[0] if len(nodes)==1 and nodes[0].get("package")==self.pkg else None
        footer=global_unique("Add Stock","content-desc")
        footer_target=self.target(root,"Add Stock","content-desc")
        if (footer is None or footer_target is None or not self.search_owned_chain(root,footer)
            or not self.search_owned_chain(root,footer_target)):
            search_diag(self,"FIELD_FOOTER_REJECT");return None
        search_diag(self,"FIELD_FOOTER_EXACT")
        fields=[n for n in root.iter("node") if n.get("class")=="android.widget.EditText"]
        search_diag(self,"FIELD_EDITOR_"+("ZERO" if not fields else "ONE" if len(fields)==1 else "MULTIPLE"))
        if len(fields)!=1:return None
        n=fields[0]
        b=self.search_bounds(n)
        if n.get("package")!=self.pkg:
            search_diag(self,"FIELD_EDITOR_OWNER_REJECT");return None
        if (n.get("enabled")!="true" or n.get("focusable")!="true"
            or n.get("clickable")!="true" or n.get("focused") not in ("true","false")):
            search_diag(self,"FIELD_EDITOR_FLAGS_REJECT");return None
        if b is None:
            search_diag(self,"FIELD_EDITOR_GEOMETRY_REJECT");return None
        if not self.search_owned_chain(root,n):
            search_diag(self,"FIELD_EDITOR_ANCESTRY_REJECT");return None
        search_diag(self,"FIELD_EDITOR_OWNED_GEOMETRY_EXACT")
        if not self.search_focus(root,n,focused):return None
        # MainScreen.BottomTabBar also has an Inventory text. The unique
        # exact passive header above this field is the route witness; the
        # one other possible exact label is the owned lower tab, not a header.
        titles=[z for z in root.iter("node") if z.get("text")=="Inventory"]
        if not 1<=len(titles)<=2:
            search_diag(self,"FIELD_ROUTE_TITLE_CARDINALITY_REJECT");return None
        headers=[];lower=[]
        for z in titles:
            zb=self.search_bounds(z)
            if zb is None or z.get("package")!=self.pkg or not self.search_owned_chain(root,z):
                search_diag(self,"FIELD_ROUTE_TITLE_OWNED_GEOMETRY_REJECT");return None
            if zb[3]<=b[1] and z.get("clickable")=="false":headers.append(z)
            elif zb[1]>=b[3]:lower.append(z)
            else:
                search_diag(self,"FIELD_ROUTE_TITLE_POSITION_REJECT");return None
        foot=self.search_bounds(footer)
        if len(headers)!=1 or len(lower)>1 or foot is None or foot[1]<b[3]:
            search_diag(self,"FIELD_ROUTE_HEADER_FOOTER_REJECT");return None
        search_diag(self,"FIELD_ROUTE_EXACT")
        if focused is not None and n.get("focused")!=("true" if focused else "false"):
            search_diag(self,"FIELD_FOCUS_FLAG_REJECT");return None
        if signature is not None and self.locator(root,n)!=signature:
            search_diag(self,"FIELD_LOCATOR_MATCH_NO");return None
        search_diag(self,"FIELD_LOCATOR_NOT_REQUESTED" if signature is None else "FIELD_LOCATOR_MATCH_YES")
        if query=="":
            label=global_unique(SEARCH_PLACEHOLDER,"text")
            if (label is None or self.target(root,SEARCH_PLACEHOLDER,"text",editable=True) is not n
                or n.get("text") not in ("",SEARCH_PLACEHOLDER)
                or not self.search_contains(b,self.search_bounds(label)) or not self.search_owned_chain(root,label)):return None
        elif query==ACTIVE:
            if n.get("text")!=ACTIVE:
                search_diag(self,"FIELD_TEXT_MATCH_NO");return None
            search_diag(self,"FIELD_TEXT_MATCH_YES")
        else:raise Hold()
        return n

    def search_field_witness(self,root,query,signature=None,focused=None):
        n=self.search_field(root,query,signature,focused)
        return (self.locator(root,n),self.bounds(n)) if n is not None else None

    def search_ime(self):
        search_diag(self,"IME_CURRENT_OFFLINE_PRE")
        self.current();self.offline()
        search_diag(self,"IME_COMMAND_ENTRY")
        reply=bounded_run(["adb","-s",self.serial,"shell","dumpsys","input_method"],30,
                          stdout_cap=2*1024*1024,stderr_cap=8192)
        rc_ok=reply.returncode==0
        search_diag(self,"IME_COMMAND_RC_"+("ZERO" if rc_ok else "NONZERO"))
        # Preserve V9 short-circuit: stderr is evaluated only after zero rc.
        check(rc_ok)
        stderr_ok=not reply.stderr
        search_diag(self,"IME_COMMAND_STDERR_"+("EMPTY" if stderr_ok else "NONEMPTY"))
        check(stderr_ok)
        search_diag(self,"IME_PARSER_ENTRY")
        search_diag(self,"IME_UTF8_ENTRY")
        try:raw=reply.stdout.decode("utf-8",errors="strict")
        except UnicodeDecodeError:
            search_diag(self,"IME_UTF8_INVALID");raise
        search_diag(self,"IME_UTF8_VALID")
        shown=search_ime_shown(raw,self)
        search_diag(self,"IME_PARSER_"+("SHOWN" if shown else "HIDDEN"))
        self.current();self.offline()
        search_diag(self,"IME_CURRENT_OFFLINE_POST_EXACT")
        return shown

    def search_pin(self,root,signature):
        field=self.search_field(root,ACTIVE,signature)
        if field is None:return None
        region=self.unique_scroll(root)
        if region is None or region in self.ancestry(root,field) or not self.search_owned_chain(root,region):return None
        fb=self.bounds(field);rb=self.bounds(region)
        if fb[3]>rb[1]:return None
        return ((self.locator(root,field),fb),(self.locator(root,region),rb))

    def search_row(self,root,pin,qty,action=False):
        # Search text/recent labels are not inventory rows. Bind exact scroll
        # region from the current route; preserve global count/+1 uniqueness.
        if pin is None or self.search_pin(root,pin[0][0])!=pin:return None
        region=self.unique_scroll(root)
        if region is None:return None
        count_label=f"Count physical stock: {ACTIVE}, recorded {qty} pcs"
        plus_label=f"Add stock: {ACTIVE}"
        counts=[n for n in root.iter("node") if n.get("content-desc")==count_label]
        pluses=[n for n in root.iter("node") if n.get("content-desc")==plus_label]
        if len(counts)!=1 or len(pluses)!=1:return None
        count,plus_label_node=counts[0],pluses[0]
        plus=self.target(root,plus_label,"content-desc")
        if any(n is None or n.get("package")!=self.pkg or region not in self.ancestry(root,n)[1:]
               or not self.search_owned_chain(root,n) for n in (count,plus_label_node,plus)):return None
        if self.target(region,plus_label,"content-desc") is not plus:return None
        names=self.text(region,ACTIVE)
        if len(names)!=1:return None
        # Original V7 row predicate, on the verified list subtree only.
        row=self.new_row(region,qty);action_node=self.new_row(region,qty,True)
        if row is None or action_node is not plus:return None
        if region not in self.ancestry(root,row)[1:] or not self.search_owned_chain(root,row):return None
        rb=self.bounds(row)
        if not self.search_contains(self.bounds(region),rb):return None
        for n in (names[0],count,plus_label_node,plus):
            if (row not in self.ancestry(root,n) or not self.search_contains(rb,self.search_bounds(n))
                or not self.search_owned_chain(root,n)):return None
        if action and not self.search_hit(root,plus,region):return None
        return plus if action else row

    def search_inventory(self,qty):
        check((PHASE,qty) in (("ESSENTIAL_POST_WRITE_EXACT_DELTA",3),("ESSENTIAL_POST_WRITE_RESTART_EQUAL",4)))
        self.continuity_inventory()
        self.offline()
        search_stage("EMPTY_FIELD_WAIT")
        first=self.wait(lambda r:self.search_field_witness(r,"",focused=False))
        root1=self.snapshot();root2=self.snapshot()
        f=self.search_field(root1,"",first[0],False);g=self.search_field(root2,"",first[0],False)
        check(f is not None and g is not None and self.bounds(f)==first[1] and self.bounds(g)==first[1]
              and self.search_hit(root1,f) and self.search_hit(root2,g))
        b=first[1];sig=first[0]
        self.offline();self.current()
        search_stage("FOCUS_TAP_ENTRY")
        self.shell("input","tap",str((b[0]+b[2])//2),str((b[1]+b[3])//2))
        search_stage("FOCUS_TAP_RETURNED")
        search_stage("FOCUSED_EMPTY_WAIT")
        witness=self.wait(lambda r:self.search_field_witness(r,"",sig,True))
        check(witness==self.search_field_witness(self.snapshot(),"",sig,True)
              and witness==self.search_field_witness(self.snapshot(),"",sig,True))
        self.offline();self.current()
        search_stage("FIXED_TEXT_ENTRY")
        self.shell("input","text",ACTIVE)
        search_stage("FIXED_TEXT_RETURNED")
        self._search_diagnostics={"count":0,"last":"START"}
        try:
            search_stage("FOCUSED_TEXT_WAIT")
            filled=self.wait(lambda r:self.search_field_witness(r,ACTIVE,sig,True))
            search_diag_stage(self,"FOCUSED_TEXT_WAIT_RETURNED")
            search_diag_pin(self,"FILLED_PREFILL",filled,witness)
            check(filled==witness)
            search_diag_stage(self,"FOCUSED_TEXT_PREFILL_EXACT")
            fresh=self.search_field_witness(self.snapshot(),ACTIVE,sig,True)
            search_diag_pin(self,"FILLED_FRESH",filled,fresh)
            check(filled==fresh)
            search_diag_stage(self,"FOCUSED_TEXT_FRESH_EXACT")
            search_diag_stage(self,"IME_FIRST_READ")
            ime1=self.search_ime()
            search_diag_stage(self,"IME_FIRST_"+("SHOWN" if ime1 else "HIDDEN"))
            between=self.search_field_witness(self.snapshot(),ACTIVE,sig,True)
            search_diag_pin(self,"FILLED_BETWEEN",filled,between)
            check(filled==between)
            search_diag_stage(self,"FOCUSED_TEXT_BETWEEN_EXACT")
            search_diag_stage(self,"IME_SECOND_READ")
            ime2=self.search_ime()
            search_diag_stage(self,"IME_SECOND_"+("SHOWN" if ime2 else "HIDDEN"))
            check(ime1==ime2)
            search_diag_stage(self,"IME_PAIR_EXACT")
            if ime1:
                # Exact focused editor between two matching IME samples. The
                # second sample includes current/offline checks immediately before
                # one Back; no generic navigation or unknown fallback.
                search_stage("IME_SHOWN_BACK_ENTRY")
                self.shell("input","keyevent","KEYCODE_BACK")
                search_stage("IME_SHOWN_BACK_RETURNED")
            else:search_stage("IME_ALREADY_HIDDEN")
            self.current();self.offline()
            search_diag_stage(self,"IME_FINAL_READ")
            check(self.search_ime() is False)
            search_stage("IME_HIDDEN_CONFIRMED")
        finally:
            state=self._search_diagnostics
            self._search_diagnostics=None
            search_diag_emit(state,"QA_SIGNED_ESSENTIAL_SEARCH_DIAG_LAST="+state["last"])
            for name in ("field","snapshot","ime"):
                search_diag_emit(state,"QA_SIGNED_ESSENTIAL_SEARCH_DIAG_LAST_"+name.upper()+"="+state.get(name,"NONE"))
        def result(root):
            pin=self.search_pin(root,sig)
            return pin if pin is not None and self.search_row(root,pin,qty) is not None else None
        search_stage("SCOPED_RESULT_WAIT")
        pin=self.wait(result)
        check(pin==result(self.snapshot()) and pin==result(self.snapshot()))
        self.offline()
        search_stage("SCOPED_RESULT_RETURNED")
        return pin

    def continuity_inventory(self,qty=None):
        # The old EN Inventory route and exact Add Stock label were genuinely
        # witnessed during old UI seeding. No Settings or feature route, no
        # scrolling, no alternative target; invisible/ambiguous active row HOLD.
        post_write_stage("CONTINUITY_START")
        self.start()
        post_write_stage("CONTINUITY_OFFLINE")
        self.offline()
        post_write_stage("CONTINUITY_INVENTORY_ROUTE_WAIT")
        self.wait(lambda r:bool(self.text(r,"Inventory")) and
                  self.target(r,"Add Stock","content-desc") is not None)
        post_write_stage("CONTINUITY_INVENTORY_ROUTE_RETURNED")
        if qty is not None:
            post_write_stage("CONTINUITY_ROW_WAIT")
            self.wait(lambda r:self.new_row(r,qty))
            post_write_stage("CONTINUITY_ROW_RETURNED")
        self.offline()
        post_write_stage("CONTINUITY_OFFLINE_RETURNED")

    def upgrade(self,p):
        self.initial_device()
        self.old_install(self.work/"old.apk",p["old"])
        self.old_ui_seed()
        phase("ESSENTIAL_OLD_UI_BASELINE")
        before=self.capture();verify_old_seed(before)
        check(before["prefs"]["i18n.xml"][1]=={"lang":("string",None,"en")})
        report_digest("OLD_UI",before);passed()
        # Actual active-row reopen before the extended fixture; the previous
        # postfixture feature search was not reliably witnessed.
        phase("ESSENTIAL_OLD_UI_REOPEN")
        self.continuity_inventory(3)
        check(self.capture()==before);passed()
        baseline=self.seed_feature(before,p)
        # After exact synthetic extension, read only the previously witnessed
        # English inventory surface; no postfixture row search or feature claim.
        phase("ESSENTIAL_OLD_FIXTURE_REOPEN")
        self.continuity_inventory()
        check(self.capture()==baseline)
        self.installed(p["old"],"1.4.4",10)
        report_digest("BASELINE",baseline);passed()
        self.candidate_upgrade(p)
        phase("ESSENTIAL_PRELAUNCH_EQUAL")
        check(self.capture(stop=False)==baseline);sess=self.installer_receipt()
        report_digest("PRELAUNCH",baseline);passed()
        phase("ESSENTIAL_FIRST_LAUNCH_EQUAL")
        self.continuity_inventory()
        check(self.capture()==baseline and self.installer_receipt()==sess)
        self.installed(p["new"],"1.4.5",11);passed()
        phase("ESSENTIAL_RESTART_EQUAL")
        self.continuity_inventory()
        check(self.capture()==baseline and self.installer_receipt()==sess)
        self.installed(p["new"],"1.4.5",11);passed()
        phase("ESSENTIAL_POST_WRITE_EXACT_DELTA")
        search_pin=self.search_inventory(3)
        post_write_stage("LOWER_CLOCK")
        t0=int(self.shell("date","+%s").strip())*1000
        post_write_stage("LOWER_CLOCK_RETURNED")
        self.act_scoped(lambda r:self.search_row(r,search_pin,3,True))
        post_write_stage("ROW_FOUR_WAIT")
        self.wait(lambda r:self.search_row(r,search_pin,4))
        post_write_stage("ROW_FOUR_RETURNED")
        post_write_stage("UPPER_CLOCK")
        t1=(int(self.shell("date","+%s").strip())+1)*1000
        post_write_stage("UPPER_CLOCK_RETURNED")
        post_write_stage("CAPTURE_TYPED")
        written=self.capture()
        post_write_stage("CAPTURE_TYPED_RETURNED")
        expected_plus(baseline,written,t0,t1)
        post_write_stage("INSTALLER_RECEIPT")
        check(post_write_condition("INSTALLER_RECEIPT_EXACT",self.installer_receipt()==sess))
        report_digest("POST_WRITE",written);passed()
        phase("ESSENTIAL_POST_WRITE_RESTART_EQUAL")
        self.search_inventory(4)
        check(self.capture()==written and self.installer_receipt()==sess)
        report_digest("POST_WRITE_RESTART",written);passed()
        phase("ESSENTIAL_TERMINAL")
        self.installed(p["new"],"1.4.5",11)
        expect_file(self.work/"old.apk",p["old"]);expect_file(self.work/"signed.apk",p["new"])
        self.offline();check(self.installer_receipt()==sess);passed()
        print("QA_SIGNED_ESSENTIAL_CURRENT10_TO_11_TYPED_CONTINUITY=PASS;MISSING_PREF;NO_CONSENT_FEATURE_OR_HTTP_CLAIM",flush=True)


def self_test():
    import sqlite3,copy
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
    # Exact outer terminal handler, not simply the close helper. Real
    # HTTPError response wrappers may fail to close. Keep every raw sentinel
    # private and never turn a failed close into an ordinary exit2/cleanup PASS.
    class FailedCloseResponse:
        closed=False
        def __init__(self):self.reads=0;self.closes=0
        def read(self,*args):
            self.reads+=1
            raise AssertionError("synthetic-forbidden-body")
        def close(self):
            self.closes+=1
            raise OSError("synthetic-private-close-sentinel")
    def failed_close_error(code):
        fp=FailedCloseResponse()
        return urllib.error.HTTPError("https://api.github.com/synthetic-private-url",code,
            "synthetic-private-reason",headers,fp),fp
    def outer_receipt(body,stage,wanted=3):
        with patch.dict(globals(),{"main":body,"PHASE":"DRAFT_ASSET","FETCH_STAGE":stage}), \
            contextlib.redirect_stdout(io.StringIO()) as out,contextlib.redirect_stderr(io.StringIO()) as err:
            try:run_main()
            except SystemExit as terminal:check(terminal.code==wanted)
            else:raise AssertionError("terminal failure returned normally")
            # Force collection while the stderr sentinel witness is active.
            import gc;gc.collect()
        text=out.getvalue();check(err.getvalue()=="")
        check("synthetic" not in text and "Traceback" not in text)
        if wanted==3:
            check(text.splitlines()[-2:]==[
                "QA_SIGNED_SMOKE_DRAFT_STAGE="+stage+":HTTP_RESPONSE_CLEANUP_UNCONFIRMED",
                "QA_SIGNED_FEATURE_HOLD=HTTP_RESPONSE_CLEANUP_UNCONFIRMED"])
            check("CLEANUP=PASS" not in text and "ANONYMOUS_EXACT_404=3/3" not in text)
        else:
            check(text.splitlines()[-2:]==[
                "QA_SIGNED_SMOKE_DRAFT_STAGE="+stage+":HTTP_403","QA_SIGNED_FEATURE_HOLD=DRAFT_ASSET"])
        return text
    for stage in (*PUBLIC_HTTP_STAGES,"ANON_PRIVATE_METADATA","NEW_BYTES"):
        error,fp=failed_close_error(403)
        def body():raise error
        receipt=outer_receipt(body,stage)
        check(fp.closes==1 and fp.reads==0)
        check(("PUBLIC_HTTP_REMAINING=ZERO" in receipt)==(stage in PUBLIC_HTTP_STAGES))
    error,fp=http_failure(403,headers)
    def normal_error():raise error
    outer_receipt(normal_error,"ANON_PUBLIC_RELEASE",2)
    check(fp.closed and fp.reads==0)
    # The private 404 is admissible only after a confirmed unread close.
    error,fp=failed_close_error(404);trace=[]
    def private_json(repo,path,token):
        check(repo==REPO and token=="")
        trace.append(path)
        if len(trace)==1:return release
        if len(trace)==2:return asset
        check(len(trace)==3 and path==paths[2]);raise error
    def private_metadata():anonymous_admission(p)
    with patch.dict(globals(),{"json_api":private_json}):
        outer_receipt(private_metadata,"ANON_PRIVATE_METADATA")
    check(trace==paths[:3] and fp.closes==1 and fp.reads==0)
    error,fp=failed_close_error(404);trace=[]
    class PrivateOctetFailedClose:
        def open(self,req,timeout):
            trace.append(req.full_url)
            check(req.full_url=="https://api.github.com/repos/Levanll/InventoryLedger/releases/assets/971797873"
                  and req.get_method()=="GET" and not req.has_header("Authorization") and timeout==30)
            raise error
    with patch.object(urllib.request,"build_opener",return_value=PrivateOctetFailedClose()):
        outer_receipt(lambda:anonymous_octet_admission(p),"ANON_PRIVATE_OCTET")
    check(len(trace)==1 and fp.closes==1 and fp.reads==0)
    error,fp=failed_close_error(404);trace=[]
    def tag_close(repo,path,token):
        check(repo==REPO and token=="SYNTHETIC");trace.append(path)
        if path=="git/ref/heads/main":
            return {"ref":"refs/heads/main","object":{"type":"commit","sha":NEW_PROFILE["source"]}}
        if path=="git/commits/"+NEW_PROFILE["source"]:
            return {"sha":NEW_PROFILE["source"],"tree":{"sha":PRODUCT_TREE}}
        check(path=="git/ref/tags/v1.4.5");raise error
    with patch.dict(globals(),{"json_api":tag_close}):
        outer_receipt(lambda:verify_remote(p,"SYNTHETIC","new"),"NEW_REF")
    check(trace==["git/ref/heads/main","git/commits/"+NEW_PROFILE["source"],"git/ref/tags/v1.4.5"]
          and fp.closes==1 and fp.reads==0)
    # Rejected redirect callbacks and entry failures must make only one close
    # attempt. The existing successful approved redirect path is unchanged.
    req=urllib.request.Request("https://api.github.com/synthetic")
    for status in (301,302,303,307,308):
        for handler,dest in ((NoRedirect(),"https://release-assets.githubusercontent.com/fixture"),
                             (AssetRedirect(),"https://example.com/synthetic"),
                             (AssetRedirect(),"https://[broken"),
                             (AssetRedirect(),"file:///synthetic")):
            fp=FailedCloseResponse();locations=Message();locations["Location"]=dest
            outer_receipt(lambda:getattr(handler,"http_error_"+str(status))(req,fp,status,"synthetic-private-reason",locations),
                          "ANON_PRIVATE_OCTET")
            check(fp.closes==1 and fp.reads==0)
    # A distinct downstream HTTPError on a valid approved redirect is not the
    # old response. Preserve the original exception for the outer handler;
    # never close/read the distinct response in the redirect wrapper itself.
    class ApprovedOldResponse(PublicUnread):
        def read(self,*args):self.reads+=1;return b""
    oldfp=ApprovedOldResponse();downstream,downfp=failed_close_error(403);trace=[]
    class ApprovedDownstreamFailure:
        def open(self,new,timeout):
            trace.append(new.full_url)
            check(new.full_url=="https://release-assets.githubusercontent.com/fixture"
                  and new.get_method()=="GET" and not new.has_header("Authorization") and timeout==30)
            raise downstream
    handler=AssetRedirect();handler.add_parent(ApprovedDownstreamFailure())
    req=urllib.request.Request("https://api.github.com/synthetic",headers={"Authorization":"Bearer SYNTHETIC"})
    req.timeout=30;locations=Message();locations["Location"]="https://release-assets.githubusercontent.com/fixture"
    def downstream_failure():
        try:handler.http_error_302(req,oldfp,302,"synthetic-private-reason",locations)
        except urllib.error.HTTPError as exc:
            check(exc is downstream and exc.fp is downfp and downfp.closes==0 and downfp.reads==0)
            raise
    outer_receipt(downstream_failure,"NEW_BYTES")
    check(oldfp.closed and oldfp.reads==1 and downfp.closes==1 and downfp.reads==0
          and trace==["https://release-assets.githubusercontent.com/fixture"])
    # Exact inherited provider grammar and sticky malformed/command errors.
    from unittest.mock import patch
    import contextlib,io
    def malformed(fn):
        try:fn()
        except OfflineMalformed:return
        raise AssertionError("noncanonical offline evidence admitted")
    canonical=("1\n","0\n","Wifi is disabled\n","Active default network: none\n")
    check(exact_offline_state(*canonical))
    check(exact_offline_state(*(x.replace("\n","\r\n") for x in canonical)))
    check(not exact_offline_state("0\n",*canonical[1:]))
    check(not exact_offline_state(canonical[0],"1\n",*canonical[2:]))
    check(not exact_offline_state(*canonical[:2],"Wifi is enabled\n",canonical[3]))
    check(not exact_offline_state(*canonical[:3],"Active default network: 42\n"))
    for extra in ("WiFi\tis enabled\n","wifi is enabled\n","Wifi-is-enabled\n",
                  "Wifi\n\n\n is enabled\n","Wi\u2028fi is enabled\n","Wifi is enabled\r",
                  "Wifi is enabled\r\n","Wifi is\n","Wifi is enabled\x00\n"):
        malformed(lambda:exact_offline_state(*canonical[:2],canonical[2]+extra,canonical[3]))
    for extra in ("active default network: 42\n","Active\tdefault network: 42\n",
                  "Active default-network: 42\n","Active\n\n default\n network: 42\n",
                  "Active default network:\n","Active default network: 42\r",
                  "Active default network: 42\r\n","Active default network: 42\x1f\n"):
        malformed(lambda:exact_offline_state(*canonical[:3],canonical[3]+extra))
    for val in ("1\n1\n","1\r"," 1\n","1\n\n","1\x00"):
        malformed(lambda:exact_offline_state(val,*canonical[1:]))
    for pos in (2,3):
        args=list(canonical);args[pos]="unrelated only\n"
        malformed(lambda:exact_offline_state(*args))
    # Actual method exact argv/order and no later read on command uncertainty;
    # only a known valid not-yet-offline state returns the old retryable Hold.
    dev=Device("emulator-5562","inventory",Path("/fixture"))
    commands=[("cmd","wifi","status"),("dumpsys","connectivity"),
              ("settings","get","global","airplane_mode_on"),("settings","get","global","mobile_data")]
    replies=[canonical[2].encode(),canonical[3].encode(),canonical[0].encode(),canonical[1].encode()]
    def probe(values,expected):
        seen=[]
        def run(argv,timeout):
            check(timeout==30 and argv[:4]==["adb","-s","emulator-5562","shell"])
            n=len(seen);seen.append(tuple(argv[4:]))
            rc,out,err=values[n]
            return subprocess.CompletedProcess(argv,rc,out,err)
        owners=[]
        with patch.object(dev,"owner_now",side_effect=lambda:owners.append("OWNER")),patch.dict(globals(),{"bounded_run":run}):
            if expected=="PASS":dev.offline()
            elif expected=="HOLD":reject(dev.offline)
            else:malformed(dev.offline)
        return seen,owners
    good=[(0,v,b"") for v in replies]
    check(probe(good,"PASS")== (commands,["OWNER","OWNER"]))
    for at in range(4):
        for fail in ((1,replies[at],b""),(0,replies[at],b" "), (0,b"\xff",b"")):
            bad=good[:];bad[at]=fail
            check(probe(bad,"MALFORMED")== (commands[:at+1],["OWNER"]))
    bad=good[:];bad[0]=(0,b"Wifi is disabled\nWifi\tis enabled\n",b"")
    check(probe(bad,"MALFORMED")== (commands,["OWNER"]))
    bad=good[:];bad[0]=(0,b"Wifi is enabled\n",b"")
    check(probe(bad,"HOLD")== (commands,["OWNER"]))
    # Installer grammar: exact canonical empty active/finalized/legacy,
    # identical historical digest with optional supported boundaries.
    original_sessions=("  Active install sessions:\n\n"
                       "  Finalized install sessions:\n\n"
                       "  Historical install sessions:\n    synthetic history only\n"
                       "  Legacy install sessions:\n    {}\n"
                       "  Gentle update with constraints info:\n")
    original_hash=hashlib.sha256(b"    synthetic history only").hexdigest()
    check(installer_session_receipt(original_sessions)==original_hash)
    check(installer_session_receipt(original_sessions.replace("\n","\r\n"))==original_hash)
    with_silent=original_sessions.replace("  Gentle update","  Last silent updated Infos:\n  Gentle update")
    check(installer_session_receipt(with_silent)==original_hash)
    for bad in ("active install sessions:\n  candidate live\n",
                "Active install sessions :\n  candidate live\n",
                "Active install\nsessions:\n  candidate live\n",
                "Active\n\ninstall\n\nsessions:\n  candidate live\n",
                "Active-install-sessions:\n",
                "Finalized\tinstall sessions:\n",
                "Historical install sessions :\n",
                "Legacy install sessions :\n",
                "Gentle update with constraints info :\n",
                "Last silent updated infos:\n",
                "orphaned-install-sessions:\n",
                "Orphaned install\nsessions:\n",
                "unrelated\x00\n","unrelated\r","unrelated\r\n"):
        reject(lambda:installer_session_receipt(original_sessions+bad))
    # Real installer_receipt method with fake dependencies; exact existing
    # marker/cache checks and one read-only command, raw empty stderr.
    installer_dev=CompatDevice("emulator-5562","inventory",Path("/fixture"))
    def installer_probe(result,valid=False,cleanup=None):
        calls=[]
        def mark(*argv):
            calls.append(("SHELL",argv));return "ABSENT"
        def cmd(argv,timeout):
            check(argv==["adb","-s","emulator-5562","shell","dumpsys","package","installs"] and timeout==30)
            calls.append(("BOUND",tuple(argv)))
            if cleanup is not None:raise cleanup
            return result
        with patch.object(installer_dev,"owner_now",side_effect=lambda:calls.append("OWNER")),patch.object(installer_dev,"offline",side_effect=lambda:calls.append("OFFLINE")),patch.object(installer_dev,"root_dir",return_value="/data/data/cn.levanll.inventory"),patch.object(installer_dev,"shell",side_effect=mark),patch.dict(globals(),{"bounded_run":cmd}):
            if valid:check(installer_dev.installer_receipt()==original_hash)
            elif cleanup is not None:
                try:installer_dev.installer_receipt()
                except CleanupHold as exc:check(exc is cleanup)
                else:raise AssertionError("installer cleanup swallowed")
            elif result.stdout==b"\xff":
                try:installer_dev.installer_receipt()
                except UnicodeDecodeError:pass
                else:raise AssertionError("installer invalid UTF-8 admitted")
            else:reject(installer_dev.installer_receipt)
        check(len([x for x in calls if isinstance(x,tuple) and x[0]=="SHELL"])==2)
        check(calls[-1][0]=="BOUND" and len([x for x in calls if isinstance(x,tuple) and x[0]=="BOUND"])==1)
    installer_probe(subprocess.CompletedProcess([],0,original_sessions.encode(),b""),valid=True)
    for rc,stdout,stderr in ((1,original_sessions.encode(),b""),(0,original_sessions.encode(),b" "),
                              (0,original_sessions.encode(),b"\r\n"),(0,b"\xff",b"")):
        installer_probe(subprocess.CompletedProcess([],rc,stdout,stderr))
    installer_probe(None,cleanup=CleanupHold("synthetic installer cleanup"))
    # Sticky exact cleanup uncertainty must escape all actual retry sites.
    # Mock every device dependency: no adb, host process, input or effect.
    from unittest.mock import patch
    import contextlib,io
    sentinel=CleanupHold("synthetic sticky cleanup")
    def sticky(fn):
        try:fn()
        except CleanupHold as exc:
            check(exc is sentinel);return
        raise AssertionError("cleanup uncertainty swallowed")
    waitdev=Device("emulator-5562","inventory",Path("/fixture"))
    with patch.object(waitdev,"snapshot",side_effect=sentinel) as snap,patch.object(time,"sleep",side_effect=AssertionError("later wait forbidden")):
        sticky(lambda:waitdev.wait(lambda r:True))
        check(snap.call_count==1)
    with patch.object(waitdev,"snapshot",side_effect=[Hold(),object()]) as snap,patch.object(time,"sleep") as sleeper:
        check(waitdev.wait(lambda r:True) is True and snap.call_count==2 and sleeper.call_count==1)
    def initial_trace(failure,ordinary=False):
        dev=CompatDevice("emulator-5562","inventory",Path("/fixture"))
        trace=[];counts={"offline":0,"root":0,"reconnect":0}
        avd="inventory-original-fixture"
        fingerprint="google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys"
        props={"ro.build.version.sdk":"34","ro.product.model":"sdk_gphone64_x86_64",
               "ro.hardware":"ranchu","ro.build.fingerprint":fingerprint,
               "ro.build.type":"userdebug","ro.debuggable":"1"}
        def err(label):
            trace.append(label)
            if label==failure:
                if ordinary:
                    if trace.count(label)==1:raise Hold()
                else:raise sentinel
        def offline():
            counts["offline"]+=1
            if not counts["root"]:err("ABSENCE_OFFLINE")
            else:err("FINAL")
        def shell(*argv,timeout=30):
            trace.append(("SHELL",argv))
            if argv[0]=="getprop":return props[argv[1]]
            if argv==("wm","size"):return "Physical size: 1080x1920"
            if argv==("wm","density"):return "Physical density: 360"
            if argv==("settings","get","system","font_scale"):return "1.0"
            if argv==("id","-u"):return "0" if counts["root"] else "2000"
            check(argv in (("cmd","connectivity","airplane-mode","enable"),
                           ("svc","wifi","disable"),("svc","data","disable")))
            return ""
        def adb(*argv,timeout=30):
            trace.append(("ADB",argv))
            if argv==("emu","avd","name"):
                if timeout==5:
                    counts["reconnect"]+=1;err("RECONNECT")
                return avd+"\nOK\n"
            check(argv==("wait-for-device",) and timeout==15);return ""
        def command(argv,**kwargs):
            trace.append(("BOUND",tuple(argv)))
            if argv==["adb","-s","emulator-5562","root"]:
                counts["root"]+=1
                return subprocess.CompletedProcess(argv,0,b"restarting adbd as root\n",b"")
            check(argv[:7]==["adb","-s","emulator-5562","shell","pm","list","packages"] and len(argv)==9)
            return subprocess.CompletedProcess(argv,0,b"",b"")
        with patch.object(dev,"owner_now",side_effect=lambda:trace.append("OWNER")),patch.object(dev,"host_pid_owned",side_effect=lambda:trace.append("PID")),patch.object(dev,"device_rows",side_effect=lambda:(trace.append("ROWS") or [["emulator-5562","device"]])),patch.object(dev,"offline",side_effect=offline),patch.object(dev,"preapp_configure_offline",side_effect=lambda:err("INITIAL")),patch.object(dev,"preapp_owner",side_effect=lambda **kw:trace.append(("PREFLIGHT_UID",kw["uid"]))),patch.object(dev,"shell",side_effect=shell),patch.object(dev,"adb",side_effect=adb),patch.dict(globals(),{"bounded_run":command}),patch.object(time,"sleep",side_effect=lambda x:trace.append("SLEEP")),contextlib.redirect_stdout(io.StringIO()) as output:
            if ordinary:dev.initial_device()
            else:sticky(dev.initial_device)
        if ordinary:
            check(trace.count(failure)==2 and trace.count("SLEEP")==1 and counts["root"]==1)
            check("ROOT_POST_OFFLINE=PASS" in output.getvalue())
        else:
            check(trace[-1]==failure and trace.count(failure)==1 and "SLEEP" not in trace)
            check("ROOT_POST_OFFLINE=PASS" not in output.getvalue())
            check(counts["root"]==(0 if failure=="INITIAL" else 1))
        return trace
    initial_trace("INITIAL")
    for gate in ("RECONNECT","FINAL"):
        initial_trace(gate);initial_trace(gate,True)
    # Exact actual strict no-app-style preflight methods, mocked adb only.
    # Four fixed effects once and two consecutive canonical stable samples.
    def preflight_probe(samples,fail=None,wrong_uid=False,wrong_user=False):
        dev=CompatDevice("emulator-5562","inventory",Path("/fixture"))
        now=[100.0];trace=[];effects=[];reads=[];state=[-1]
        config=(("cmd","connectivity","airplane-mode","enable"),
                ("svc","wifi","disable"),("svc","data","disable"),
                ("settings","put","global","mobile_data","0"))
        read_args=(("settings","get","global","airplane_mode_on"),
                   ("settings","get","global","mobile_data"),
                   ("cmd","wifi","status"),("dumpsys","connectivity"))
        read_caps=(64,64,4096,2*1024*1024)
        def run(argv,timeout,cap,errcap):
            trace.append(("CMD",tuple(argv),timeout,cap,errcap))
            check(timeout>0 and errcap==min(cap,65536))
            if argv==["adb","devices"]:
                check(timeout<=10 and cap==4096)
                out=b"List of devices attached\nemulator-5562\tdevice\n"
            elif argv==["adb","-s","emulator-5562","emu","avd","name"]:
                check(timeout<=10 and cap==4096);out=b"inventory-original-fixture\nOK\n"
            else:
                check(argv[:4]==["adb","-s","emulator-5562","shell"] and timeout<=15)
                args=tuple(argv[4:])
                if args==("id","-u"):
                    check(cap==64);out=b"0\n" if wrong_uid else b"2000\n"
                elif args==("am","get-current-user"):
                    check(cap==64);out=b"10\n" if wrong_user else b"0\n"
                elif args in config:
                    check(cap==65536 and args not in effects)
                    effects.append(args);out=b""
                    if fail=="CONFIG" and len(effects)==4:return subprocess.CompletedProcess(argv,1,b"",b"")
                elif args in read_args:
                    idx=read_args.index(args)
                    if idx==0:state[0]+=1
                    check(cap==read_caps[idx] and 0<=state[0]<len(samples))
                    reads.append((args,state[0],timeout))
                    out=samples[state[0]][idx]
                    if fail=="STICKY" and idx==0:raise sentinel
                    if fail=="MALFORMED" and idx==2:out=b"Wifi is disabled\nWifi\tis enabled\n"
                    if fail=="DEADLINE" and idx==3:now[0]=146.0
                    if fail=="STDERR" and idx==1:return subprocess.CompletedProcess(argv,0,out,b" ")
                else:raise AssertionError("unexpected preflight command")
            return subprocess.CompletedProcess(argv,0,out,b"")
        def sleep(seconds):
            check(seconds==.5);trace.append("SLEEP");now[0]+=seconds
        with patch.object(dev,"host_pid_owned",side_effect=lambda:trace.append("PID")),patch.dict(os.environ,{"QA_OWNED_AVD":"inventory-original-fixture"}),patch.dict(globals(),{"bounded_run":run}),patch.object(time,"monotonic",side_effect=lambda:now[0]),patch.object(time,"sleep",side_effect=sleep),contextlib.redirect_stdout(io.StringIO()) as output:
            if fail=="STICKY":sticky(dev.preapp_configure_offline)
            elif fail or wrong_uid or wrong_user:
                try:dev.preapp_configure_offline()
                except (OfflineMalformed,Hold):pass
                else:raise AssertionError("invalid preflight admitted")
            else:dev.preapp_configure_offline()
        if wrong_uid or wrong_user:
            check(not effects and not reads and "SLEEP" not in trace)
        else:check(effects==list(config))
        result=output.getvalue()
        if not (fail or wrong_uid or wrong_user):
            check("OFFLINE_STABLE=TWO" in result and trace.count("SLEEP")==len(samples)-1)
            check([(a,j) for a,j,_ in reads]==[(a,j) for j in range(len(samples)) for a in read_args])
        else:
            check("OFFLINE_STABLE=TWO" not in result and "SLEEP" not in trace)
            if fail=="CONFIG":check(not reads)
            if fail=="STICKY":check(len(reads)==1)
            if fail=="STDERR":check(len(reads)==2)
            if fail in ("DEADLINE","MALFORMED"):check(len(reads)==4)
        return result
    canon=(b"1\n",b"0\n",b"Wifi is disabled\n",b"Active default network: none\n")
    unsettled=(b"1\n",b"1\n",canon[2],canon[3])
    preflight_probe([canon,canon])
    preflight_probe([canon,unsettled,canon,canon])
    for failure in ("CONFIG","STICKY","STDERR","MALFORMED","DEADLINE"):
        preflight_probe([canon],failure)
    preflight_probe([],wrong_uid=True)
    preflight_probe([],wrong_user=True)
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
    reject(lambda:language_only(want,want,"zh"))
    # Exact inherited core plus-one contract against the full extended fixture,
    # including unrelated peers, sequence, schema and MISSING preference.
    db.execute("UPDATE item SET quantity=4.0,updated_at=7 WHERE id=1")
    db.execute("INSERT INTO stock_record VALUES(10208,1,'IN',1.0,3.0,4.0,NULL,'MANUAL','Quick add',NULL,7)")
    written=canon()
    expected_plus(want,written,7,7)
    for field in ("schema","meta","prefs"):
        bad=copy.deepcopy(written);bad[field]="changed"
        reject(lambda:expected_plus(want,bad,7,7))
    for table in ("category","item","stock_record","sqlite_sequence"):
        bad=copy.deepcopy(written);bad["data"][table]=bad["data"][table][:-1]
        reject(lambda:expected_plus(want,bad,7,7))
    reject(lambda:expected_plus(want,written,8,9))
    reject(lambda:expected_plus(want,written,1,6))
    # Fixed diagnostic booleans on exact existing assembled typed snapshots.
    # Add unchanged synthetic metadata/tables to this in-memory fixture only;
    # no SQLite/guest or product change and no real values in the receipt.
    b=copy.deepcopy(want);a=copy.deepcopy(written)
    for key in ("category_rule","form_memo","barcode_memo","room_master_table","android_metadata"):
        b["data"][key]=a["data"][key]=((typed("private-synthetic-peer-sentinel"),),)
    def diagnostic_delta(target,lower=7,upper=7,hold=False):
        old=PHASE
        try:
            phase("ESSENTIAL_POST_WRITE_EXACT_DELTA")
            with contextlib.redirect_stdout(io.StringIO()) as receipt:
                if hold:reject(lambda:expected_plus(b,target,lower,upper))
                else:expected_plus(b,target,lower,upper)
            result=receipt.getvalue()
            check("private-synthetic-peer-sentinel" not in result and "UpgradeActiveA" not in result
                  and "Quick add" not in result)
            return result
        finally:phase(old)
    yes=diagnostic_delta(a)
    for label in ("SCHEMA","META","PREFS","ACTIVE_ITEM","PEER_ITEMS","ITEM_ROWS","STOCK_RECORD_ROWS","SEQUENCES",
                  "CATEGORY_ROWS","CATEGORY_RULE_ROWS","FORM_MEMO_ROWS","BARCODE_MEMO_ROWS","ROOM_METADATA","ANDROID_METADATA"):
        check("QA_SIGNED_ESSENTIAL_POST_WRITE_"+label+"_EXACT=YES" in yes)
    check("QA_SIGNED_ESSENTIAL_POST_WRITE_ALL_TYPED_EQUAL=YES" in yes)
    for field in ("schema","meta","prefs"):
        bad=copy.deepcopy(a);bad[field]="private-synthetic-peer-sentinel"
        out=diagnostic_delta(bad,hold=True)
        check("POST_WRITE_"+field.upper()+"_EXACT=NO" in out and "ALL_TYPED_EQUAL=NO" in out)
    for key,label in (("category","CATEGORY_ROWS"),("item","PEER_ITEMS"),("stock_record","STOCK_RECORD_ROWS"),
                      ("sqlite_sequence","SEQUENCES"),("category_rule","CATEGORY_RULE_ROWS"),
                      ("form_memo","FORM_MEMO_ROWS"),("barcode_memo","BARCODE_MEMO_ROWS"),
                      ("room_master_table","ROOM_METADATA"),("android_metadata","ANDROID_METADATA")):
        bad=copy.deepcopy(a);bad["data"][key]=bad["data"][key][:-1]
        out=diagnostic_delta(bad,hold=True)
        check("POST_WRITE_"+label+"_EXACT=NO" in out and "ALL_TYPED_EQUAL=NO" in out)
    bad=copy.deepcopy(a);rows0=list(bad["data"]["item"]);row0=list(find_item(bad,ACTIVE))
    row0[TABLES["item"].index("quantity")]=typed(4)
    rows0[rows0.index(find_item(bad,ACTIVE))]=tuple(row0);bad["data"]["item"]=tuple(rows0)
    out=diagnostic_delta(bad,hold=True)
    check("ACTIVE_ITEM_EXACT=NO" in out and "PEER_ITEMS_EXACT=YES" in out and "ALL_TYPED_EQUAL=NO" in out)
    out=diagnostic_delta(a,8,9,True)
    check("DELTA_TIMESTAMP_EXACT=NO" in out and "FINAL_TYPED_EQUALITY" not in out)
    db.close()
    # Exact existing action trace: no new snapshots, waits, device calls or
    # tap retry; diagnostics are silent outside the one post-write phase.
    class PostWriteLocatorFake:
        def __init__(self,fail=None):
            self.trace=[];self.fail=fail;self.snaps=0
        def event(self,label):
            self.trace.append(label)
            if self.fail==label:raise Hold()
        def offline(self):self.event("offline")
        def current(self):self.event("current")
        def wait(self,finder):
            self.event("wait");return finder("initial")
        def snapshot(self):
            self.snaps+=1;label="snapshot"+str(self.snaps);self.event(label);return label
        def bounds(self,node):
            self.event("bounds:"+node)
            return (0,0,10,10) if node!="shift" else (1,1,11,11)
        def locator(self,root,node):self.event("locator:"+root);return "same" if node!="changed" else "different"
        def shell(self,*args):
            check(args==("input","tap","5","5"));self.event("tap")
    def post_action(fake,mode=None,active=True,hold=False):
        old=PHASE
        try:
            phase("ESSENTIAL_POST_WRITE_EXACT_DELTA" if active else "OLD_UI_SEED")
            def finder(root):
                fake.event("finder:"+root)
                if mode=="first_missing" and root=="snapshot1":return None
                if mode=="second_shift" and root=="snapshot2":return "shift"
                if mode=="signature_changed" and root=="snapshot2":return "changed"
                return "target"
            with contextlib.redirect_stdout(io.StringIO()) as receipt:
                if hold:reject(lambda:FeatureDevice.act_scoped(fake,finder))
                else:FeatureDevice.act_scoped(fake,finder)
            return receipt.getvalue()
        finally:phase(old)
    fake=PostWriteLocatorFake();out=post_action(fake)
    exact_trace=["offline","wait","finder:initial","snapshot1","finder:snapshot1","bounds:target","bounds:target",
                 "locator:snapshot1","bounds:target","snapshot2","finder:snapshot2","bounds:target",
                 "locator:snapshot2","offline","current","tap","offline"]
    check(fake.trace==exact_trace and "TAP_SHELL_ENTRY" in out and "TAP_SHELL_RETURNED" in out)
    silent=PostWriteLocatorFake();check(post_action(silent,active=False)=="" and silent.trace==exact_trace)
    for failure,label in (("wait","LOCATOR_INITIAL_WAIT"),("snapshot1","LOCATOR_FIRST_SNAPSHOT"),
                          ("snapshot2","LOCATOR_SECOND_SNAPSHOT"),("current","LOCATOR_FINAL_OFFLINE_OWNER"),("tap","TAP_SHELL_ENTRY")):
        fake=PostWriteLocatorFake(failure);out=post_action(fake,hold=True)
        check(fake.trace==exact_trace[:exact_trace.index(failure)+1] and label in out and "TAP_SHELL_RETURNED" not in out)
    for mode,label in (("first_missing","LOCATOR_FIRST_BOUNDS_EXACT=NO"),
                       ("second_shift","LOCATOR_SECOND_BOUNDS_SIGNATURE_EXACT=NO"),
                       ("signature_changed","LOCATOR_SECOND_BOUNDS_SIGNATURE_EXACT=NO")):
        fake=PostWriteLocatorFake();out=post_action(fake,mode,hold=True)
        check(label in out and "tap" not in fake.trace and "TAP_SHELL_ENTRY" not in out)

    # V8 exact read-only search admission and guarded actions. Synthetic
    # hierarchy only; no real UI, user data, IME or storage.
    check(search_ime_shown("Current Input Method Manager state:\n  mInputShown=true\n"))
    check(not search_ime_shown("Current Input Method Manager state:\r\n  mInputShown=false\r\n"))
    for raw_ime in ("", " mInputShown=true\n", "  mInputShown=true\n  mInputShown=false\n",
                    "  mInputShown=true\nchild mInputShown=false\n", "  minputshown=true\n",
                    "  mInputShown=true\n  mInputShown : false\n", "  mInputShown=true\r",
                    "  mInputShown=true\n  mInput\nShown=false\n"):
        reject(lambda:search_ime_shown(raw_ime))
    from types import SimpleNamespace
    # Fixed categories for the same prior parser admission. Actual raw
    # snapshots are never printed, copied, or inferred by these fixtures.
    for raw_ime,expected,label in (
            ("Current Input Method Manager state:\n  mInputShown=true\n",True,"IME_GLOBAL_TOKEN_EXACT_YES"),
            ("Current Input Method Manager state:\r\n  mInputShown=false\r\n",False,"IME_RAW_FRAMING_CRLF"),
            ("  mInputShown=true",True,"IME_RAW_FRAMING_NO_EOL"),
            ("private-synthetic-unrelated",None,"IME_RESERVED_ZERO"),
            ("  mInputShown=true\n  mInputShown=true\n",None,"IME_RESERVED_MULTIPLE_SAME_BOOLEAN"),
            ("  mInputShown=true\n  mInputShown=false\n",None,"IME_RESERVED_MULTIPLE_BOOLEAN_CONFLICT"),
            ("  mInputShown=true\n  mInputShown=private-synthetic-value\n",None,"IME_RESERVED_MULTIPLE_NONCANONICAL"),
            ("  minputshown=true\n",None,"IME_RESERVED_SINGLE_NONCANONICAL"),
            ("  mInputShown=private-synthetic-value\n",None,"IME_RESERVED_SINGLE_NONCANONICAL"),
            (" mInputShown=true\n",None,"IME_CANONICAL_LINE_ZERO"),
            ("  mInputShown=true\nchild mInputShown=private-synthetic-value\n",None,"IME_GLOBAL_TOKEN_MULTIPLE"),
            ("  mInputShown=true\n  mInput\nShown=false\n",None,"IME_RESERVED_PARTIAL_REJECT"),
            ("  mInputShown=true\nother\r\n",None,"IME_RAW_FRAMING_REJECT"),
            ("  mInputShown=true\r",None,"IME_RAW_FRAMING_REJECT"),
            ("other\x00\n  mInputShown=true\n",None,"IME_RAW_CONTROL_REJECT"),
            ("other\u2028\n  mInputShown=true\n",None,"IME_RAW_CONTROL_REJECT"),
            (b"  mInputShown=true\n",None,"IME_RAW_TYPE_REJECT")):
        fake=SimpleNamespace(_search_diagnostics={"count":0,"last":"START"})
        with contextlib.redirect_stdout(io.StringIO()) as receipt:
            if expected is None:reject(lambda:search_ime_shown(raw_ime,fake))
            else:check(search_ime_shown(raw_ime,fake) is expected)
        out=receipt.getvalue()
        check(label in out and "private-synthetic" not in out and "mInputShown" not in out
              and "Current Input Method Manager" not in out)
    def check_ime_command(raw,stderr=b"",rc=0,expected=None,cleanup=False,invalid_utf8=False):
        fake=FeatureDevice("emulator-5562","inventory",Path("/fixture"));trace=[]
        fake.current=lambda:trace.append("current");fake.offline=lambda:trace.append("offline")
        def bounded(args,timeout,stdout_cap,stderr_cap):
            check(args==["adb","-s","emulator-5562","shell","dumpsys","input_method"]
                  and timeout==30 and stdout_cap==2*1024*1024 and stderr_cap==8192)
            trace.append("bounded")
            if cleanup:raise CleanupHold()
            return SimpleNamespace(returncode=rc,stdout=raw,stderr=stderr)
        fake._search_diagnostics={"count":0,"last":"START"}
        with patch.dict(globals(),{"bounded_run":bounded}),contextlib.redirect_stdout(io.StringIO()) as receipt:
            if cleanup:
                try:fake.search_ime()
                except CleanupHold:pass
                else:raise AssertionError("sticky IME cleanup swallowed")
            elif invalid_utf8:
                try:fake.search_ime()
                except UnicodeDecodeError:pass
                else:raise AssertionError("invalid UTF8 admitted")
            elif expected is None:reject(fake.search_ime)
            else:check(fake.search_ime() is expected)
        check(trace==["current","offline","bounded"]+([] if expected is None else ["current","offline"]))
        text=receipt.getvalue()
        check("mInputShown" not in text)
        if cleanup:check("IME_COMMAND_ENTRY" in text and "IME_COMMAND_RC_" not in text)
        elif rc:check("IME_COMMAND_RC_NONZERO" in text and "IME_COMMAND_STDERR_" not in text)
        elif stderr:check("IME_COMMAND_STDERR_NONEMPTY" in text and "IME_PARSER_ENTRY" not in text)
        elif invalid_utf8:check("IME_UTF8_INVALID" in text and "IME_UTF8_VALID" not in text and "IME_RESERVED_" not in text)
        elif expected is None:check("IME_PARSER_ENTRY" in text and "IME_UTF8_VALID" in text
                                     and "IME_PARSER_SHOWN" not in text and "IME_PARSER_HIDDEN" not in text)
        else:check(("IME_PARSER_SHOWN" if expected else "IME_PARSER_HIDDEN") in text and "IME_UTF8_VALID" in text
                   and "IME_CURRENT_OFFLINE_POST_EXACT" in text)
        fake._search_diagnostics=None
    check_ime_command(b"  mInputShown=true\n",expected=True)
    check_ime_command(b"  mInputShown=false\r\n",expected=False)
    check_ime_command(b"  mInputShown=true\n",stderr=b" ")
    check_ime_command(b"  mInputShown=true\n",rc=1)
    check_ime_command(b"  mInputShown=unknown\n")
    check_ime_command(b"private-synthetic-\xff",invalid_utf8=True)
    check_ime_command(b"",cleanup=True)
    # Actual inherited wait/snapshot/current call boundaries; diagnostic
    # categories must not change ordinary Hold retry or sticky stop.
    def diagnostic_wait(mode,active=True):
        fake=FeatureDevice("emulator-5562","inventory",Path("/fixture"));trace=[];seen=0
        fake._search_diagnostics={"count":0,"last":"START"} if active else None
        def snapshot():
            nonlocal seen
            seen+=1;trace.append("snapshot")
            if mode=="snapshot_cleanup":raise CleanupHold("private-synthetic-sticky")
            if mode=="snapshot_retry" and seen==1:raise Hold("private-synthetic-snapshot")
            return "private-synthetic-root"
        def predicate(root):
            check(root=="private-synthetic-root");trace.append("predicate")
            if mode=="predicate_cleanup":raise CleanupHold("private-synthetic-sticky")
            if mode=="predicate_hold":raise Hold("private-synthetic-predicate")
            return None if mode=="deadline" else True
        fake.snapshot=snapshot
        clock=iter((0,0,1,21))
        with patch.object(time,"monotonic",side_effect=lambda:next(clock)),patch.object(time,"sleep",side_effect=lambda value:trace.append(("sleep",value))),contextlib.redirect_stdout(io.StringIO()) as receipt:
            try:fake.wait(predicate)
            except CleanupHold:status="CLEANUP"
            except Hold:status="HOLD"
            else:status="PASS"
        output=receipt.getvalue();check("private-synthetic" not in output)
        return trace,status,output
    for mode,expected,status in (
            ("snapshot_cleanup",["snapshot"],"CLEANUP"),
            ("snapshot_retry",["snapshot",("sleep",0.6),"snapshot","predicate"],"PASS"),
            ("predicate_cleanup",["snapshot","predicate"],"CLEANUP"),
            ("predicate_hold",["snapshot","predicate"],"HOLD"),
            ("deadline",["snapshot","predicate",("sleep",0.6),"snapshot","predicate",("sleep",0.6)],"HOLD")):
        a,s,report=diagnostic_wait(mode);b,t,silent=diagnostic_wait(mode,False)
        check(a==b==expected and s==t==status and silent=="")
        marker={"snapshot_cleanup":"WAIT_SNAPSHOT_CLEANUP_HOLD","snapshot_retry":"WAIT_SNAPSHOT_HOLD",
                "predicate_cleanup":"WAIT_PREDICATE_CLEANUP_HOLD","predicate_hold":"WAIT_PREDICATE_HOLD",
                "deadline":"WAIT_DEADLINE_HOLD"}[mode]
        check(marker in report)
    def diagnostic_snapshot(active):
        fake=FeatureDevice("emulator-5562","inventory",Path("/fixture"));trace=[]
        fake._search_diagnostics={"count":0,"last":"START"} if active else None
        fake.owner_now=lambda:trace.append("owner")
        def current_window():
            trace.append("window")
            return [fake.pkg+"/.MainActivity"],[fake.pkg+"/.MainActivity"]
        fake.activity_window=current_window
        def shell(*args,timeout=30):
            trace.append(args)
            if args[0]=="rm":return ""
            if args[0]=="uiautomator":return "dumped to: private-synthetic-path"
            if args[0]=="head":return '<hierarchy><node package="'+fake.pkg+'" text="private-synthetic-value"/></hierarchy>'
            raise AssertionError("unexpected synthetic snapshot command")
        fake.shell=shell
        with contextlib.redirect_stdout(io.StringIO()) as receipt:root=fake.snapshot()
        check(root.tag=="hierarchy" and "private-synthetic" not in receipt.getvalue())
        return trace,receipt.getvalue()
    a,out=diagnostic_snapshot(True);b,silent=diagnostic_snapshot(False)
    check(a==b and len(a)==7 and silent=="" and "SNAPSHOT_CURRENT_POST_EXACT" in out)
    cap=SimpleNamespace(_search_diagnostics={"count":0,"last":"START"})
    with contextlib.redirect_stdout(io.StringIO()) as receipt:
        for unused in range(140):search_diag(cap,"FIELD_TEXT_MATCH_NO")
    check(len(receipt.getvalue().splitlines())==129 and cap._search_diagnostics["count"]==129
          and cap._search_diagnostics["last"]=="FIELD_TEXT_MATCH_NO" and cap._search_diagnostics["field"]=="FIELD_TEXT_MATCH_NO")
    def search_fixture(query="",focused=False,qty=3,region_package=PKG,foreign_overlap=False,
                       extra_plus=False,extra_count=False,cross_row=False,other_editor=False,shift=False):
        r=ET.Element("hierarchy")
        def node(parent,box,role="android.view.View",text="",desc="",package=PKG,
                 click=False,long=False,scroll=False,focusable=False,focused=False):
            attrs={"package":package,"class":role,"bounds":box,"text":text,"content-desc":desc,
                   "enabled":"true","clickable":str(click).lower(),"long-clickable":str(long).lower(),
                   "scrollable":str(scroll).lower(),"focusable":str(focusable).lower(),
                   "focused":str(focused).lower(),"checkable":"false","checked":"false"}
            return ET.SubElement(parent,"node",attrs)
        body=node(r,"[0,0][1080,1920]")
        node(body,"[20,20][400,80]",text="Inventory")
        field=node(body,"[30,100][1010,180]" if not shift else "[30,110][1010,190]",
                   "android.widget.EditText",text=SEARCH_PLACEHOLDER if query=="" else query,
                   click=True,long=True,focusable=True,focused=focused)
        # A separate Recent label outside the list is not a stock row.
        node(body,"[30,190][350,240]",text=ACTIVE,click=True)
        region=node(body,"[10,300][1070,1700]","android.widget.ScrollView",package=region_package,scroll=True)
        row=node(region,"[30,350][1040,480]")
        node(row,"[40,360][420,450]",text=ACTIVE,click=True)
        node(row,"[550,370][710,440]",desc=f"Count physical stock: {ACTIVE}, recorded {qty} pcs",click=True)
        plus=node(row,"[760,370][850,440]",desc=f"Add stock: {ACTIVE}",click=True,focusable=True)
        node(body,"[900,1740][1040,1860]",desc="Add Stock",click=True)
        node(body,"[0,1860][540,1920]",text="Inventory",click=True,focusable=True)
        node(body,"[540,1860][1080,1920]",text="Stats",click=True,focusable=True)
        if foreign_overlap:node(body,"[780,380][830,430]",package="other.example",click=True)
        if extra_plus:node(body,"[30,180][350,240]",desc=f"Add stock: {ACTIVE}",click=True)
        if extra_count:node(body,"[30,180][350,240]",desc=f"Count physical stock: {ACTIVE}, recorded {qty} pcs",click=True)
        if cross_row:node(region,"[30,500][350,580]",text=ACTIVE)
        if other_editor:node(body,"[30,250][350,290]","android.widget.EditText",click=True,focusable=True)
        return r,field,region,plus
    dev=FeatureDevice("emulator-5562","inventory",Path("/fixture"));dev.width,dev.height=1080,1920
    blank,field,region,plus=search_fixture()
    sig=dev.locator(blank,field);box=dev.bounds(field)
    check(dev.search_field(blank,"",sig,False) is field and dev.search_hit(blank,field))
    check(dev.search_field(blank,"",sig,True) is None)
    # Canonical all-node focus, not just the chosen app editor. Competing
    # owned/foreign/noneditor and malformed/missing focused attributes fail.
    for value in ("true","unknown",None):
        for pkg in (PKG,"other.example"):
            for initial in (True,False):
                bad,field0,_,_=search_fixture("" if initial else ACTIVE,not initial)
                other=next(n for n in bad.iter("node") if n.get("text")=="Stats")
                other.set("package",pkg)
                if value is None:other.attrib.pop("focused")
                else:other.set("focused",value)
                check(dev.search_field(bad,"" if initial else ACTIVE,sig,not initial) is None)
                if not initial:check(dev.search_pin(bad,sig) is None)
    for value in ("true","unknown",None):
        bad,field0,_,_=search_fixture()
        competitor=copy.deepcopy(next(n for n in bad.iter("node") if n.get("text")=="Inventory"))
        competitor.set("bounds","[500,120][550,160]");competitor.set("text","")
        if value is None:competitor.attrib.pop("focused")
        else:competitor.set("focused",value)
        bad[0].append(competitor)
        check(not dev.search_hit(bad,field0))
    bad,field0,_,_=search_fixture()
    bad[0].set("bounds","[0,0][1000,1920]")
    check(not dev.search_owned_chain(bad,field0) and dev.search_field(bad,"",sig,False) is None
          and not dev.search_hit(bad,field0))
    # Inner geometry/ownership before the exact root must also be complete,
    # not merely the final field or region bounds. Fresh locally pinned field
    # inside a contradictory intermediate wrapper must still fail.
    for kind in ("narrow","malformed","foreign"):
        bad,field0,_,_=search_fixture()
        body=bad[0];index=list(body).index(field0);body.remove(field0)
        wrapper=copy.deepcopy(body);wrapper[:]=[]
        wrapper.set("bounds","[30,100][200,180]" if kind=="narrow" else ("invalid" if kind=="malformed" else "[0,0][1080,1920]"))
        if kind=="foreign":wrapper.set("package","other.example")
        wrapper.append(field0);body.insert(index,wrapper)
        fresh=dev.locator(bad,field0)
        check(not dev.search_owned_chain(bad,field0) and dev.search_field(bad,"",fresh,False) is None
              and not dev.search_hit(bad,field0))
    for kind in ("narrow","malformed","foreign"):
        bad,field0,region0,_=search_fixture(ACTIVE,True)
        body=bad[0];index=list(body).index(region0);body.remove(region0)
        wrapper=copy.deepcopy(body);wrapper[:]=[]
        wrapper.set("bounds","[0,0][1000,1920]" if kind=="narrow" else ("invalid" if kind=="malformed" else "[0,0][1080,1920]"))
        if kind=="foreign":wrapper.set("package","other.example")
        wrapper.append(region0);body.insert(index,wrapper)
        check(not dev.search_owned_chain(bad,region0) and dev.search_pin(bad,sig) is None)
    bad,_,_,_=search_fixture()
    duplicate=copy.deepcopy(next(n for n in bad.iter("node") if n.get("text")=="Inventory"));bad[0].append(duplicate)
    check(dev.search_field(bad,"",sig,False) is None)
    bad,_,_,_=search_fixture()
    first_title=next(n for n in bad.iter("node") if n.get("text")=="Inventory");first_title.set("bounds","[10,300][300,340]")
    check(dev.search_field(bad,"",sig,False) is None)
    filled,field,region,plus=search_fixture(ACTIVE,True)
    pin=dev.search_pin(filled,sig)
    check(pin is not None and dev.search_row(filled,pin,3) is not None and dev.search_row(filled,pin,3,True) is plus)
    check(len(dev.text(filled,ACTIVE))==3 and len(dev.text(region,ACTIVE))==1)
    for value in ("true","unknown",None):
        bad,field0,reg0,plus0=search_fixture(ACTIVE,True)
        competitor=copy.deepcopy(next(n for n in bad.iter("node") if n.get("text")=="Inventory"))
        competitor.set("bounds","[780,380][830,430]");competitor.set("text","")
        if value is None:competitor.attrib.pop("focused")
        else:competitor.set("focused",value)
        bad[0].append(competitor)
        check(not dev.search_hit(bad,plus0,reg0) and dev.search_row(bad,pin,3,True) is None)
        fake=FeatureDevice("emulator-5562","inventory",Path("/fixture"));fake.width,fake.height=1080,1920
        fake.offline=lambda:None;fake.current=lambda:None;calls=[]
        fake.snapshot=lambda:bad
        def wait_blocked(finder,seconds=20):
            result=finder(fake.snapshot());check(result is not None);return result
        fake.wait=wait_blocked;fake.shell=lambda *cmd:calls.append(cmd)
        reject(lambda:fake.act_scoped(lambda r:fake.search_row(r,pin,3,True)))
        check(calls==[])
    for kind in ("extra_plus","extra_count","cross_row","other_editor","shift"):
        bad,*_=search_fixture(ACTIVE,True,**{kind:True})
        check(dev.search_row(bad,pin,3,True) is None)
    bad,*_=search_fixture(ACTIVE,True,region_package="other.example")
    check(dev.search_row(bad,pin,3,True) is None)
    bad,*_=search_fixture(ACTIVE,True,foreign_overlap=True)
    check(dev.search_row(bad,pin,3,True) is None)
    bad,field1,reg1,_=search_fixture(ACTIVE,True)
    # A global plus/count outside the recognized list can never be the action.
    outside=next(n for n in reg1.iter("node") if n.get("content-desc")==f"Add stock: {ACTIVE}")
    parents={child:parent for parent in bad.iter() for child in parent}
    parents[outside].remove(outside);bad[0].append(outside)
    check(dev.search_row(bad,pin,3,True) is None)
    bad,field1,_,_=search_fixture()
    bad[0].append(ET.Element("node",{"package":"other.example","class":"android.view.View","bounds":"unknown",
        "enabled":"true","clickable":"true"}))
    check(not dev.search_hit(bad,field1))
    # Actual source search_inventory with fake owners/snapshots/IME and shell.
    # One fixed text and focus tap, optional one known IME Back; no stock tap.
    def run_search(qty,shown=True,contradict=False,wrong_focus=False,wrong_query=False,foreign=False,back_stays_shown=False,
                   focus_fault=None,pin_fault=None,cleanup_fault=None,cleanup_after=1):
        fake=FeatureDevice("emulator-5562","inventory",Path("/fixture"));fake.width,fake.height=1080,1920
        trace=[];state={"focused":False,"query":"","ime":shown,"read_ime":0,"filled_snapshots":0}
        fake.continuity_inventory=lambda:trace.append(("route",))
        fake.offline=lambda:trace.append(("offline",))
        fake.current=lambda:trace.append(("current",))
        def snapshot():
            trace.append(("snapshot",))
            if state["query"]==ACTIVE:
                state["filled_snapshots"]+=1
                if cleanup_fault is not None and state["filled_snapshots"]>=cleanup_after:raise cleanup_fault
            shift=(state["query"]==ACTIVE and (pin_fault=="prefill" or
                   pin_fault=="fresh" and state["filled_snapshots"]==2 or
                   pin_fault=="between" and state["read_ime"]==1))
            root=search_fixture(state["query"],state["focused"],qty,foreign_overlap=foreign,shift=shift)[0]
            faulty=(focus_fault=="initial" and not state["focused"] and state["query"]=="" or
                    focus_fault=="before_text" and state["focused"] and state["query"]=="" or
                    focus_fault=="after_text" and state["query"]==ACTIVE and state["read_ime"]==0 or
                    focus_fault=="before_back" and state["read_ime"]==1 or
                    focus_fault=="after_back" and state["read_ime"]>=3)
            if faulty:
                other=next(n for n in root.iter("node") if n.get("text")=="Stats")
                other.set("package","other.example" if focus_fault in ("before_back","after_text") else PKG)
                if focus_fault=="after_back":other.attrib.pop("focused")
                else:other.set("focused","unknown" if focus_fault=="after_text" else "true")
            return root
        fake.snapshot=snapshot
        def wait(predicate,seconds=20):
            trace.append(("wait",seconds));value=predicate(snapshot());check(value is not None and value is not False);return value
        fake.wait=wait
        def shell(*cmd):
            trace.append(("shell",*cmd))
            if cmd==("input","tap","520","140"):state["focused"]=not wrong_focus
            elif cmd==("input","text",ACTIVE):state["query"]="other" if wrong_query else ACTIVE
            elif cmd==("input","keyevent","KEYCODE_BACK"):state["ime"]=back_stays_shown
            else:raise AssertionError("unexpected synthetic search input")
        fake.shell=shell
        def ime():
            trace.append(("ime",));state["read_ime"]+=1
            if contradict and state["read_ime"]==2:return not shown
            return state["ime"]
        fake.search_ime=ime
        old=PHASE
        try:
            phase("ESSENTIAL_POST_WRITE_EXACT_DELTA" if qty==3 else "ESSENTIAL_POST_WRITE_RESTART_EQUAL")
            with contextlib.redirect_stdout(io.StringIO()) as receipt:
                try:result=fake.search_inventory(qty)
                except CleanupHold:raise
                except Hold:result=None
            check("UpgradeActiveA" not in receipt.getvalue() and "520" not in receipt.getvalue())
            check(getattr(fake,"_search_diagnostics",None) is None)
        finally:phase(old)
        return result,trace,receipt.getvalue()
    for qty in (3,4):
        for shown in (True,False):
            pin0,trace,receipt=run_search(qty,shown)
            check(pin0 is not None and "SCOPED_RESULT_RETURNED" in receipt)
            actual=[x[1:] for x in trace if x[0]=="shell"]
            expected=[("input","tap","520","140"),("input","text",ACTIVE)]
            if shown:expected.append(("input","keyevent","KEYCODE_BACK"))
            check(actual==expected and sum(x==("ime",) for x in trace)==3)
    for arg in ("contradict","wrong_focus","wrong_query"):
        pin0,trace,receipt=run_search(3,**{arg:True});check(pin0 is None)
        actual=[x[1:] for x in trace if x[0]=="shell"]
        check(("input","keyevent","KEYCODE_BACK") not in actual and "SCOPED_RESULT_RETURNED" not in receipt)
        if arg=="wrong_focus":check(actual==[("input","tap","520","140")])
        elif arg=="wrong_query":check(actual==[("input","tap","520","140"),("input","text",ACTIVE)])
    # Inject a diagnostic output error during a real source search cleanup
    # unwind. New summary logging cannot mask the original sticky exception.
    sticky=CleanupHold("private-synthetic-sticky-sentinel");real_print=print;failed=[]
    def broken_print(*args,**kwargs):
        if args and type(args[0]) is str and args[0].startswith("QA_SIGNED_ESSENTIAL_SEARCH_DIAG"):
            failed.append(True);raise OSError("private-synthetic-output-sentinel")
        return real_print(*args,**kwargs)
    with patch("builtins.print",side_effect=broken_print):
        try:run_search(3,cleanup_fault=sticky)
        except CleanupHold as exc:check(exc is sticky)
        else:raise AssertionError("diagnostic output masked sticky cleanup")
    check(len(failed)==1)
    # Every V10-added phase marker is now optional under the same stateful
    # output-failure guard. Preserve old V9 marker semantics and exact action
    # trace even if any one new marker's output raises. No retry of that log.
    common=("FOCUSED_TEXT_WAIT_RETURNED","FOCUSED_TEXT_PREFILL_EXACT","FOCUSED_TEXT_FRESH_EXACT",
            "IME_FIRST_READ","FOCUSED_TEXT_BETWEEN_EXACT","IME_SECOND_READ","IME_PAIR_EXACT","IME_FINAL_READ")
    base_prefix="QA_SIGNED_ESSENTIAL_SEARCH_STAGE="
    optional={base_prefix+name for name in (*common,"IME_FIRST_SHOWN","IME_FIRST_HIDDEN","IME_SECOND_SHOWN","IME_SECOND_HIDDEN")}
    for shown in (True,False):
        base_pin,base_trace,base_receipt=run_search(3,shown=shown)
        check(base_pin is not None)
        base_lines=base_receipt.splitlines()
        for label in (*common,"IME_FIRST_"+("SHOWN" if shown else "HIDDEN"),"IME_SECOND_"+("SHOWN" if shown else "HIDDEN")):
            target=base_prefix+label;calls=[]
            def stage_output(*args,**kwargs):
                if args and args[0]==target:
                    calls.append(True);raise OSError("private-optional-stage-output")
                return real_print(*args,**kwargs)
            with patch("builtins.print",side_effect=stage_output):
                pin0,trace,receipt=run_search(3,shown=shown)
            check(pin0==base_pin and trace==base_trace and calls==[True])
            i=base_lines.index(target)
            expected=base_lines[:i]+[line for line in base_lines[i+1:]
                        if not line.startswith("QA_SIGNED_ESSENTIAL_SEARCH_DIAG") and line not in optional]
            check(receipt.splitlines()==expected and "SCOPED_RESULT_RETURNED" in receipt)
    # A genuine later sticky cleanup after a failed new phase emission must
    # still be the exact original exception; no new marker can mask it.
    target=base_prefix+"FOCUSED_TEXT_WAIT_RETURNED";calls=[]
    def stage_output(*args,**kwargs):
        if args and args[0]==target:
            calls.append(True);raise OSError("private-optional-stage-output")
        return real_print(*args,**kwargs)
    with patch("builtins.print",side_effect=stage_output):
        try:run_search(3,cleanup_fault=sticky,cleanup_after=2)
        except CleanupHold as exc:check(exc is sticky)
        else:raise AssertionError("optional phase output masked later sticky cleanup")
    check(calls==[True])
    pin0,trace,receipt=run_search(3,wrong_query=True)
    check(pin0 is None and "FIELD_TEXT_MATCH_NO" in receipt and "FOCUSED_TEXT_WAIT_RETURNED" not in receipt)
    pin0,trace,receipt=run_search(3,focus_fault="after_text")
    check(pin0 is None and "GLOBAL_FOCUS_FLAGS_UNKNOWN" in receipt)
    for fault,label,ime_count in (("prefill","FILLED_PREFILL_BOUNDS_NO",0),
                                  ("fresh","FILLED_FRESH_BOUNDS_NO",0),
                                  ("between","FILLED_BETWEEN_BOUNDS_NO",1)):
        pin0,trace,receipt=run_search(3,pin_fault=fault)
        check(pin0 is None and label in receipt and len([x for x in trace if x[0]=="ime"])==ime_count)
        check([x[1:] for x in trace if x[0]=="shell"]==[("input","tap","520","140"),("input","text",ACTIVE)])
    for fault in ("initial","before_text","after_text","before_back","after_back"):
        pin0,trace,receipt=run_search(3,focus_fault=fault)
        check(pin0 is None and "SCOPED_RESULT_RETURNED" not in receipt)
        actual=[x[1:] for x in trace if x[0]=="shell"]
        expected=[] if fault=="initial" else [("input","tap","520","140")]
        if fault in ("after_text","before_back","after_back"):expected.append(("input","text",ACTIVE))
        if fault=="after_back":expected.append(("input","keyevent","KEYCODE_BACK"))
        check(actual==expected)
    pin0,trace,receipt=run_search(3,back_stays_shown=True)
    check(pin0 is None and "IME_HIDDEN_CONFIRMED" not in receipt
          and [x[1:] for x in trace if x[0]=="shell"]==[("input","tap","520","140"),
              ("input","text",ACTIVE),("input","keyevent","KEYCODE_BACK")])
    # One +1 remains the actual old act_scoped; search-result action gate is
    # stronger and no additional stock action is called from either search.
    actual=dev.search_row(filled,pin,3,True);check(actual is plus)
    for blocked in (False,True):
        fake=FeatureDevice("emulator-5562","inventory",Path("/fixture"));fake.width,fake.height=1080,1920
        calls=[];fake.offline=lambda:calls.append("offline");fake.current=lambda:calls.append("current")
        fake.snapshot=lambda:search_fixture(ACTIVE,True,foreign_overlap=blocked)[0]
        def wait_action(finder,seconds=20):
            result=finder(fake.snapshot());check(result is not None);return result
        fake.wait=wait_action
        fake.shell=lambda *cmd:calls.append(cmd)
        if blocked:reject(lambda:fake.act_scoped(lambda r:fake.search_row(r,pin,3,True)))
        else:fake.act_scoped(lambda r:fake.search_row(r,pin,3,True))
        check([x for x in calls if isinstance(x,tuple)]==([] if blocked else [("input","tap","805","405")]))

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

def run_main():
    try:
        try:main()
        except TransportCleanupHold:
            raise
        except CleanupHold:
            print("QA_SIGNED_FEATURE_HOLD=OWNED_COMMAND_CLEANUP_UNCONFIRMED",flush=True);sys.exit(3)
        except Exception as exc:
            if PHASE=="DRAFT_ASSET":
                if isinstance(exc,urllib.error.HTTPError):
                    status=draft_http_error(exc)
                elif isinstance(exc,urllib.error.URLError):status="TRANSPORT_ERROR"
                elif isinstance(exc,Hold):status="PIN_OR_POLICY_MISMATCH"
                else:status="UNEXPECTED_ERROR"
                fetch_diagnostic(status)
            print("QA_SIGNED_FEATURE_HOLD="+PHASE,flush=True);sys.exit(2)
    except TransportCleanupHold:
        # Also catches a close failure raised while handling a propagated
        # HTTPError above. Exit3 preserves the existing sticky fetch trap.
        fetch_diagnostic("HTTP_RESPONSE_CLEANUP_UNCONFIRMED")
        print("QA_SIGNED_FEATURE_HOLD=HTTP_RESPONSE_CLEANUP_UNCONFIRMED",flush=True);sys.exit(3)


if __name__=="__main__":
    run_main()
