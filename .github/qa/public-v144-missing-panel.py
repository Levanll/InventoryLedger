#!/usr/bin/env python3
"""Public original v1.4.4 MISSING panel diagnostic; no consent, upgrade or data access."""
import hashlib
import json
import os
from pathlib import Path
import re
import selectors
import signal
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET

REPO="Levanll/InventoryLedger"
PKG="cn.levanll.inventory"
COMP=PKG+"/"+PKG+".MainActivity"
SHORT=PKG+"/.MainActivity"
SERIAL="emulator-5562"
VERSION="1.4.4"
SOURCE="212d9b82cb778cbda02ed96c84a349e1dd82689c"
RELEASE=502544966
ASSET=971127028
SIZE=3041675
DIGEST="9070c2a68d0bd6a5dbad2e17e17362b2b2ccaaa421604a59d3fe725e877e0c98"
CERT="8a15bedb28f4b45fec8151a8a017c2a4ae91fee42b04d15b2d3c4a8226251fbd"
NAME="InventoryLedger-1.4.4.apk"
PUBLIC_URL="https://github.com/"+REPO+"/releases/download/v1.4.4/"+NAME
FP="google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys"
CAP=2*1024*1024
PHASE="START"

class Hold(Exception): pass
def check(x):
    if not x: raise Hold()
def emit(key,value="PASS"):
    print("QA_PUBLIC_OLD_DIAG_"+key+"="+value,flush=True)
def phase(key):
    global PHASE
    PHASE=key
    emit("STAGE",key)

class Redirect(Exception):
    def __init__(self,code,location):
        self.code,self.location=code,location

def close_response(fp):
    if fp is not None and not getattr(fp,"closed",False):fp.close()

class ClosedRedirect(urllib.request.HTTPRedirectHandler):
    # Every actual HTTP 30x entry closes the original unread. Exactly one
    # 302 from the canonical public browser GET may return a Location.
    def http_error_302(self,req,fp,code,msg,headers):
        try:
            check(code==302 and req.full_url==PUBLIC_URL and req.get_method()=="GET")
            values=headers.get_all("Location",[])
            check(len(values)==1 and not headers.get_all("URI",[]))
            raise Redirect(code,valid_location(values[0]))
        finally:
            close_response(fp)
    http_error_301=http_error_303=http_error_307=http_error_308=http_error_302
    http_error_300=http_error_304=http_error_305=http_error_306=http_error_309=http_error_302
    def redirect_request(self,req,fp,code,msg,headers,newurl):
        close_response(fp)
        raise Hold()

def request(url,accept):
    req=urllib.request.Request(url,method="GET",headers={
        "Accept":accept,"User-Agent":"inventory-public-old-diagnostic",
        "X-GitHub-Api-Version":"2022-11-28"})
    opener=urllib.request.build_opener(urllib.request.ProxyHandler({}),ClosedRedirect())
    return opener.open(req,timeout=20)

def pairs(items):
    out={}
    for k,v in items:
        check(k not in out)
        out[k]=v
    return out

def api(path):
    with request("https://api.github.com/repos/"+REPO+"/"+path,"application/vnd.github+json") as r:
        check(r.status==200)
        raw=r.read(CAP+1)
        check(len(raw)<=CAP)
        return json.loads(raw,object_pairs_hook=pairs)

def metadata():
    tag=api("git/ref/tags/v1.4.4")
    check(tag["ref"]=="refs/tags/v1.4.4" and tag["object"]=={
        "type":"commit","sha":SOURCE,"url":"https://api.github.com/repos/"+REPO+"/git/commits/"+SOURCE})
    rel=api("releases/"+str(RELEASE))
    check(rel["id"]==RELEASE and rel["tag_name"]=="v1.4.4" and rel["draft"] is False and
          rel["prerelease"] is False and rel["published_at"]=="2026-12-30T11:31:26Z" and
          rel["target_commitish"]=="original/inventory-v1.4.4-candidate-20261227" and len(rel["assets"])==1)
    a=rel["assets"][0]
    check(a["id"]==ASSET and a["name"]==NAME and a["state"]=="uploaded" and a["size"]==SIZE and
          a["digest"]=="sha256:"+DIGEST and a["browser_download_url"]==PUBLIC_URL)
    emit("PUBLIC_METADATA")

def valid_location(location):
    # Exact absolute ASCII location; no pre-normalization, backslash, empty
    # fragment marker, mixed-case scheme/authority or alternative port spelling.
    check(type(location) is str and 0<len(location)<=16384 and all(33<=ord(c)<=126 for c in location)
          and location.startswith("https://") and "\\" not in location and "#" not in location)
    u=urllib.parse.urlsplit(location);host=u.hostname
    check(u.scheme=="https" and host in {"release-assets.githubusercontent.com","objects.githubusercontent.com"}
          and u.netloc in (host,host+":443") and u.username is None and u.password is None and u.port in (None,443)
          and u.path.startswith("/") and not u.fragment)
    return location

def fingerprint(path):
    check(path.is_file() and not path.is_symlink())
    digest=hashlib.sha256()
    n=0
    with path.open("rb") as f:
        for chunk in iter(lambda:f.read(65536),b""):
            n+=len(chunk)
            check(n<=SIZE)
            digest.update(chunk)
    check(n==SIZE and digest.hexdigest()==DIGEST)

def fetch(root):
    phase("PUBLIC_REF_RELEASE")
    owned_root(root);metadata()
    phase("PUBLIC_ASSET_GET")
    target=root/"old.apk"
    check(not target.exists() and not target.is_symlink())
    try:
        with request(PUBLIC_URL,"application/octet-stream"):
            # The exact browser URL is expected to redirect once to approved asset storage.
            raise Hold()
    except Redirect as e:
        check(e.code==302)
        url=valid_location(e.location)
    start=time.monotonic()
    owned_root(root)
    with request(url,"application/octet-stream") as r:
        check(r.status==200)
        n=0
        with target.open("xb") as f:
            while True:
                check(time.monotonic()-start<180)
                part=r.read(min(65536,SIZE-n+1))
                check(time.monotonic()-start<180)
                if not part:break
                n+=len(part)
                check(n<=SIZE and time.monotonic()-start<180)
                owned_root(root);f.write(part)
    owned_root(root);fingerprint(target)
    emit("PUBLIC_BYTES")
    metadata();owned_root(root)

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

