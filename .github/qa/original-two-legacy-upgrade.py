#!/usr/bin/env python3
"""Original v1.4.5 signed continuity core; six isolated synthetic offline API34 profiles."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import selectors
import sys
import time
import urllib.request
import urllib.error
import urllib.parse
import xml.etree.ElementTree as ET

PROFILES = {"inventory": ("Levanll/InventoryLedger", "cn.levanll.inventory",
             "cn.levanll.inventory.MainActivity", "1.4.5", 11,
             "v1.4.5", "InventoryLedger-1.4.5.apk")}
PKG="cn.levanll.inventory"
REPO="Levanll/InventoryLedger"
CERT="8a15bedb28f4b45fec8151a8a017c2a4ae91fee42b04d15b2d3c4a8226251fbd"
OLD_PROFILES={
    6:{"cert_sha256":"8a15bedb28f4b45fec8151a8a017c2a4ae91fee42b04d15b2d3c4a8226251fbd","version":"1.4.0","source":"d401c699b0e02e9928444e18977a7cee519e2033","tag":"v1.4.0","release_id":443842061,"asset_id":742370401,"signed_sha256":"d1dfbb495ada14c3a8d7261efa240a45dffc1b02f28c1ce7abf2d90a3fd719ea","signed_bytes":2755238,"asset_name":"InventoryLedger-1.4.0.apk","target_commitish":"main","tag_ref_sha":"2f386293f4847de3607831c2387b9b41ee5454b8","tag_ref_type":"tag","draft":False,"prerelease":False,"published_at":"2026-11-13T05:14:08Z"},
    8:{"cert_sha256":"8a15bedb28f4b45fec8151a8a017c2a4ae91fee42b04d15b2d3c4a8226251fbd","version":"1.4.2","source":"c812f8cfc5dc019d9b7b4383b4ba3ff850dcad71","tag":"legacy-v1.4.2","release_id":498645249,"asset_id":947567163,"signed_sha256":"d557212c2d1c2f0734fa9c22246acb55ccd6a8a8b8ab1b5931014a4c4926110e","signed_bytes":2922617,"asset_name":"InventoryLedger-Compatibility-1.4.2.apk","target_commitish":"compat/inventory-v1.4.2-candidate-20261227","tag_ref_sha":"c812f8cfc5dc019d9b7b4383b4ba3ff850dcad71","tag_ref_type":"commit","draft":False,"prerelease":True,"published_at":"2026-12-26T17:33:02Z"},
    10:{"cert_sha256":"8a15bedb28f4b45fec8151a8a017c2a4ae91fee42b04d15b2d3c4a8226251fbd","version":"1.4.4","source":"212d9b82cb778cbda02ed96c84a349e1dd82689c","tag":"v1.4.4","release_id":502544966,"asset_id":971127028,"signed_sha256":"9070c2a68d0bd6a5dbad2e17e17362b2b2ccaaa421604a59d3fe725e877e0c98","signed_bytes":3041675,"asset_name":"InventoryLedger-1.4.4.apk","target_commitish":"original/inventory-v1.4.4-candidate-20261227","tag_ref_sha":"212d9b82cb778cbda02ed96c84a349e1dd82689c","tag_ref_type":"commit","draft":False,"prerelease":False,"published_at":"2026-12-30T11:31:26Z"},
}
NEW_PROFILE={"cert_sha256":"8a15bedb28f4b45fec8151a8a017c2a4ae91fee42b04d15b2d3c4a8226251fbd","version":"1.4.5","source":"8153929efd2e41968a1b9a2e0b8bdda5ca3915b6","tag":"v1.4.5","release_id":503954985,"asset_id":971797873,"signed_sha256":"179d7476319f0bf44c947a696c70065dbf60b58698725bae022821303709c38f","signed_bytes":3074443,"asset_name":"InventoryLedger-1.4.5.apk","target_commitish":"8153929efd2e41968a1b9a2e0b8bdda5ca3915b6","tag_ref_sha":"8153929efd2e41968a1b9a2e0b8bdda5ca3915b6","tag_ref_type":"absent","draft":True,"prerelease":False,"published_at":None}
CANDIDATE_SOURCE="8153929efd2e41968a1b9a2e0b8bdda5ca3915b6"
CANDIDATE_TREE="dd1cc5862eee23e0d958a53e805a0ad526c71eca"
LANES={"6-denied":(6,"DENIED"),"6-allowed":(6,"ALLOWED"),"8-missing":(8,"MISSING"),"10-missing":(10,"MISSING"),"10-denied":(10,"DENIED"),"10-allowed":(10,"ALLOWED")}
OLD_CODE=None
CONSENT_MODE=None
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


def load_pins(path,lane):
    global OLD_CODE,CONSENT_MODE
    check(lane in LANES and OLD_CODE is None and CONSENT_MODE is None)
    legacy,consent=LANES[lane]
    check(NEW_PROFILE["source"]==CANDIDATE_SOURCE and NEW_PROFILE["version"]=="1.4.5")
    check(NEW_PROFILE["asset_name"]=="InventoryLedger-1.4.5.apk")
    p=json.loads(Path(path).read_text(encoding="utf-8"))
    check(set(p)=={"old","new","candidate_source","legacy_code","lane","consent"})
    check(p["candidate_source"]==CANDIDATE_SOURCE and p["legacy_code"]==legacy and p["lane"]==lane and p["consent"]==consent)
    for x,expected in ((p["old"],OLD_PROFILES[legacy]),(p["new"],NEW_PROFILE)):
        check(x==expected and x["cert_sha256"]==CERT)
        check(all(type(x[k]) is int and x[k]>0 for k in ("release_id","asset_id","signed_bytes")))
        check(x["signed_bytes"]<=128*1024*1024 and SHA.fullmatch(x["signed_sha256"]) is not None)
        check(COMMIT.fullmatch(x["source"]) is not None and COMMIT.fullmatch(x["tag_ref_sha"]) is not None)
        check(x["tag_ref_type"] in ("commit","tag","absent"))
        check(type(x["draft"]) is bool and type(x["prerelease"]) is bool)
        check(re.fullmatch(r"[A-Za-z0-9._-]+\.apk",x["asset_name"]) is not None)
    check(p["new"]["draft"] is True and p["new"]["published_at"] is None and p["new"]["target_commitish"]==CANDIDATE_SOURCE)
    OLD_CODE,CONSENT_MODE=legacy,consent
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


def close_redirect_response(fp):
    if fp is not None and not getattr(fp,"closed",False):
        fp.close()


class AssetRedirect(urllib.request.HTTPRedirectHandler):
    def http_error_302(self, req, fp, code, msg, headers):
        # stdlib can reject malformed/disallowed Location before calling
        # redirect_request. Close that unread response on every failed entry.
        # On successful redirect stdlib owns the old response; the returned
        # response is the next asset and must stay open for its caller.
        try:
            result=super().http_error_302(req,fp,code,msg,headers)
            if result is None:close_redirect_response(fp)
            return result
        except BaseException:
            close_redirect_response(fp)
            raise

    http_error_301=http_error_303=http_error_307=http_error_308=http_error_302

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        try:
            url=urllib.parse.urlparse(newurl)
            check(url.scheme=="https" and url.hostname in
                  {"release-assets.githubusercontent.com","objects.githubusercontent.com"}
                  and not url.username and not url.password and url.port in (None,443))
            # Never propagate the API credential across the signed asset redirect.
            return urllib.request.Request(newurl,headers={"Accept":"application/octet-stream"})
        except BaseException:
            close_redirect_response(fp)
            raise


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def http_error_302(self, req, fp, code, msg, headers):
        # No redirect may be followed, parsed or drained in this lane.
        close_redirect_response(fp)
        raise Hold()

    http_error_301=http_error_303=http_error_307=http_error_308=http_error_302

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        close_redirect_response(fp)
        raise Hold()


def request(repo, path, token, accept, binary=False):
    # Fixed repo and exact IDs only; no arbitrary caller URL.
    url = "https://api.github.com/repos/" + repo + "/" + path
    headers={"Accept":accept,"X-GitHub-Api-Version":"2022-11-28","User-Agent":"inventory-original-release-smoke"}
    if token:headers["Authorization"]="Bearer "+token
    req=urllib.request.Request(url,method="GET",headers=headers)
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), AssetRedirect() if binary else NoRedirect())
    return opener.open(req, timeout=30)


def json_api(repo, path, token):
    with request(repo, path, token, "application/vnd.github+json") as response:
        check(response.status == 200)
        raw = response.read(2 * 1024 * 1024 + 1)
        check(len(raw) <= 2 * 1024 * 1024)
        return json.loads(raw)


def verify_remote(p,token,which):
    old=which=="old"
    x=p[which]
    tag=x["tag"]
    source=x["source"]
    fetch_stage("OLD_REF" if old else "NEW_REF")
    if not old:
        ref=json_api(REPO,"git/ref/heads/main",token)
        check(ref["ref"]=="refs/heads/main" and ref["object"]["type"]=="commit" and ref["object"]["sha"]==CANDIDATE_SOURCE)
        obj=json_api(REPO,"git/commits/"+source,token)
        check(obj["sha"]==source and obj["tree"]["sha"]==CANDIDATE_TREE and x["target_commitish"]==source)
    try:
        ref=json_api(REPO,"git/ref/tags/"+tag,token)
    except urllib.error.HTTPError as exc:
        try:check(x["tag_ref_type"]=="absent" and exc.code==404)
        finally:exc.close()
    else:
        check(x["tag_ref_type"]!="absent" and ref["ref"]=="refs/tags/"+tag and
              ref["object"]["type"]==x["tag_ref_type"] and ref["object"]["sha"]==x["tag_ref_sha"])
        if x["tag_ref_type"]=="tag":
            obj=json_api(REPO,"git/tags/"+x["tag_ref_sha"],token)
            check(obj["sha"]==x["tag_ref_sha"] and obj["tag"]==tag and
                  obj["object"]["type"]=="commit" and obj["object"]["sha"]==source)
        else:
            check(ref["object"]["sha"]==source)
    fetch_stage("OLD_RELEASE" if old else "NEW_RELEASE")
    rel=json_api(REPO,"releases/"+str(x["release_id"]),token)
    check(rel["id"]==x["release_id"] and rel["draft"] is x["draft"] and
          rel["prerelease"] is x["prerelease"] and rel["tag_name"]==tag and
          rel["target_commitish"]==x["target_commitish"] and rel["published_at"]==x["published_at"] and len(rel["assets"])==1)
    found=[asset for asset in rel["assets"] if asset["id"]==x["asset_id"]]
    check(len(found)==1 and sum(a["name"]==x["asset_name"] for a in rel["assets"])==1)
    asset=found[0]
    check(asset["name"]==x["asset_name"] and asset["state"]=="uploaded" and
          asset["size"]==x["signed_bytes"] and asset.get("digest")=="sha256:"+x["signed_sha256"])


def anonymous_and_latest():
    # Exact API receipts, distinct from anonymous browser HEAD evidence.
    # Test BOTH metadata and the same private binary asset path with octet
    # Accept, but without authentication or asset redirects. No body retention.
    release="releases/"+str(NEW_PROFILE["release_id"])
    asset="releases/assets/"+str(NEW_PROFILE["asset_id"])
    tag="releases/tags/"+NEW_PROFILE["tag"]
    for path,accept in ((release,"application/vnd.github+json"),(asset,"application/vnd.github+json"),
                        (tag,"application/vnd.github+json"),(asset,"application/octet-stream")):
        try:
            with request(REPO,path,"",accept,binary=False):
                # Any response (including 200) is HOLD, never read bytes.
                raise Hold()
        except urllib.error.HTTPError as exc:
            try:check(exc.code==404)
            finally:exc.close()
    latest=json_api(REPO,"releases/latest","")
    x=OLD_PROFILES[10]
    check(latest["id"]==x["release_id"] and latest["tag_name"]==x["tag"] and latest["draft"] is False and latest["prerelease"] is False and len(latest["assets"])==1)
    a=latest["assets"][0]
    check(a["id"]==x["asset_id"] and a["name"]==x["asset_name"] and a["size"]==x["signed_bytes"] and a["digest"]=="sha256:"+x["signed_sha256"])
    print("QA_V145_ANONYMOUS_DRAFT_ABSENT_LATEST_OLD10=PASS",flush=True)


def fetch(p,root):
    phase("DRAFT_ASSET")
    token=os.environ.pop("QA_READ_TOKEN","")
    check(token and not any(c in token for c in "\r\n"))
    anonymous_and_latest()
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
    anonymous_and_latest()
    passed()


def bounded_run(args, timeout=30, stdout_cap=2*1024*1024,
                stderr_cap=1024*1024, input_bytes=None):
    # The only input is short fixed synthetic SQL; never a token or user data.
    check(input_bytes is None or len(input_bytes)<=4096)
    deadline=time.monotonic()+timeout
    argv=[str(x) for x in args]
    p=subprocess.Popen(argv, stdin=subprocess.PIPE if input_bytes is not None else subprocess.DEVNULL,
                       stdout=subprocess.PIPE,stderr=subprocess.PIPE)
    sel=selectors.DefaultSelector()
    data={"stdout":bytearray(),"stderr":bytearray()}
    caps={"stdout":stdout_cap,"stderr":stderr_cap}
    try:
        if input_bytes is not None:
            p.stdin.write(input_bytes);p.stdin.close()
        for stream,name in ((p.stdout,"stdout"),(p.stderr,"stderr")):
            os.set_blocking(stream.fileno(),False);sel.register(stream,selectors.EVENT_READ,name)
        while sel.get_map():
            left=deadline-time.monotonic()
            if left<=0:raise subprocess.TimeoutExpired("bounded command",timeout)
            events=sel.select(left)
            if not events:raise subprocess.TimeoutExpired("bounded command",timeout)
            for key,_ in events:
                name=key.data
                chunk=os.read(key.fd,min(65536,caps[name]-len(data[name])+1))
                if not chunk:
                    sel.unregister(key.fileobj);continue
                data[name].extend(chunk)
                check(len(data[name])<=caps[name])
        left=deadline-time.monotonic()
        if left<=0:raise subprocess.TimeoutExpired("bounded command",timeout)
        rc=p.wait(timeout=left)
        return subprocess.CompletedProcess(argv,rc,bytes(data["stdout"]),bytes(data["stderr"]))
    finally:
        if p.poll() is None:
            p.kill();p.wait(timeout=5)
        sel.close()
        for stream in (p.stdin,p.stdout,p.stderr):
            if stream is not None and not stream.closed:stream.close()


def run(args, timeout=30):
    out=bounded_run(args,timeout)
    check(out.returncode==0)
    return out.stdout.decode("utf-8", errors="strict")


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
        check(any(n.get("package") == self.pkg for n in nodes))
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
        check(self.shell("settings","get","global","airplane_mode_on").strip()=="1"
              and self.shell("settings","get","global","mobile_data").strip()=="0"
              and re.search(r"(?i)wifi is disabled",self.shell("cmd","wifi","status"))
              and "Active default network: none" in self.shell("dumpsys","connectivity"))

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
    check(root.tag=="map" and not root.attrib)
    keys={}
    for n in root:
        name=n.get("name")
        check(name is not None and name not in keys and len(n)==0)
        check(set(n.attrib)==({"name"} if n.tag=="string" else {"name","value"}))
        keys[name]=(n.tag,n.get("value"),n.text)
    if path.name=="i18n.xml":
        check(keys=={"lang":("string",None,"en")})
    else:
        check(CONSENT_MODE in ("DENIED","ALLOWED"))
        if CONSENT_MODE=="DENIED":
            check(keys=={"enabled":("boolean","false",None)})
        else:
            check(set(keys)=={"enabled","last_check_at"} and keys["enabled"]==("boolean","true",None))
            kind,value,body=keys["last_check_at"]
            check(kind=="long" and body is None and type(value) is str and re.fullmatch(r"[1-9][0-9]{0,18}",value) is not None and int(value)<2**63)
    return hashlib.sha256(raw).hexdigest(),keys


def allowed_last(snapshot):
    keys=snapshot["prefs"]["update_check.xml"][1]
    check(set(keys)=={"enabled","last_check_at"} and keys["enabled"]==("boolean","true",None))
    kind,value,body=keys["last_check_at"]
    check(kind=="long" and body is None and type(value) is str and
          re.fullmatch(r"[1-9][0-9]{0,18}",value) is not None and int(value)<2**63)
    return int(value)


def expected_offline_manual(before,after,lower,upper):
    import copy
    old=allowed_last(before)
    new=allowed_last(after)
    check(type(lower) is int and type(upper) is int and old<new and lower<=new<=upper)
    expect=copy.deepcopy(before)
    # Only exact typed last timestamp and the corresponding raw XML hash may differ.
    old_digest,old_keys=expect["prefs"]["update_check.xml"]
    new_digest,new_keys=after["prefs"]["update_check.xml"]
    check(SHA.fullmatch(old_digest) and SHA.fullmatch(new_digest) and old_digest!=new_digest)
    old_keys["last_check_at"]=("long",str(new),None)
    check(old_keys==new_keys)
    expect["prefs"]["update_check.xml"]=(new_digest,old_keys)
    check(expect==after)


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


def expected_plus(before,after,lower,upper):
    import copy
    expected=copy.deepcopy(before)
    item=find_item(before,ACTIVE)
    cols=TABLES["item"]; rc=TABLES["stock_record"]
    check(atom(item,cols,"quantity")==3)
    old_id=atom(item,cols,"id")
    new=find_item(after,ACTIVE)
    now=atom(new,cols,"updated_at")
    check(type(now) is int and lower<=now<=upper and now>=atom(item,cols,"updated_at"))
    changed=list(item)
    changed[cols.index("quantity")]=typed(4.0)
    changed[cols.index("updated_at")]=typed(now)
    expected["data"]["item"]=tuple(tuple(changed) if r==item else r for r in before["data"]["item"])
    eid=sequence(before,"stock_record")+1
    expected["data"]["stock_record"]=before["data"]["stock_record"]+(tuple(typed(x) for x in
        (eid,old_id,"IN",1.0,3.0,4.0,None,"MANUAL","Quick add",None,now)),)
    expected["data"]["sqlite_sequence"]=tuple((typed("stock_record"),typed(eid)) if
        atom(r,("name","seq"),"name")=="stock_record" else r for r in before["data"]["sqlite_sequence"])
    check(expected==after)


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
        stage("ABSENT_PACKAGES")
        names=self.shell("pm","list","packages").splitlines()
        check("package:"+self.pkg not in names and "package:"+self.pkg+".next" not in names)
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
        stage("TRUSTED_AVD")
        avd=self.adb("emu","avd","name").splitlines()
        check(avd and avd[0]=="inventory-original-"+re.sub("[^A-Za-z0-9]","",self.work.name))
        stage("ADB_ROOT")
        self.owner_now()
        rr=self.adb("root",timeout=20).strip()
        check(rr in ("restarting adbd as root","adbd is already running as root"))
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
                        break
                    check(uid=="2000" and rr=="restarting adbd as root")
            else:
                check(es in ([],[[self.serial,"offline"]]))
            check(time.monotonic()<end); time.sleep(0.5)
        stage("ROOT_UID_SERIAL_EXACT")
        self.owner_now()
        check(devs()==[[self.serial,"device"]])
        stage("FINAL_OFFLINE_SETTLE")
        end=time.monotonic()+15
        while True:
            try:
                self.offline(); break
            except (Hold,subprocess.TimeoutExpired):
                check(time.monotonic()<end); time.sleep(0.5)
        passed()

    def old_window_diagnostic(self):
        # Fixed counts/booleans only. Never emit raw system or app hierarchy.
        try:
            resumed,focus=self.activity_window()
            print("QA_COMPAT_OLD_WINDOW=RESUMED_"+("EXACT" if resumed and all(self.exact_component(l) for l in resumed) else "UNCONFIRMED")+
                  ";FOCUS_"+("EXACT" if len(focus)==1 and self.exact_component(focus[0]) else "UNCONFIRMED"),flush=True)
            r=self.snapshot()
            print("QA_COMPAT_OLD_UI=CONSENT_"+("EXACT" if self.modal(r,"允许检查更新？",[],"不允许") is not None else "UNCONFIRMED")+
                  ";INVENTORY_"+("EXACT" if self.text(r,"库存") and self.target(r,"入库","content-desc") is not None else "UNCONFIRMED"),flush=True)
        except Exception:
            print("QA_COMPAT_OLD_UI=SNAPSHOT_UNCONFIRMED",flush=True)

    def old_install(self,apk,p):
        phase("OLD_INSTALL_UID")
        print("QA_COMPAT_OLD_INSTALL_STEP=INSTALL_COMMAND",flush=True)
        self.owner_now()
        check(self.adb("install",str(apk),timeout=90).splitlines().count("Success")==1)
        print("QA_COMPAT_OLD_INSTALL_STEP=INSTALL_SUCCESS_UID_LOOKUP",flush=True)
        self.uid=self.uid_now()
        print("QA_COMPAT_OLD_INSTALL_STEP=UID_EXACT",flush=True)
        self.installed(p,OLD_PROFILES[OLD_CODE]["version"],OLD_CODE)
        print("QA_COMPAT_OLD_INSTALL_STEP=OFFLINE",flush=True)
        self.offline()
        print("QA_COMPAT_OLD_INSTALL_STEP=AM_START",flush=True)
        out=self.shell("am","start","-W","-n",self.component)
        check("Status: ok" in out.splitlines())
        print("QA_COMPAT_OLD_INSTALL_STEP=AM_START_OK_OWNED_WINDOW",flush=True)
        try:
            self.wait(lambda r:self.modal(r,"允许检查更新？",[],"不允许") is not None or
                      (bool(self.text(r,"库存")) and self.target(r,"入库","content-desc") is not None))
        except Hold:
            self.old_window_diagnostic()
            raise
        print("QA_COMPAT_OLD_INSTALL_STEP=OWNED_COLD_LAUNCH",flush=True)
        passed()

    def physical_owner(self,root,node):
        for i,n in enumerate(self.ancestry(root,node)):
            if i>3 or n is root or n.get("package")!=self.pkg:
                return None
            if n.get("clickable")=="true":
                return n if n.get("enabled")=="true" else None
        return None

    def old_row(self,root,name,qty,action=None):
        result=[]
        for node in self.text(root,name):
            for scope in self.ancestry(root,node):
                if scope is root or scope.get("package")!=self.pkg or scope.get("scrollable")=="true":
                    break
                own=[n for n in scope.iter("node") if n.get("package")==self.pkg]
                matches=lambda t:[n for n in own if n.get("text")==t]
                nms=matches(name); plus=matches("＋"); minus=matches("−")
                amounts=matches(str(qty)); units=matches("pcs")
                if not all(len(x)==1 for x in (nms,plus,minus,amounts,units)):
                    continue
                if self.common_scope(root,[nms[0],plus[0],minus[0],amounts[0],units[0]]) is not scope:
                    continue
                item=scope if action is None else self.physical_owner(root,(plus if action=="plus" else minus)[0])
                if item is not None and scope in self.ancestry(root,item) and item not in result:
                    result.append(item)
                break
        return result[0] if len(result)==1 else None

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
        self.wait(lambda r:self.old_row(r,name,1) if OLD_CODE==6 else self.new_row(r,1))

    def settings_scroll_once(self,root):
        regions=[n for n in self.own(root) if n.get("scrollable")=="true"]
        check(len(regions)==1)
        x1,y1,x2,y2=self.bounds(regions[0])
        check(x2-x1>=80 and y2-y1>=180)
        self.current();self.offline()
        x=(x1+x2)//2
        self.shell("input","swipe",str(x),str(y1+(y2-y1)*4//5),str(x),str(y1+(y2-y1)//5),"350")

    def seek_settings(self,finder):
        for _ in range(6):
            root=self.snapshot()
            n=finder(root)
            if n is not None:return n
            self.settings_scroll_once(root)
        raise Hold()

    def consent_panel(self,root,mode,action=None):
        switch=self.unique_node(root,"Check for updates","content-desc")
        disclosure=self.unique_node(root,"Checks only after consent; you can turn it off.","text")
        if switch is None or disclosure is None:return None
        if switch.get("checkable")!="true" or switch.get("checked")!=("true" if mode=="ALLOWED" else "false"):return None
        if switch.get("enabled")!=("false" if mode=="MISSING" else "true"):return None
        prompt="Update checks are not yet authorized. If allowed, the app checks automatically no more than once per 24 hours."
        if mode=="MISSING":
            question=self.unique_node(root,prompt,"text")
            a=self.target(root,"Allow update checks")
            d=self.target(root,"Do not allow")
            if any(x is None for x in (question,a,d)) or a is d:return None
            scope=self.common_scope(root,[switch,disclosure,question,a,d])
            if scope is None or scope.get("scrollable")=="true":return None
            aa,dd=self.bounds(a),self.bounds(d)
            if max(aa[0],dd[0])<min(aa[2],dd[2]) and max(aa[1],dd[1])<min(aa[3],dd[3]):return None
            return a if action=="ALLOWED" else d if action=="DENIED" else switch
        if action is not None or self.text(root,prompt) or self.text(root,"Allow update checks") or self.text(root,"Do not allow"):return None
        return switch

    def version_action(self,root,version):
        nodes=[self.unique_node(root,x,"text") for x in ("App version","Tap to check for updates","v"+version)]
        if any(n is None for n in nodes):return None
        scope=self.common_scope(root,nodes)
        if scope is None or scope.get("scrollable")=="true":return None
        row=self.physical_owner(root,nodes[0])
        if row is None or row is not scope or any(row not in self.ancestry(root,n) for n in nodes):return None
        a,b,c,d=self.bounds(row)
        if d-b>self.height//3:return None
        return row

    def old10_consent(self):
        # Actual v1.4.4 has no first-launch modal. Explicit MISSING choices
        # live in Settings; do not fake preference state or tap for MISSING.
        check(OLD_CODE==10)
        self.offline()
        self.tap("Stats");self.tap("Settings","content-desc")
        self.seek_settings(lambda r:self.consent_panel(r,"MISSING"))
        check(self.consent_panel(self.snapshot(),"MISSING") is not None)
        if CONSENT_MODE!="MISSING":
            check(CONSENT_MODE in ("DENIED","ALLOWED"))
            if CONSENT_MODE=="ALLOWED":self.allowed_floor=int(self.shell("date","+%s").strip())*1000
            self.offline()
            self.act_scoped(lambda r:self.consent_panel(r,"MISSING",CONSENT_MODE))
            self.offline()
            self.wait(lambda r:self.consent_panel(r,CONSENT_MODE),seconds=35)
            if CONSENT_MODE=="ALLOWED":
                # Genuine Allow invokes automatic check, wholly offline.
                # Version action only once settled; never invoke it on old10.
                def anchor(r):
                    nodes=[self.unique_node(r,x,"text") for x in ("App version","v1.4.4")]
                    if any(n is None for n in nodes):return None
                    scope=self.common_scope(r,nodes)
                    return scope if scope is not None and scope.get("scrollable")!="true" else None
                self.seek_settings(anchor)
                self.wait(lambda r:self.version_action(r,"1.4.4") is not None and not self.text(r,"Checking for updates…"),seconds=75)
        else:
            check(self.consent_panel(self.snapshot(),"MISSING") is not None)
        self.tap("Back","content-desc");self.tap("Inventory")
        self.wait(lambda r:bool(self.text(r,"Inventory")) and self.target(r,"Add Stock","content-desc") is not None)
        self.offline()
        print("QA_V145_OLD10_ACTUAL_CONSENT="+CONSENT_MODE,flush=True)

    def old_ui_seed(self):
        phase("OLD_UI_SEED")
        self.offline()
        if OLD_CODE==6:
            check(CONSENT_MODE in ("DENIED","ALLOWED"))
            if CONSENT_MODE=="ALLOWED":self.allowed_floor=int(self.shell("date","+%s").strip())*1000
            self.act_scoped(lambda r:self.modal(r,"允许检查更新？",
                ["启动时会向 GitHub 查询最新版本号。","请求不含任何本地数据，也不需要账号。可随时在设置里关闭。"],
                "允许" if CONSENT_MODE=="ALLOWED" else "不允许"))
        else:
            root=self.snapshot()
            check(self.modal(root,"允许检查更新？",[],"不允许") is None)
        self.offline()
        self.tap("EN")
        self.wait(lambda r:bool(self.text(r,"Inventory")) and self.target(r,"Add Stock","content-desc") is not None)
        if OLD_CODE==10:self.old10_consent()
        else:check(OLD_CODE==6 or (OLD_CODE==8 and CONSENT_MODE=="MISSING"))
        print("QA_COMPAT_OLD_UI_STEP=ACTIVE",flush=True)
        self.old_add(ACTIVE)
        for old in (1,2):
            self.act_scoped(lambda r:self.old_row(r,ACTIVE,old,"plus") if OLD_CODE==6 else self.new_row(r,old,True))
            self.wait(lambda r:self.old_row(r,ACTIVE,old+1) if OLD_CODE==6 else self.new_row(r,old+1))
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

    def capture(self):
        import tempfile
        self.force_stop()
        self.offline()
        base=self.root_dir()
        paths={
            "inventory.db":(base+"/databases/inventory.db",32*1024*1024,True),
            "inventory.db-wal":(base+"/databases/inventory.db-wal",32*1024*1024,False),
            "inventory.db-shm":(base+"/databases/inventory.db-shm",1024*1024,False),
            "inventory.db-journal":(base+"/databases/inventory.db-journal",32*1024*1024,False),
            "i18n.xml":(base+"/shared_prefs/i18n.xml",65536,True),
            "update_check.xml":(base+"/shared_prefs/update_check.xml",65536,CONSENT_MODE!="MISSING")
        }
        # Exact known ordinary preference file set: any extra file HOLD.
        names=self.shell("ls","-1A",base+"/shared_prefs").splitlines()
        want=["i18n.xml"] if CONSENT_MODE=="MISSING" else ["i18n.xml","update_check.xml"]
        check(sorted(names)==sorted(want))
        first={name:self.remote_meta(*params) for name,params in paths.items()}
        check(first["inventory.db-journal"] is None)
        with tempfile.TemporaryDirectory(prefix="compat-capture-",dir=self.work) as temp:
            host=Path(temp)
            for name,meta in first.items():
                if meta is None:
                    continue
                path,cap,_=paths[name]
                self.owner_now()
                out=bounded_run(["adb","-s",self.serial,"exec-out","head","-c",str(meta[0]+1),path],
                                timeout=30,stdout_cap=meta[0],stderr_cap=1024*1024)
                check(out.returncode==0 and len(out.stdout)==meta[0] and
                      len(out.stderr)<=1024*1024 and hashlib.sha256(out.stdout).hexdigest()==meta[4])
                with (host/name).open("xb") as f: f.write(out.stdout)
            second={name:self.remote_meta(*params) for name,params in paths.items()}
            check(first==second and sorted(self.shell("ls","-1A",base+"/shared_prefs").splitlines())==sorted(want))
            names=self.shell("ps","-A","-o","NAME").splitlines()
            check(not any(n.strip()==self.pkg or n.strip().startswith(self.pkg+":") for n in names))
            data=db_snapshot(host/"inventory.db")
            data["prefs"]={"i18n.xml":prefs_snapshot(host/"i18n.xml")}
            if CONSENT_MODE!="MISSING":
                data["prefs"]["update_check.xml"]=prefs_snapshot(host/"update_check.xml")
            else:
                check(first["update_check.xml"] is None and not (host/"update_check.xml").exists())
                data["prefs"]["update_check.xml"]=None
        check(self.uid_now()==self.uid)
        self.offline()
        return data

    def fixture(self,before):
        # Only one nonempty rare barcode_memo row; conditional on actual
        # owned userdebug /system/bin/sqlite3 and exact app UID execution.
        # No app UI barcode scan/network, no replacement or chmod/chown/restorecon.
        phase("SYNTHETIC_FIXTURE")
        base=self.root_dir()
        db=base+"/databases/inventory.db"
        def test(args):
            out=bounded_run(["adb","-s",self.serial,"shell",*args],
                            timeout=15,stdout_cap=65536,stderr_cap=65536)
            check(len(out.stdout)<=65536 and len(out.stderr)<=65536)
            return out
        if test(["test","-x","/system/bin/sqlite3"]).returncode!=0:
            print("QA_COMPAT_BARCODE_MEMO=EMPTY_UNEXERCISED",flush=True)
            return before
        u=test(["su",str(self.uid),"id","-u"])
        if u.returncode!=0 or u.stdout.decode("utf-8",errors="strict").strip()!=str(self.uid):
            print("QA_COMPAT_BARCODE_MEMO=EMPTY_UNEXERCISED",flush=True)
            return before
        cols=TABLES["item"]
        item=find_item(before,ACTIVE)
        cat=atom(item,cols,"category_id")
        check(type(cat) is int and cat>0 and not before["data"]["barcode_memo"])
        timestamp=int(self.shell("date","+%s").strip())*1000
        check(0<timestamp<2**63-1)
        perms_before=self.shell("stat","-c","%u:%g:%a",db).strip()
        label_before=self.shell("ls","-Zd",db).strip()
        check(re.fullmatch(r"\d+:\d+:[0-7]+",perms_before) is not None and
              label_before.startswith("u:object_r:app_data_file:") and label_before.endswith(" "+db))
        # Insert exactly one synthetic record with nonnull brand/spec/category.
        # Fixed literals only, numeric bindings derived from already validated
        # wholly synthetic old app database. No user-supplied SQL.
        sql=("PRAGMA foreign_keys=ON; BEGIN IMMEDIATE; "
             "INSERT INTO barcode_memo (barcode,name,brand,spec,category_id,hit_count,source,updated_at) "
             "VALUES ('QA-UPGRADE-BARCODE-A','UpgradeBarcodeMemoA','QABrand','QASpec',"+
             str(cat)+",2,'local',"+str(timestamp)+"); COMMIT;\n")
        self.owner_now()
        out=bounded_run(["adb","-s",self.serial,"shell","su",str(self.uid),
                         "/system/bin/sqlite3","-batch","-bail",db],
                        input_bytes=sql.encode("ascii"),timeout=30,stdout_cap=65536,stderr_cap=65536)
        check(out.returncode==0 and len(out.stdout)<=65536 and len(out.stderr)<=65536)
        check(self.shell("stat","-c","%u:%g:%a",db).strip()==perms_before and
              self.shell("ls","-Zd",db).strip()==label_before)
        after=self.capture()
        import copy
        expected=copy.deepcopy(before)
        seq=sequence(before,"barcode_memo")+1
        expected["data"]["barcode_memo"]=(tuple(typed(x) for x in
            (seq,"QA-UPGRADE-BARCODE-A","UpgradeBarcodeMemoA","QABrand","QASpec",cat,2,"local",timestamp)),)
        prior=[r for r in before["data"]["sqlite_sequence"] if atom(r,("name","seq"),"name")!="barcode_memo"]
        prior.append((typed("barcode_memo"),typed(seq)))
        expected["data"]["sqlite_sequence"]=tuple(sorted(prior,key=lambda r:r[0][1]))
        check(expected==after)
        print("QA_COMPAT_BARCODE_MEMO=CONTROLLED_SYNTHETIC_NONEMPTY",flush=True)
        # Verify actual old app still launches and reads same stock; no UI
        # interaction with barcode memo, do not claim scanner behavior.
        self.reopen()
        self.wait(lambda r:self.old_row(r,ACTIVE,3) if OLD_CODE==6 else self.new_row(r,3))
        stable=self.capture()
        check(stable==after)
        passed()
        return stable

    def candidate_upgrade(self,p):
        phase("UPGRADE_SAME_UID")
        self.installed(p["old"],OLD_PROFILES[OLD_CODE]["version"],OLD_CODE)
        self.offline()
        self.owner_now()
        check(self.adb("install","-r",str(self.work/"signed.apk"),timeout=90).strip().splitlines()[-1]=="Success")
        self.installed(p["new"],"1.4.5",11)
        self.offline()
        passed()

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

    def require_recent(self,stamp):
        now=(int(self.shell("date","+%s").strip())+1)*1000
        check(type(stamp) is int and 0<=now-stamp<24*60*60*1000)

    def allowed_settings(self,perform_manual=False):
        phase("SIGNED_ALLOWED_SETTINGS")
        self.offline()
        self.tap("Stats")
        self.tap("Settings","content-desc")
        def read_panel(root):
            switch=self.unique_node(root,"Check for updates","content-desc")
            if switch is None or len(self.text(root,"Checks only after consent; you can turn it off."))!=1:
                return None
            if switch.get("checkable")!="true" or switch.get("checked")!="true" or switch.get("enabled")!="true":
                return None
            return switch
        def scroll_once(root):
            regions=[n for n in self.own(root) if n.get("scrollable")=="true"]
            check(len(regions)==1)
            x1,y1,x2,y2=self.bounds(regions[0])
            check(x2-x1>=80 and y2-y1>=180)
            self.current()
            self.offline()
            x=(x1+x2)//2
            self.shell("input","swipe",str(x),str(y1+(y2-y1)*4//5),str(x),str(y1+(y2-y1)//5),"350")
        for _ in range(6):
            root=self.snapshot()
            if read_panel(root) is not None: break
            scroll_once(root)
        else: raise Hold()
        check(read_panel(self.snapshot()) is not None)
        # Current exact production Compose version row. Three literal visible
        # text nodes, one same scoped enabled clickable app-owned row. No
        # inferred or broad ancestor and no alternate/combined text fallback.
        def version_row(root):
            nodes=[self.unique_node(root,x,"text") for x in
                   ("App version","Tap to check for updates","v1.4.5")]
            if any(n is None for n in nodes):
                return None
            scope=self.common_scope(root,nodes)
            if scope is None or scope.get("scrollable")=="true":
                return None
            row=self.physical_owner(root,nodes[0])
            if row is None or row is not scope or any(row not in self.ancestry(root,n) for n in nodes):
                return None
            a,b,c,d=self.bounds(row)
            if d-b>self.height//3:
                return None
            return row
        def no_effect_controls(root):
            return not any(self.text(root,x) for x in
                ("Download and verify","Prepare installation","Confirm installation request",
                 "Continue system confirmation","Open system permission settings","Verify installed version",
                 "Downloading and verifying the APK…","APK verified. Choose explicitly to prepare installation.",
                 "The update flow is held and will not resume automatically. Do not uninstall the original app or clear inventory data.",
                 "Update unconfirmed; no automatic retry.","Action unconfirmed; no automatic retry."))
        for _ in range(6):
            root=self.snapshot()
            if version_row(root) is not None: break
            scroll_once(root)
        else: raise Hold()
        root=self.snapshot()
        check(version_row(root) is not None and no_effect_controls(root) and
              not self.text(root,"No update was confirmed.") and not self.text(root,"Checking for updates…"))
        self.offline()
        print("QA_ALLOWED_SIGNED_CHECKED_MANUAL_ACTIONABLE=PASS",flush=True)
        result=None
        if perform_manual:
            phase("OFFLINE_MANUAL_RESERVATION")
            lower=int(self.shell("date","+%s").strip())*1000
            self.offline()
            self.act_scoped(version_row)
            self.offline()
            # Offline bounded transport refusal can produce this generic
            # terminal, never interpret it as proof of dispatch/HTTP/availability.
            def terminal(r):
                check(no_effect_controls(r))
                return len(self.text(r,"No update was confirmed."))==1 and version_row(r) is not None
            self.wait(terminal,seconds=75)
            root=self.snapshot()
            check(terminal(root) and not self.text(root,"Checking for updates…"))
            self.offline()
            upper=(int(self.shell("date","+%s").strip())+1)*1000
            result=lower,upper
            print("QA_ALLOWED_OFFLINE_NO_VERIFIED_UPDATE=PASS;NO_HTTP_CLAIM",flush=True)
        self.tap("Back","content-desc")
        self.tap("Inventory")
        self.wait(lambda r:self.new_row(r,3) is not None)
        self.offline()
        passed()
        return result

    def signed_nonallowed_settings(self):
        phase("SIGNED_SETTINGS_NO_UPDATE_REQUEST")
        check(CONSENT_MODE in ("DENIED","MISSING"))
        self.offline();self.tap("Stats");self.tap("Settings","content-desc")
        self.seek_settings(lambda r:self.consent_panel(r,CONSENT_MODE))
        root=self.snapshot()
        check(self.consent_panel(root,CONSENT_MODE) is not None)
        check(not self.text(root,"Tap to check for updates") and not self.text(root,"Checking for updates…"))
        self.tap("Back","content-desc");self.tap("Inventory")
        self.wait(lambda r:self.new_row(r,3) is not None)
        self.offline()
        print("QA_COMPAT_SIGNED_SETTINGS_CONSENT="+CONSENT_MODE+";NO_ACTION",flush=True);passed()

    def candidate_read(self,qty):
        self.start()
        self.offline()
        self.wait(lambda r:bool(self.text(r,"Inventory")) and
                  self.new_row(r,qty) is not None)
        self.offline()

    def upgrade(self,p):
        self.initial_device()
        self.old_install(self.work/"old.apk",p["old"])
        self.old_ui_seed()
        phase("BASELINE_CANONICAL")
        before=self.capture();verify_old_seed(before)
        l0=None
        if CONSENT_MODE=="ALLOWED":
            l0=allowed_last(before);check(self.allowed_floor<=l0)
            self.require_recent(l0)
            print("QA_ALLOWED_OLD_TRUE_RECENT_TYPED_LAST=PASS",flush=True)
        elif CONSENT_MODE=="MISSING":check(before["prefs"]["update_check.xml"] is None)
        else:check(before["prefs"]["update_check.xml"][1]=={"enabled":("boolean","false",None)})
        report_digest("OLD_UI",before)
        baseline=self.fixture(before)
        if l0 is not None:check(allowed_last(baseline)==l0)
        phase("BASELINE_CANONICAL");report_digest("BASELINE",baseline);passed()
        self.candidate_upgrade(p)
        phase("PRELAUNCH_EQ")
        s1=self.capture();check(s1==baseline);report_digest("PRELAUNCH",s1)
        sess0=self.installer_receipt();passed()
        phase("FIRST_LAUNCH_EQ")
        if l0 is not None:self.require_recent(l0)
        self.candidate_read(3)
        if CONSENT_MODE=="ALLOWED":self.allowed_settings()
        else:self.signed_nonallowed_settings()
        phase("FIRST_LAUNCH_EQ")
        s2=self.capture();check(s2==baseline and self.installer_receipt()==sess0)
        report_digest("FIRST_LAUNCH",s2);passed()
        phase("RELAUNCH_EQ")
        if l0 is not None:self.require_recent(l0)
        self.candidate_read(3)
        s3=self.capture();check(s3==baseline and self.installer_receipt()==sess0)
        report_digest("RELAUNCH",s3);passed()
        if l0 is not None:
            print("QA_ALLOWED_AUTO_THROTTLE_TYPED_UNCHANGED=PASS",flush=True)
            self.require_recent(l0)
            self.candidate_read(3)
            bounds=self.allowed_settings(perform_manual=True);check(bounds is not None)
            phase("MANUAL_ONLY_TYPED_LAST_DELTA")
            s4=self.capture();expected_offline_manual(s3,s4,*bounds)
            check(self.installer_receipt()==sess0)
            report_digest("OFFLINE_MANUAL",s4);passed()
            print("QA_ALLOWED_EXACT_TRUE_LAST_ONLY_DELTA=PASS;NO_HTTP_CLAIM",flush=True)
            phase("POST_MANUAL_RELAUNCH_EQ")
            self.require_recent(allowed_last(s4))
            self.candidate_read(3)
            s5=self.capture();check(s5==s4 and self.installer_receipt()==sess0)
            report_digest("POST_MANUAL_RELAUNCH",s5);passed()
            writebase=s5
        else:writebase=s3
        phase("POST_WRITE_EXACT_DELTA")
        self.candidate_read(3)
        t0=int(self.shell("date","+%s").strip())*1000
        self.act_scoped(lambda r:self.new_row(r,3,True))
        self.wait(lambda r:self.new_row(r,4))
        t1=(int(self.shell("date","+%s").strip())+1)*1000
        written=self.capture();expected_plus(writebase,written,t0,t1)
        check(self.installer_receipt()==sess0)
        report_digest("POST_WRITE",written);passed()
        phase("POST_WRITE_RELAUNCH_EQ")
        self.candidate_read(4)
        persisted=self.capture();check(persisted==written and self.installer_receipt()==sess0)
        report_digest("POST_WRITE_RELAUNCH",persisted);passed()
        phase("TERMINAL_UNCHANGED")
        self.offline();self.installed(p["new"],"1.4.5",11)
        expect_file(self.work/"old.apk",p["old"]);expect_file(self.work/"signed.apk",p["new"])
        check(self.installer_receipt()==sess0);passed()
        print("QA_V145_CORE_RUNTIME=PASS;OLD="+str(OLD_CODE)+";CONSENT="+CONSENT_MODE+";NO_HTTP_CLAIM",flush=True)


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument("action",choices=("fetch","smoke"))
    parser.add_argument("pins")
    parser.add_argument("root")
    parser.add_argument("--serial",default="emulator-5562")
    parser.add_argument("--legacy",choices=tuple(LANES),required=True)
    args=parser.parse_args()
    p=load_pins(args.pins,args.legacy)
    root=Path(args.root).resolve(strict=True)
    check(root.is_dir() and root.name.startswith("inventory-original-upgrade-"))
    if args.action=="fetch":
        fetch(p,root)
        return
    check(not os.environ.get("QA_READ_TOKEN"))
    identity(root/"old.apk",p["old"],"old")
    identity(root/"signed.apk",p["new"],"new")
    print("QA_COMPAT_OLD_SHA256="+p["old"]["signed_sha256"],flush=True)
    print("QA_COMPAT_NEW_SHA256="+p["new"]["signed_sha256"],flush=True)
    print("QA_COMPAT_CERT_SHA256="+CERT,flush=True)
    CompatDevice(args.serial,"inventory",root).upgrade(p)


if __name__=="__main__":
    try:
        main()
    except Exception as exc:
        if PHASE=="DRAFT_ASSET":
            if isinstance(exc,urllib.error.HTTPError):
                status="HTTP_"+str(exc.code) if exc.code in (400,401,403,404,409,422,429,500,502,503,504) else "HTTP_OTHER"
                exc.close()
            elif isinstance(exc,urllib.error.URLError):
                status="TRANSPORT_ERROR"
            elif isinstance(exc,Hold):
                status="PIN_OR_POLICY_MISMATCH"
            else:
                status="UNEXPECTED_ERROR"
            fetch_diagnostic(status)
        print("QA_COMPAT_HOLD="+PHASE,flush=True)
        sys.exit(2)