def bounded_run(cmd, timeout=30, stdout_cap=2*1024*1024, stderr_cap=65536, input_bytes=None):
    need(input_bytes is None and type(stdout_cap) is int and type(stderr_cap) is int and 0<stdout_cap<=SIZE+1 and 0<stderr_cap<=65536 and timeout>0,"COMMAND_INPUT_BOUND")
    argv=[str(x) for x in cmd]
    cap,errcap=stdout_cap,stderr_cap
    """Bound both pipes, keep exact leader unreaped until group cleanup is verified."""
    p=subprocess.Popen(argv,stdin=subprocess.DEVNULL,stdout=subprocess.PIPE,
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


def run(args,timeout=30,cap=CAP,strict=True):
    out=bounded_run(args,timeout,cap,min(cap,65536))
    check(out.returncode==0 and (not strict or not out.stderr))
    return out.stdout

def text(args,timeout=30,cap=CAP,strict=True):
    return run(args,timeout,cap,strict).decode("utf-8",errors="strict")

def identity(path):
    phase("PUBLIC_SIGNED_IDENTITY");fingerprint(path)
    tools=Path(os.environ["ANDROID_SDK_ROOT"])/"build-tools/34.0.0"
    v=text([tools/"apksigner","verify","--min-sdk-version","24","--verbose","--print-certs",path]).splitlines()
    for line in ("Verifies","Number of signers: 1","Verified using v2 scheme (APK Signature Scheme v2): true","Signer #1 certificate SHA-256 digest: "+CERT):
        check(v.count(line)==1)
    check(sum(x.startswith("Signer #") and "certificate SHA-256 digest:" in x for x in v)==1)
    b=text([tools/"aapt","dump","badging",path]).splitlines()
    row=[x for x in b if x.startswith("package:")]
    check(len(row)==1 and re.match(r"^package: name='"+re.escape(PKG)+r"' versionCode='10' versionName='1\.4\.4'(?: |$)",row[0]))
    check(b.count("sdkVersion:'24'")==1 and b.count("targetSdkVersion:'34'")==1 and not any(x.startswith("application-debuggable") for x in b))
    emit("PUBLIC_SIGNED_IDENTITY")

LANG={
 "ZH":dict(inventory="库存",stats="统计",add="入库",settings="设置",back="返回",monthly="月度库存量",
     switch="检查更新",normal="仅在允许后联网检查，可随时关闭。",prompt="尚未选择是否允许更新检查。允许后应用会最多每24小时自动检查一次。",
     allow="允许检查更新",deny="不允许",manual="点按检查更新",checking="正在检查更新…",
     loading="正在读取更新设置…",channel="当前更新渠道不可用，不会开始新的更新检查。",
     consent_unknown="更新设置未确认，不会发起请求。",proxy="当前系统代理路径不支持应用内更新。不会绕过代理；请在官方 GitHub Releases 手动获取原包名正式签名更新。"),
 "EN":dict(inventory="Inventory",stats="Stats",add="Add Stock",settings="Settings",back="Back",monthly="Monthly stock",
     switch="Check for updates",normal="Checks only after consent; you can turn it off.",prompt="Update checks are not yet authorized. If allowed, the app checks automatically no more than once per 24 hours.",
     allow="Allow update checks",deny="Do not allow",manual="Tap to check for updates",checking="Checking for updates…",
     loading="Reading update settings…",channel="The update channel is unavailable; no new checks will start.",
     consent_unknown="Update settings are unverified; no request will start.",proxy="The current system proxy route is unsupported for in-app updates. It will not be bypassed; use the official GitHub Releases for a signed original-package update.")
}

def count(n):return "ZERO" if n==0 else "ONE" if n==1 else "MULTIPLE"
def yn(x):return "YES" if x is True else "NO" if x is False else "UNKNOWN"
def flag(node,key):
    return {"true":"YES","false":"NO"}.get(node.get(key),"UNKNOWN") if node is not None else "UNKNOWN"
def bounds(node):
    if node is None:return None
    m=re.fullmatch(r"\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]",node.get("bounds",""))
    if not m:return None
    x1,y1,x2,y2=map(int,m.groups())
    return (x1,y1,x2,y2) if 0<=x1<x2<=1080 and 0<=y1<y2<=1920 else None
def own(n): return n.get("package")==PKG

def matches(root,label,key="text"):
    return [n for n in root.iter("node") if n.get(key)==label]

def unique(root,label,key="text"):
    ms=matches(root,label,key)
    return ms[0] if len(ms)==1 and own(ms[0]) and bounds(ms[0]) is not None else None

def ancestry(root,node):
    parents={child:p for p in root.iter() for child in p}
    chain=[]
    while node is not None:
        chain.append(node);node=parents.get(node)
    return chain

def locator(root,node):
    p={c:n for n in root.iter() for c in n}
    path=[]
    while node in p:
        parent=p[node];path.append((list(parent).index(node),node.get("package"),node.get("class"),node.get("resource-id","")))
        node=parent
    return tuple(reversed(path))

ACTION_FLAGS=("clickable","long-clickable","checkable","scrollable","focusable")

def passive(n):
    return flag(n,"enabled") in ("YES","NO") and all(flag(n,k)=="NO" for k in ACTION_FLAGS)

def target_ok(n):
    return (n is not None and own(n) and bounds(n) is not None and flag(n,"enabled")=="YES"
            and flag(n,"clickable")=="YES" and flag(n,"focusable") in ("YES","NO")
            and all(flag(n,k)=="NO" for k in ("long-clickable","checkable","scrollable")))

def physical_hit(root,target,read_only_panel=False):
    if not target_ok(target):return False
    b=bounds(target);x,y=(b[0]+b[2])//2,(b[1]+b[3])//2
    ancestors=set(ancestry(root,target)[1:]);scrolls=0
    # The exact target is the only possible action admitted. Relatives are
    # not blanket exemptions: a Box/Text wrapper is allowed only if passive.
    for n in root.iter("node"):
        if n is target:continue
        nb=bounds(n)
        if nb is None:
            if not own(n) or not passive(n):return False
            continue
        if not (nb[0]<=x<nb[2] and nb[1]<=y<nb[3]):continue
        if not own(n):return False
        if passive(n):continue
        # Only the read-only panel observation may account for one exact
        # enclosing scroll container; navigation never uses this allowance.
        if (read_only_panel and n in ancestors and flag(n,"enabled")=="YES" and flag(n,"scrollable")=="YES"
                and all(flag(n,k)=="NO" for k in ACTION_FLAGS if k!="scrollable")
                and nb[0]<=b[0]<b[2]<=nb[2] and nb[1]<=b[1]<b[3]<=nb[3]):
            scrolls+=1
            if scrolls==1:continue
        return False
    return True

def action(root,label,key="text",read_only_panel=False):
    node=unique(root,label,key)
    if node is None:return None
    child=None
    for n in ancestry(root,node)[:3]:
        b=bounds(n)
        if not own(n) or b is None or flag(n,"enabled")!="YES":return None
        # Exact label and every intervening semantic wrapper must be fully
        # contained in the selected clickable ancestor; no unrelated center.
        if child is not None and not (b[0]<=child[0]<child[2]<=b[2] and b[1]<=child[1]<child[3]<=b[3]):return None
        if flag(n,"clickable")=="YES":
            return n if physical_hit(root,n,read_only_panel) else None
        # An unknown/other actionable wrapper may consume the tap.
        if not passive(n):return None
        child=b
    return None

def node_class(root,label,key="text",tag=None):
    ms=matches(root,label,key);node=unique(root,label,key)
    result=[count(len(ms)),count(sum(own(n) for n in ms)),yn(node is not None),
            flag(node,"checkable"),flag(node,"checked"),flag(node,"enabled"),flag(node,"clickable")]
    if tag is not None:
        rid=node.get("resource-id") if node is not None else None
        result.append("UNKNOWN" if node is None else "ABSENT" if not rid else "EXACT_TAG" if rid==tag else "OTHER")
    return ",".join(result)

def target_class(target,tag):
    res=target.get("resource-id") if target is not None else None
    return ",".join((yn(target is not None),flag(target,"enabled"),*(flag(target,k) for k in ACTION_FLAGS),
                     "UNKNOWN" if target is None else "ABSENT" if not res else "EXACT_TAG" if res==tag else "OTHER"))

def scope_class(root,nodes):
    if any(n is None for n in nodes):return "ABSENT","UNKNOWN"
    others=[set(ancestry(root,n)) for n in nodes[1:]]
    p=next((x for x in ancestry(root,nodes[0]) if all(x in s for s in others)),None)
    if p is None:return "ABSENT","UNKNOWN"
    if p is root:return "ROOT","UNKNOWN"
    if not own(p):return "FOREIGN","UNKNOWN"
    b=bounds(p)
    if b is None:return "OTHER_OR_UNKNOWN","UNKNOWN"
    contained=all(bounds(n) is not None and b[0]<=bounds(n)[0]<bounds(n)[2]<=b[2]
                  and b[1]<=bounds(n)[1]<bounds(n)[3]<=b[3] for n in nodes)
    kind=("FULL_WINDOW" if b==(0,0,1080,1920) else
          "SCROLLABLE" if flag(p,"scrollable")=="YES" else
          "OWN_NONSCROLLABLE" if flag(p,"scrollable")=="NO" else "OTHER_OR_UNKNOWN")
    return kind,yn(contained)

def disjoint(a,b):
    aa,bb=bounds(a),bounds(b)
    if aa is None or bb is None:return "UNKNOWN"
    return yn(a is not b and not(max(aa[0],bb[0])<min(aa[2],bb[2]) and max(aa[1],bb[1])<min(aa[3],bb[3])))

def modal_absent(root):
    return not any(matches(root,x) for x in ("允许检查更新？","Allow update checks?"))

def locale(root):
    found=[]
    for code,labels in LANG.items():
        if any(own(n) and bounds(n) is not None for n in matches(root,labels["inventory"])) and unique(root,labels["add"],"content-desc") is not None and unique(root,labels["stats"]) is not None:
            found.append(code)
    if len(found)!=1:return "ABSENT" if not found else "AMBIGUOUS"
    other=LANG["EN" if found[0]=="ZH" else "ZH"]
    if any(matches(root,other[x],"content-desc" if x=="add" else "text") for x in ("inventory","stats","add")):return "AMBIGUOUS"
    return found[0]

def inventory_target(root,code):
    if locale(root)!=code or not modal_absent(root):return None
    return action(root,LANG[code]["stats"])

def stats_target(root,code):
    labels=LANG[code]
    if not all(any(own(n) and bounds(n) is not None for n in matches(root,labels[x])) for x in ("stats","monthly")) or not modal_absent(root):
        return None
    return action(root,labels["settings"],"content-desc")

def settings_route(root,code):
    labels=LANG[code]
    return modal_absent(root) and unique(root,labels["settings"]) is not None and unique(root,labels["back"],"content-desc") is not None

def visible_in_scroll(root,node):
    b=bounds(node)
    if b is None:return "UNKNOWN"
    parents=ancestry(root,node)[1:]
    if any(not own(n) or flag(n,"scrollable")=="UNKNOWN" for n in parents if n.tag=="node"):
        return "UNKNOWN"
    scroll=[n for n in parents if n.tag=="node" and flag(n,"scrollable")=="YES"]
    if len(scroll)!=1 or bounds(scroll[0]) is None:return "UNKNOWN"
    a=bounds(scroll[0])
    return yn(a[0]<=b[0]<b[2]<=a[2] and a[1]<b[1]<b[3]<a[3])

def panel(root,code):
    labels=LANG[code]
    for key in ("switch","normal","loading","channel","consent_unknown","proxy","prompt","allow","deny","manual","checking"):
        emit("NODE_"+key.upper(),node_class(root,labels[key],"content-desc" if key=="switch" else "text",
              {"switch":"settings.update.switch","allow":"settings.update.allow","deny":"settings.update.deny"}.get(key)))
    emit("VERSION",node_class(root,"v1.4.4","text","settings.version"))
    version=unique(root,"v1.4.4");version_visible=visible_in_scroll(root,version);emit("VERSION_SCROLL_VISIBLE",version_visible)
    scrolls=[n for n in root.iter("node") if own(n) and flag(n,"scrollable")=="YES"]
    emit("OWN_SCROLL_COUNT",count(len(scrolls)))
    switch=unique(root,labels["switch"],"content-desc")
    disclosure=unique(root,labels["normal"])
    prompt=unique(root,labels["prompt"])
    a=action(root,labels["allow"],read_only_panel=True);d=action(root,labels["deny"],read_only_panel=True)
    emit("ALLOW_ACTION",target_class(a,"settings.update.allow"));emit("DENY_ACTION",target_class(d,"settings.update.deny"));emit("ACTION_DISJOINT",disjoint(a,d))
    kind,contained=scope_class(root,[switch,disclosure,prompt,a,d])
    emit("COMMON_SCOPE",kind);emit("SCOPE_CONTAINED",contained)
    visible=tuple(visible_in_scroll(root,n) for n in (switch,disclosure,prompt,a,d))
    emit("PANEL_SCROLL_VISIBLE",",".join(visible))
    # Observational interpretation of the prior MISSING predicate, not authorization to tap.
    exact=(switch is not None and flag(switch,"checkable")=="YES" and flag(switch,"checked")=="NO" and flag(switch,"enabled")=="NO"
           and disclosure is not None and prompt is not None and a is not None and d is not None and
           disjoint(a,d)=="YES" and kind=="OWN_NONSCROLLABLE" and contained=="YES" and
           version is not None and version_visible=="YES" and all(v=="YES" for v in visible) and not matches(root,labels["manual"]) and not matches(root,labels["checking"]))
    emit("MISSING_WITNESS","EXACT" if exact else "HOLD")
    return exact

def parse_window(raw,key,activity):
    if not raw.endswith("\n") or "\r" in raw.replace("\r\n","") or "\x00" in raw:raise Hold()
    lines=[s for s in raw.splitlines() if re.search(r"\b"+re.escape(key)+r"\b",s,re.IGNORECASE)]
    check(len(lines)==1)
    comp=r"(?:cn\.levanll\.inventory/\.MainActivity|cn\.levanll\.inventory/cn\.levanll\.inventory\.MainActivity)"
    expr=(r"\s*topResumedActivity=ActivityRecord\{([0-9a-f]{1,8}) u0 "+comp+r" t([0-9]{1,10})\}" if activity else
          r"\s*mCurrentFocus=Window\{([0-9a-f]{1,8}) u0 "+comp+r"\}")
    match=re.fullmatch(expr,lines[0]);check(match is not None)
    return match.groups()

class Device:
    def __init__(self,root):
        self.root=root
        self.dump="/data/local/tmp/inventory-v144-public-qa.xml"
        self.snapshots=0;self.taps=0
    def adb(self,*args,timeout=30,cap=CAP):
        return text(["adb","-s",SERIAL,*args],timeout,cap)
    def shell(self,*args,timeout=30,cap=CAP):
        return self.adb("shell",*args,timeout=timeout,cap=cap)
    def host_pid_owned(self):
        pid=os.environ.get("QA_OWNED_PID","");start=os.environ.get("QA_OWNED_STARTTIME","")
        check(re.fullmatch(r"[1-9][0-9]*",pid) and re.fullmatch(r"[1-9][0-9]*",start))
        path=Path("/proc")/pid/"stat";check(path.stat().st_uid==os.getuid())
        raw=path.read_text(encoding="ascii");fields=raw.rsplit(") ",1)[-1].split()
        check(raw.startswith(pid+" (") and len(fields)>=20 and fields[0]!="Z" and fields[19]==start)
    def owner(self):
        owned_root(self.root);self.host_pid_owned()
        def rows():
            l=text(["adb","devices"],10,4096).splitlines()
            check(l and l[0]=="List of devices attached")
            return [x.split() for x in l[1:] if x.strip()]
        check(rows()==[[SERIAL,"device"]])
        avd=os.environ.get("QA_OWNED_AVD","")
        check(avd=="inventory-original-"+re.sub("[^A-Za-z0-9]","",self.root.name))
        check(self.adb("emu","avd","name",timeout=10,cap=4096).splitlines()==[avd,"OK"])
        check(rows()==[[SERIAL,"device"]])
        self.host_pid_owned()
        check(self.shell("id","-u",cap=64).strip()=="2000" and self.shell("am","get-current-user",cap=64).strip()=="0")
    def offline(self):
        self.owner()
        wifi=[x.strip().lower() for x in self.shell("cmd","wifi","status",cap=4096).splitlines() if x.strip().lower().startswith("wifi is ")]
        default=[x.strip() for x in self.shell("dumpsys","connectivity").splitlines() if x.strip().startswith("Active default network:")]
        check(self.shell("settings","get","global","airplane_mode_on",cap=64).strip()=="1" and
              self.shell("settings","get","global","mobile_data",cap=64).strip()=="0" and
              wifi==["wifi is disabled"] and default==["Active default network: none"])
        self.owner()
    def current(self):
        self.owner();self.offline()
        top=parse_window(self.shell("dumpsys","activity","activities",timeout=15), "topResumedActivity",True)
        focus=parse_window(self.shell("dumpsys","window",timeout=15),"mCurrentFocus",False)
        self.owner();self.offline()
        return top,focus
    def absent_dump(self):
        check(self.shell("if [ ! -e "+self.dump+" ] && [ ! -L "+self.dump+" ]; then echo ABSENT; else echo PRESENT; fi",cap=64).strip()=="ABSENT")
    def remove_dump(self):
        self.owner();self.offline()
        self.shell("rm","-f",self.dump,cap=4096);self.absent_dump()
    def snapshot(self):
        before=self.current();check(self.snapshots<15);self.snapshots+=1;self.absent_dump()
        try:
            result=self.shell("uiautomator","dump",self.dump,timeout=25,cap=4096)
            check("dumped to:" in result.lower())
            check(self.shell("if [ -f "+self.dump+" ] && [ ! -L "+self.dump+" ]; then echo FILE; else echo OTHER; fi",cap=64).strip()=="FILE")
            raw=run(["adb","-s",SERIAL,"exec-out","head","-c",str(CAP+1),self.dump],timeout=20,cap=CAP)
            check(0<len(raw)<=CAP and b"<!DOCTYPE" not in raw and b"<!ENTITY" not in raw)
            root=ET.fromstring(raw);check(root.tag=="hierarchy" and root.get("rotation")=="0" and sum(1 for _ in root.iter())<=4096 and any(own(n) for n in root.iter("node")))
        except CleanupHold:
            # Command leader/session/pipe cleanup is uncertain. Do not issue
            # another guest command that could mask the sticky exit3 signal.
            raise
        except BaseException:
            # A cleanup command may itself raise CleanupHold; preserve it for
            # outer host retention. No subsequent guest command follows it.
            self.remove_dump()
            raise
        else:
            self.remove_dump()
        after=self.current();check(before==after);return root,after
    def initialize(self):
        phase("OWNED_PROVIDER");self.owner()
        check(self.shell("getprop","ro.build.version.sdk").strip()=="34" and self.shell("getprop","ro.product.model").strip()=="sdk_gphone64_x86_64" and
              self.shell("getprop","ro.hardware").strip()=="ranchu" and self.shell("getprop","ro.build.fingerprint").strip()==FP and
              self.shell("getprop","ro.build.type").strip()=="userdebug")
        check(self.shell("wm","size").splitlines()[-1].split(": ")[-1]=="1080x1920" and self.shell("wm","density").splitlines()[-1].split(": ")[-1]=="360" and
              self.shell("settings","get","system","font_scale").strip()=="1.0")
        self.owner();self.shell("cmd","connectivity","airplane-mode","enable")
        self.owner();self.shell("svc","wifi","disable")
        self.owner();self.shell("svc","data","disable")
        self.owner();self.shell("settings","put","global","mobile_data","0")
        for _ in range(2):
            self.owner();self.offline();time.sleep(.5)
        emit("OWNED_OFFLINE_SHELL_USER0")
        for name in (PKG,PKG+".test",PKG+".debug",PKG+".debug.test",PKG+".next",PKG+".next.test",PKG+".next.debug",PKG+".next.debug.test"):
            self.offline();self.owner()
            check(run(["adb","-s",SERIAL,"shell","pm","list","packages","-u","--user","0",name],timeout=15,cap=65536)==b"")
            self.offline()
        emit("ABSENT_PACKAGES","8/8")
    def uid(self):
        out=self.shell("pm","list","packages","-U","--user","0",PKG,cap=4096).strip()
        v=re.fullmatch(r"package:"+re.escape(PKG)+r" uid:([1-9][0-9]{4})",out)
        check(v is not None and 10000<=int(v[1])<=19999)
        return v[1]
    def verify_installed(self,uid):
        self.owner();self.offline();check(self.uid()==uid)
        dump=self.shell("dumpsys","package",PKG)
        check(re.search(r"(?m)^\s*versionCode=10(?:\s|$)",dump) and re.search(r"(?m)^\s*versionName=1\.4\.4\s*$",dump) and not re.search(r"(?m)^\s*flags=\[[^\]]*\bDEBUGGABLE\b",dump))
        line=self.shell("pm","path",PKG).strip()
        check(re.fullmatch(r"package:/data/app/[A-Za-z0-9_./~+=-]+/base\.apk",line))
        path=line.removeprefix("package:")
        check(all(x not in ("",".","..") for x in path[1:].split("/")))
        check(self.shell("realpath",path).strip()==path)
        def stat():
            check(self.shell("if [ -f "+path+" ] && [ ! -L "+path+" ]; then echo FILE; else echo OTHER; fi",cap=64).strip()=="FILE")
            v=self.shell("stat","-c","%d:%i:%s:%u:%g:%a:%h",path,cap=128).strip()
            m=re.fullmatch(r"([0-9]+):([1-9][0-9]*):([1-9][0-9]*):([0-9]+):([0-9]+):([0-7]+):1",v)
            check(m is not None and int(m[3])==SIZE);return v
        first=stat()
        raw=run(["adb","-s",SERIAL,"exec-out","head","-c",str(SIZE+1),path],timeout=30,cap=SIZE+1)
        check(len(raw)==SIZE and hashlib.sha256(raw).hexdigest()==DIGEST and stat()==first and self.shell("pm","path",PKG).strip()==line and self.uid()==uid)
        self.owner();self.offline();emit("INSTALLED_EXACT_UID_BYTES")
    def install_launch(self):
        phase("PUBLIC_OLD_INSTALL");self.owner();self.offline()
        emit("PUBLIC_OLD_INSTALL_COMMAND","ADMITTED")
        raw=self.adb("install",str(self.root/"old.apk"),timeout=90,cap=4096)
        check(raw in ("Success","Success\n","Success\r\n","Performing Streamed Install\nSuccess\n","Performing Streamed Install\r\nSuccess\r\n"))
        emit("PUBLIC_OLD_INSTALL_RESPONSE","EXACT");uid=self.uid();self.verify_installed(uid)
        phase("PUBLIC_OLD_LAUNCH");self.owner();self.offline();emit("PUBLIC_OLD_LAUNCH_COMMAND","ADMITTED")
        out=self.shell("am","start","-W","-n",COMP,cap=4096)
        lines=out.splitlines();activities=[line for line in lines if line.startswith("Activity:")]
        check([line for line in lines if line.startswith("Status:")]==["Status: ok"] and
              activities in (["Activity: "+COMP],["Activity: "+SHORT]) and
              not any(line.startswith(("Error","Warning:")) for line in lines))
        self.current();emit("OLD_COLD_LAUNCH")
        return uid
    def navigate(self,code,stage,finder):
        check((stage=="STATS" and self.taps==0) or (stage=="SETTINGS" and self.taps==1))
        # Five fresh bounded observations maximum per route, no retry of input.
        first=None;last=None
        for _ in range(5):
            root,pair=self.snapshot();target=finder(root,code)
            labels=LANG[code]
            if stage=="STATS":
                emit("STATS_LOCALE",locale(root));emit("STATS_TAB",node_class(root,labels["stats"]))
            else:
                emit("STATS_TITLE",node_class(root,labels["stats"]));emit("STATS_MONTHLY",node_class(root,labels["monthly"]))
                emit("SETTINGS_ICON",node_class(root,labels["settings"],"content-desc"))
            emit(stage+"_MODAL_ABSENT",yn(modal_absent(root)))
            emit(stage+"_UNIQUE_PHYSICAL_TARGET",yn(target is not None))
            if target is None:
                first=None;time.sleep(.4);continue
            signature=(pair,bounds(target),locator(root,target))
            if signature==first:last=signature;break
            first=signature
        emit(stage+"_TARGET","EXACT" if last is not None else "HOLD")
        check(last is not None)
        check(self.current()==last[0])
        x1,y1,x2,y2=last[1];self.taps+=1
        emit(stage+"_TAP_REQUEST","ADMITTED")
        self.shell("input","tap",str((x1+x2)//2),str((y1+y2)//2),cap=4096)
        emit(stage+"_TAP_RETURN","ZERO");check(self.current()==last[0]);emit(stage+"_TAP")
    def observe(self):
        self.initialize();uid=self.install_launch()
        phase("INITIAL_LOCALE")
        code="ABSENT"
        for _ in range(2):
            root,_=self.snapshot();code=locale(root)
            for lang,labels in LANG.items():
                for key in ("inventory","stats","add"):
                    emit("INITIAL_"+lang+"_"+key.upper(),node_class(root,labels[key],"content-desc" if key=="add" else "text"))
            emit("INITIAL_MODAL_ABSENT",yn(modal_absent(root)));emit("INITIAL_LOCALE",code)
            if code in LANG and modal_absent(root):break
            time.sleep(.4)
        check(code in LANG and modal_absent(root))
        phase("STATS_NAVIGATION");self.navigate(code,"STATS",inventory_target)
        phase("SETTINGS_NAVIGATION");self.navigate(code,"SETTINGS",stats_target)
        phase("SETTINGS_PANEL")
        exact=False
        for _ in range(3):
            root,_=self.snapshot()
            emit("SETTINGS_TITLE",node_class(root,LANG[code]["settings"]))
            emit("SETTINGS_BACK",node_class(root,LANG[code]["back"],"content-desc"))
            route=settings_route(root,code);emit("SETTINGS_ROUTE",yn(route))
            if route:
                exact=panel(root,code)
                if exact:break
            time.sleep(.4)
        check(self.taps==2);self.verify_installed(uid);fingerprint(self.root/"old.apk")
        emit("OBSERVATION_ONLY","EXACT_MISSING" if exact else "HOLD")
        check(exact)

def self_test():
    import contextlib,io,email.message
    def reject(f):
        try:f()
        except CleanupHold:raise
        except (Hold,ValueError,urllib.error.HTTPError):return
        raise AssertionError("synthetic negative accepted")
    class Unread(io.BytesIO):
        def read(self,*a,**k):raise AssertionError("redirect body read")
    h=email.message.Message();h["Location"]="https://release-assets.githubusercontent.com/synthetic"
    req=urllib.request.Request(PUBLIC_URL,method="GET")
    try:ClosedRedirect().http_error_302(req,fp:=Unread(b"x"),302,"Found",h)
    except Redirect as e:assert fp.closed and e.code==302 and valid_location(e.location)==h["Location"]
    else:raise AssertionError("redirect not classified")
    for code in (300,301,303,304,305,306,307,308,309):
        fp=Unread(b"x");reject(lambda:getattr(ClosedRedirect(),"http_error_"+str(code))(req,fp,code,"Found",h));assert fp.closed
    second=urllib.request.Request("https://release-assets.githubusercontent.com/synthetic",method="GET")
    fp=Unread(b"x");reject(lambda:ClosedRedirect().http_error_302(second,fp,302,"Found",h));assert fp.closed
    extra=email.message.Message();extra["Location"]=h["Location"];extra["URI"]=h["Location"]
    fp=Unread(b"x");reject(lambda:ClosedRedirect().http_error_302(req,fp,302,"Found",extra));assert fp.closed
    duplicate=email.message.Message();duplicate["Location"]=h["Location"];duplicate["Location"]=h["Location"]
    fp=Unread(b"x");reject(lambda:ClosedRedirect().http_error_302(req,fp,302,"Found",duplicate));assert fp.closed
    for bad in ("https://other.example/x","http://release-assets.githubusercontent.com/x","https://u@release-assets.githubusercontent.com/x",
                "https://release-assets.githubusercontent.com:444/x","https://release-assets.githubusercontent.com:bad/x",
                "https://release-assets.githubusercontent.com/x#frag","https://release-assets.githubusercontent.com/x#","https://release-assets.githubusercontent.com/x\n","https://[malformed/",
                "HTTPS://release-assets.githubusercontent.com/x","https://RELEASE-ASSETS.githubusercontent.com/x",
                "https://release-assets.githubusercontent.com:0443/x","https://release-assets.githubusercontent.com\\x"):
        reject(lambda:valid_location(bad))
    for a in (True,False):
        key="topResumedActivity" if a else "mCurrentFocus"
        kind="ActivityRecord" if a else "Window"
        suffix=" t12" if a else ""
        raw="  "+key+"="+kind+"{12a u0 "+SHORT+suffix+"}\n"
        exact=parse_window(raw,key,a);assert parse_window(raw.replace("12a","13a"),key,a)!=exact
        if a:assert parse_window(raw.replace("t12","t13"),key,a)!=exact
        for bad in (raw+raw,raw.replace(" u0 "," u1 "),raw.replace(PKG,"foreign.app"),raw[:-1],raw.replace("12a","G")):
            reject(lambda:parse_window(bad,key,a))
    def root():return ET.Element("hierarchy")
    def node(parent,box="[10,10][200,100]",pkg=PKG,**atts):
        props=dict(package=pkg,bounds=box,enabled="true")
        props.update({k:"false" for k in ACTION_FLAGS});props.update(atts)
        return ET.SubElement(parent,"node",props)
    for code,labels in LANG.items():
        r=root();node(r,text=labels["inventory"]);node(r,box="[220,10][420,100]",text=labels["stats"],clickable="true")
        node(r,box="[10,110][200,200]",**{"content-desc":labels["add"]});assert locale(r)==code and inventory_target(r,code) is not None
        duplicate=node(r,text=labels["stats"],clickable="true",pkg="foreign.app")
        assert inventory_target(r,code) is None;r.remove(duplicate)
        overlap=node(r,box="[220,10][420,100]",text="synthetic peer",clickable="true");assert inventory_target(r,code) is None;r.remove(overlap)
        overlap=node(r,box="[220,10][420,100]",text="synthetic foreign",pkg="foreign.app");assert inventory_target(r,code) is None;r.remove(overlap)
        for k in ACTION_FLAGS:
            for value in ("true","unknown"):
                overlap=node(r,box="[220,10][420,100]",text="synthetic peer",**{k:value})
                assert inventory_target(r,code) is None;r.remove(overlap)
            overlap=node(r,box="[220,10][420,100]",text="synthetic missing");overlap.attrib.pop(k)
            assert inventory_target(r,code) is None;r.remove(overlap)
        for owner in (PKG,"foreign.app"):
            overlap=node(r,box="malformed",pkg=owner,clickable="true");assert inventory_target(r,code) is None;r.remove(overlap)
        wraproot=root();wrapper=node(wraproot,box="[220,10][420,100]",clickable="true");label=node(wrapper,box="[230,20][400,90]",text=labels["stats"])
        assert action(wraproot,labels["stats"]) is wrapper
        label.set("focusable","unknown");assert action(wraproot,labels["stats"]) is None;label.set("focusable","false")
        label.set("bounds","[500,200][600,300]");assert action(wraproot,labels["stats"]) is None;label.set("bounds","[230,20][400,90]")
        middle=node(wrapper,box="[230,20][410,90]");wrapper.remove(label);middle.append(label)
        assert action(wraproot,labels["stats"]) is wrapper
        middle.set("bounds","[240,20][410,90]");assert action(wraproot,labels["stats"]) is None
        middle.set("bounds","[220,10][450,100]");assert action(wraproot,labels["stats"]) is None
        scrollroot=root();scrollwrap=node(scrollroot,box="[0,0][1080,1920]",scrollable="true");wrapped=node(scrollwrap,box="[220,10][420,100]",text=labels["stats"],clickable="true")
        assert action(scrollroot,labels["stats"]) is None and action(scrollroot,labels["stats"],read_only_panel=True) is wrapped
        mix=node(r,text=LANG["EN" if code=="ZH" else "ZH"]["inventory"])
        assert locale(r)=="AMBIGUOUS";r.remove(mix)
        st=root();node(st,text=labels["stats"]);node(st,text=labels["monthly"]);node(st,clickable="true",**{"content-desc":labels["settings"]})
        assert stats_target(st,code) is not None
        z=root();node(z,text=labels["settings"]);node(z,**{"content-desc":labels["back"]})
        scroll=node(z,box="[0,180][1080,1800]",scrollable="true")
        node(scroll,box="[850,980][1000,1050]",text="v1.4.4")
        card=node(scroll,box="[0,200][1080,960]",scrollable="false")
        switch=node(card,box="[850,220][1000,280]",checkable="true",checked="false",**{"content-desc":labels["switch"],"resource-id":"settings.update.switch"})
        switch.set("enabled","false")
        node(card,box="[10,220][820,300]",text=labels["normal"])
        node(card,box="[10,320][1060,380]",text=labels["prompt"])
        allow=node(card,box="[10,400][1060,500]",text=labels["allow"],clickable="true")
        deny=node(card,box="[10,520][1060,620]",text=labels["deny"],clickable="true")
        assert settings_route(z,code)
        with contextlib.redirect_stdout(io.StringIO()) as sink:
            assert panel(z,code)
            assert "EXACT_MISSING" not in sink.getvalue() and labels["prompt"] not in sink.getvalue()
            for fail,undo in (
                (lambda:card.set("scrollable","true"),lambda:card.set("scrollable","false")),
                (lambda:switch.set("enabled","true"),lambda:switch.set("enabled","false")),
                (lambda:switch.set("checked","maybe"),lambda:switch.set("checked","false")),
                (lambda:allow.set("enabled","false"),lambda:allow.set("enabled","true")),
                (lambda:deny.set("bounds","[10,450][1060,540]"),lambda:deny.set("bounds","[10,520][1060,620]")),
                (lambda:deny.set("bounds","[10,520][1060,2120]"),lambda:deny.set("bounds","[10,520][1060,620]")),
                (lambda:deny.set("package","foreign"),lambda:deny.set("package",PKG)),
            ):
                fail();assert not panel(z,code);undo()
            assert panel(z,code)
            version=unique(z,"v1.4.4");assert version is not None;scroll.remove(version);assert not panel(z,code);scroll.append(version)
            version.set("bounds","[850,1760][1000,1800]");assert not panel(z,code);version.set("bounds","[850,980][1000,1050]")
            duplicate=node(z,text="v1.4.4");assert not panel(z,code);z.remove(duplicate)
            dupe=node(card,text=labels["allow"]);assert not panel(z,code);card.remove(dupe)
            card.remove(allow);wr=node(card,box="[10,400][1060,500]",clickable="true")
            child=node(wr,box="[20,600][180,640]",text=labels["allow"]);assert not panel(z,code)
            card.remove(wr);card.append(allow);assert panel(z,code)
        pair=(("a","1"),("b",));other=(("c","2"),("d",))
        class Fake(Device):
            def __init__(self,roots,current_pair=pair):self.roots=iter(roots);self.taps=0;self.calls=[];self.pair=current_pair
            def snapshot(self):return next(self.roots)
            def current(self):return self.pair
            def shell(self,*args,**kw):
                assert args[:2]==("input","tap");self.calls.append(args)
        with contextlib.redirect_stdout(io.StringIO()):
            f=Fake([(r,pair),(r,pair),(st,pair),(st,pair)])
            f.navigate(code,"STATS",inventory_target);f.navigate(code,"SETTINGS",stats_target)
            assert f.taps==2 and len(f.calls)==2
            reject(lambda:f.navigate(code,"SETTINGS",stats_target));assert len(f.calls)==2
            f=Fake([(r,pair)]*5)
            reject(lambda:f.navigate(code,"SETTINGS",stats_target));assert not f.calls
            f=Fake([(r,pair),(r,other),(r,pair),(r,other),(r,pair)])
            reject(lambda:f.navigate(code,"STATS",inventory_target));assert not f.calls
            f=Fake([(r,pair),(r,pair)],other)
            reject(lambda:f.navigate(code,"STATS",inventory_target));assert not f.calls
    # An unresolved command session is sticky. In particular, the V2
    # finally path used to replace it with a plain owner Hold and run more
    # guest commands. No real shell/device is touched in these fixtures.
    from unittest.mock import patch
    class FakeSnapshot(Device):
        def __init__(self,primary=None,cleanup=None):
            self.primary=primary;self.cleanup=cleanup;self.calls=[];self.snapshots=0
            self.dump="/data/local/tmp/synthetic.xml"
        def current(self):self.calls.append("current");return (("a","1"),("b",))
        def absent_dump(self):self.calls.append("absence")
        def owner(self):
            self.calls.append("owner")
            if self.cleanup=="PLAIN_OWNER":raise Hold("synthetic plain owner")
            if self.cleanup=="STICKY_OWNER":raise CleanupHold("synthetic sticky owner")
        def offline(self):
            self.calls.append("offline")
            if self.cleanup=="STICKY_OFFLINE":raise CleanupHold("synthetic sticky offline")
        def shell(self,*args,**kwargs):
            if args[0]=="uiautomator":
                self.calls.append("dump")
                if self.primary=="STICKY":raise CleanupHold("synthetic primary sticky")
                if self.primary=="PLAIN":raise Hold("synthetic primary plain")
                return "dumped to: synthetic"
            if args[0].startswith("if [ -f"):
                self.calls.append("file");return "FILE"
            if args[:2]==("rm","-f"):
                self.calls.append("remove")
                if self.cleanup=="STICKY_REMOVE":raise CleanupHold("synthetic sticky remove")
                return ""
            raise AssertionError("unexpected synthetic command")
    def sticky_snapshot(device,expected):
        try:device.snapshot()
        except CleanupHold:assert device.calls==expected
        else:raise AssertionError("sticky cleanup lost")
    sticky_snapshot(FakeSnapshot("STICKY","PLAIN_OWNER"),["current","absence","dump"])
    sticky_snapshot(FakeSnapshot("STICKY","STICKY_OWNER"),["current","absence","dump"])
    sticky_snapshot(FakeSnapshot("PLAIN","STICKY_OWNER"),["current","absence","dump","owner"])
    sticky_snapshot(FakeSnapshot("PLAIN","STICKY_OFFLINE"),["current","absence","dump","owner","offline"])
    xml=b'<hierarchy rotation="0"><node package="cn.levanll.inventory" /></hierarchy>'
    with patch.dict(globals(),{"run":lambda *a,**k:xml}):
        sticky_snapshot(FakeSnapshot(None,"STICKY_REMOVE"),["current","absence","dump","file","owner","offline","remove"])
        dev=FakeSnapshot();observed,pair=dev.snapshot();assert observed.tag=="hierarchy" and pair==(("a","1"),("b",))
        assert dev.calls==["current","absence","dump","file","owner","offline","remove","absence","current"]
    def sticky_read(*a,**k):raise CleanupHold("synthetic sticky read")
    with patch.dict(globals(),{"run":sticky_read}):
        sticky_snapshot(FakeSnapshot(None,"PLAIN_OWNER"),["current","absence","dump","file"])
    class FakeObserve:
        taps=1
        def observe(self):raise CleanupHold("synthetic sticky observation")
    def failed_marker(*a,**k):raise Hold("synthetic marker failure")
    with patch.dict(globals(),{"emit":failed_marker}):
        try:observe_with_count(FakeObserve())
        except CleanupHold:pass
        else:raise AssertionError("sticky terminal marker replaced")
    cmd=lambda code:[sys.executable,"-c",code]
    assert bounded_run(cmd("print(123)"),stdout_cap=4).stdout==b"123\n"
    for source,timeout,cap,errcap in (
        ("print(123)",2,3,8192),("import sys;sys.stderr.write('1234')",2,8192,3),
        ("import time;time.sleep(30)",.3,8192,8192),
        ("import os,time;p=os.fork();os._exit(0) if p else time.sleep(30)",.6,8192,8192),
        ("import os,time;p=os.fork();os._exit(0) if p else None;os.close(1);os.close(2);time.sleep(30)",.6,8192,8192)):
        reject(lambda:bounded_run(cmd(source),timeout=timeout,stdout_cap=cap,stderr_cap=errcap))
    emit("SOURCE_SELF_TEST")

def owned_root(root):
    check(root.is_absolute() and root.is_dir() and not root.is_symlink() and root.resolve(strict=True)==root and
          root.parent==Path(os.environ["RUNNER_TEMP"]).resolve(strict=True) and root.name.startswith("inventory-original-upgrade-public-diag-"))
    st=root.stat();parent=root.parent.stat();check(st.st_uid==os.getuid() and (st.st_mode&0o7777)==0o700 and
         f"{st.st_dev}:{st.st_ino}:{st.st_uid}:700"==os.environ["ORIGINAL_DIAG_ROOT_PIN"] and
         f"{parent.st_dev}:{parent.st_ino}:{parent.st_uid}:{parent.st_mode&0o7777:o}"==os.environ["ORIGINAL_DIAG_PARENT_PIN"])

def observe_with_count(device):
    sticky=False
    try:device.observe()
    except CleanupHold:
        sticky=True
        raise
    finally:
        if sticky:
            # Reporting failure must never replace the cleanup-uncertain exit.
            try:emit("NAVIGATION_TAP_ATTEMPT_COUNT",str(device.taps))
            except BaseException:pass
        else:emit("NAVIGATION_TAP_ATTEMPT_COUNT",str(device.taps))

def main():
    if sys.argv[1:]==["--self-test"]:
        self_test();return
    check(len(sys.argv)==3 and sys.argv[1] in ("fetch","observe"))
    root=Path(sys.argv[2])
    owned_root(root)
    if sys.argv[1]=="fetch":fetch(root)
    else:
        identity(root/"old.apk")
        observe_with_count(Device(root))

if __name__=="__main__":
    try:main()
    except CleanupHold:
        try:emit("HOLD","OWNED_COMMAND_CLEANUP_UNCONFIRMED")
        finally:sys.exit(3)
    except urllib.error.HTTPError as e:
        try:emit("HTTP_STATUS","HTTP_"+str(e.code) if e.code in (400,401,403,404,429,500,502,503,504) else "HTTP_OTHER")
        finally:e.close()
        emit("HOLD",PHASE);sys.exit(2)
    except Exception:
        emit("HOLD",PHASE);sys.exit(2)
