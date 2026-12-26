#!/usr/bin/env python3
"""First Next release smoke. Exact signed draft asset; synthetic disposable emulator only."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time
import urllib.request
import urllib.error
import urllib.parse
import xml.etree.ElementTree as ET

PROFILES = {
    "inventory": ("Levanll/InventoryLedger", "cn.levanll.inventory.next",
                  "cn.levanll.inventory.MainActivity", "1.4.1", 7,
                  "next-v1.4.1", "InventoryLedger-Next-1.4.1.apk"),
    "stove": ("Levanll/StoveSide", "cn.levanll.stoveside.next",
              "cn.levanll.stoveside.MainActivity", "1.0.8", 9,
              "next-v1.0.8", "StoveSide-Next-1.0.8.apk"),
}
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
    print("QA_SIGNED_SMOKE_" + PHASE + "=PASS", flush=True)


def load_pins(path):
    p = json.loads(Path(path).read_text(encoding="utf-8"))
    check(set(p) == {"profile", "source_commit", "release_id", "asset_id",
                     "signed_sha256", "signed_bytes", "cert_sha256"})
    check(p["profile"] in PROFILES)
    check(COMMIT.fullmatch(p["source_commit"]) is not None)
    check(SHA.fullmatch(p["signed_sha256"]) is not None)
    check(SHA.fullmatch(p["cert_sha256"]) is not None)
    check(all(type(p[x]) is int and p[x] > 0 for x in
              ("release_id", "asset_id", "signed_bytes")))
    check(p["signed_bytes"] <= 128 * 1024 * 1024)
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
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        url = urllib.parse.urlparse(newurl)
        check(url.scheme == "https" and url.hostname in
              {"release-assets.githubusercontent.com", "objects.githubusercontent.com"}
              and not url.username and not url.password and url.port in (None, 443))
        # Never propagate the API credential across the signed asset redirect.
        return urllib.request.Request(newurl, headers={"Accept": "application/octet-stream"})


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        raise Hold()


def request(repo, path, token, accept, binary=False):
    # Fixed repo and exact IDs only; no arbitrary caller URL.
    url = "https://api.github.com/repos/" + repo + "/" + path
    req = urllib.request.Request(url, method="GET", headers={
        "Authorization": "Bearer " + token,
        "Accept": accept,
        "X-GitHub-Api-Version": "2022-11-28",
        "User-Agent": "next-signed-release-smoke",
    })
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), AssetRedirect() if binary else NoRedirect())
    return opener.open(req, timeout=30)


def json_api(repo, path, token):
    with request(repo, path, token, "application/vnd.github+json") as response:
        check(response.status == 200)
        raw = response.read(2 * 1024 * 1024 + 1)
        check(len(raw) <= 2 * 1024 * 1024)
        return json.loads(raw)


def verify_remote(p, token):
    repo, pkg, activity, name, code, tag, asset_name = PROFILES[p["profile"]]
    fetch_stage("NEXT_REF")
    head = json_api(repo, "git/ref/heads/next", token)
    check(head["ref"] == "refs/heads/next" and head["object"]["type"] == "commit"
          and head["object"]["sha"] == p["source_commit"])
    fetch_stage("RELEASE_GET")
    release = json_api(repo, "releases/" + str(p["release_id"]), token)
    fetch_stage("RELEASE_IDENTITY")
    check(release["id"] == p["release_id"] and release["draft"] is True
          and release["prerelease"] is True and release["target_commitish"] == "next"
          and release["tag_name"] == tag)
    fetch_stage("ASSET_MEMBERSHIP")
    matches = [a for a in release["assets"] if a["id"] == p["asset_id"]]
    check(len(matches) == 1)
    a = matches[0]
    check(sum(b["name"] == asset_name for b in release["assets"]) == 1)
    fetch_stage("ASSET_METADATA")
    check(a["name"] == asset_name and a["size"] == p["signed_bytes"]
          and a["state"] == "uploaded" and a.get("digest") == "sha256:" + p["signed_sha256"])
    # GitHub's draft UI creates its tag only on publication. Until then only
    # an absent exact ref, or an already exact lightweight ref, is admissible.
    fetch_stage("TAG_REF")
    try:
        ref = json_api(repo, "git/ref/tags/" + tag, token)
    except urllib.error.HTTPError as exc:
        check(exc.code == 404)
        exc.close()
        fetch_diagnostic("HTTP_404_EXPECTED")
    else:
        check(ref["ref"] == "refs/tags/" + tag and ref["object"]["type"] == "commit"
              and ref["object"]["sha"] == p["source_commit"])


def fetch(p, root):
    phase("DRAFT_ASSET")
    token = os.environ.pop("QA_READ_TOKEN", "")
    check(token and not any(c in token for c in "\r\n"))
    verify_remote(p, token)
    fetch_stage("PRIVATE_TARGET")
    target = root / "signed.apk"
    check(not target.exists())
    repo = PROFILES[p["profile"]][0]
    start = time.monotonic()
    fetch_stage("ASSET_GET")
    with request(repo, "releases/assets/" + str(p["asset_id"]), token,
                 "application/octet-stream", binary=True) as response:
        check(response.status == 200)
        fetch_stage("ASSET_BYTES")
        n = 0
        with target.open("xb") as out:
            while True:
                chunk = response.read(65536)
                if not chunk:
                    break
                n += len(chunk)
                check(n <= p["signed_bytes"] and time.monotonic() - start < 180)
                out.write(chunk)
    fetch_stage("ASSET_DIGEST")
    expect_file(target, p)
    verify_remote(p, token)
    fetch_stage("COMPLETE")
    fetch_diagnostic("PASS")
    passed()


def run(args, timeout=30):
    out = subprocess.run([str(x) for x in args], stdout=subprocess.PIPE,
                         stderr=subprocess.PIPE, timeout=timeout, check=False)
    check(out.returncode == 0 and len(out.stdout) <= 2 * 1024 * 1024
          and len(out.stderr) <= 1024 * 1024)
    return out.stdout.decode("utf-8", errors="strict")


def identity(path, p):
    phase("SIGNED_IDENTITY")
    expect_file(path, p)
    _, pkg, activity, name, code, _, _ = PROFILES[p["profile"]]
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
        self.dumpfile = "/data/local/tmp/next-smoke-owned.xml"
        self.width, self.height = 0, 0

    def adb(self, *args, timeout=30):
        return run(["adb", "-s", self.serial, *args], timeout)

    def shell(self, *args, timeout=30):
        return self.adb("shell", *args, timeout=timeout)

    def current(self):
        activities = self.shell("dumpsys", "activity", "activities")
        resumed = [l for l in activities.splitlines()
                   if re.search(r"(?:mResumedActivity|topResumedActivity)\s*[:=]", l)]
        check(resumed and all(re.search(re.escape(self.component)+r"(?=\s|\}|$)",l) for l in resumed))
        focus = [l for l in self.shell("dumpsys", "window").splitlines()
                 if "mCurrentFocus=" in l]
        check(len(focus) == 1 and self.pkg + "/" in focus[0])

    def snapshot(self):
        self.current()
        self.shell("rm", "-f", self.dumpfile)
        out = self.shell("uiautomator", "dump", self.dumpfile, timeout=25)
        check("dumped to:" in out.lower())
        raw = self.shell("cat", self.dumpfile)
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

    def viewport_signature(self,root,viewport):
        vb=self.bounds(viewport)
        out=[]
        for n in viewport.iter("node"):
            if n is viewport or n.get("package")!=self.pkg:
                continue
            val=(n.get("text",""),n.get("content-desc",""))
            if not any(val):
                continue
            try:
                x1,y1,x2,y2=self.bounds(n)
            except Hold:
                continue
            if vb[0]<=x1<x2<=vb[2] and vb[1]<=y1<y2<=vb[3]:
                out.append((val,(x1,y1,x2,y2)))
        check(out)
        return tuple(out)

    def scroll(self,direction="down"):
        root=self.snapshot()
        v=[n for n in self.own(root) if n.get("scrollable")=="true"]
        check(len(v)==1)
        b=self.bounds(v[0])
        path=self.locator(root,v[0])
        before=self.viewport_signature(root,v[0])
        x1,y1,x2,y2=b
        check(y2-y1>=100)
        x=(x1+x2)//2
        low,high=y1+(y2-y1)//4,y2-(y2-y1)//4
        if direction=="down":
            low,high=high,low
        self.current()
        self.shell("input","swipe",str(x),str(low),str(x),str(high),"350")
        time.sleep(0.5)
        after=self.snapshot()
        nextv=[n for n in self.own(after) if n.get("scrollable")=="true"
               and self.locator(after,n)==path and self.bounds(n)==b]
        check(len(nextv)==1 and self.viewport_signature(after,nextv[0])!=before)

    def find_scroll(self, finder, steps=4):
        for i in range(steps+1):
            root = self.snapshot()
            found = finder(root)
            if found is not None and found is not False:
                return found
            if i < steps:
                self.scroll()
        raise Hold()

    def tap_scroll(self, label, attr="text"):
        self.find_scroll(lambda r: self.target(r, label, attr))
        self.tap(label, attr)

    def start(self):
        out = self.shell("am", "start", "-W", "-n", self.component)
        check("Status: ok" in out.splitlines())
        self.wait(lambda root:True)

    def reopen(self):
        self.offline()
        self.shell("am", "force-stop", self.pkg)
        self.start()
        self.offline()

    def offline(self):
        check(self.shell("settings","get","global","airplane_mode_on").strip()=="1"
              and self.shell("settings","get","global","mobile_data").strip()=="0"
              and re.search(r"(?i)wifi is disabled",self.shell("cmd","wifi","status"))
              and "Active default network: none" in self.shell("dumpsys","connectivity"))

    def setup(self, apk, p):
        phase("DEVICE")
        check(self.serial == "emulator-5562")
        check(self.shell("getprop", "ro.build.version.sdk").strip() == "34")
        check(self.shell("getprop", "ro.product.model").strip() == "sdk_gphone64_x86_64")
        check(self.shell("getprop", "ro.hardware").strip() == "ranchu")
        fp = self.shell("getprop", "ro.build.fingerprint").strip()
        check(fp == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys")
        dims = self.shell("wm", "size")
        sizes = re.findall(r"(?:Physical|Override) size: (\d+)x(\d+)", dims)
        check(sizes and tuple(map(int, sizes[-1])) == (1080, 1920))
        self.width, self.height = 1080, 1920
        den = re.findall(r"(?:Physical|Override) density: (\d+)", self.shell("wm", "density"))
        check(den and int(den[-1]) == 360)
        check(self.shell("settings", "get", "system", "font_scale").strip() == "1.0")
        names = self.shell("pm", "list", "packages").splitlines()
        check("package:" + self.pkg not in names and "package:" + self.pkg.removesuffix(".next") not in names)
        self.shell("cmd", "connectivity", "airplane-mode", "enable")
        self.shell("svc", "wifi", "disable")
        self.shell("svc", "data", "disable")
        end = time.monotonic()+20
        while time.monotonic() < end:
            if (self.shell("settings","get","global","airplane_mode_on").strip() == "1"
                and self.shell("settings","get","global","mobile_data").strip() == "0"
                and re.search(r"(?i)wifi is disabled",self.shell("cmd","wifi","status"))
                and "Active default network: none" in self.shell("dumpsys","connectivity")):
                break
            time.sleep(1)
        else:
            raise Hold()
        passed()
        phase("INSTALL")
        check(self.adb("install", str(apk), timeout=90).splitlines().count("Success")==1)
        pkg_line = self.shell("pm", "list", "packages", "-U", self.pkg).strip()
        m = re.fullmatch("package:" + re.escape(self.pkg) + r" uid:(\d+)", pkg_line)
        check(m is not None and int(m.group(1)) >= 10000)
        self.uid = int(m.group(1))
        dump = self.shell("dumpsys", "package", self.pkg)
        check(re.search(r"\bversionCode=" + str(self.code) + r"(?:\s|$)",dump))
        check(re.search(r"\bversionName=" + re.escape(self.name) + r"(?:\s|$)",dump))
        path = self.shell("pm","path",self.pkg).strip()
        check(re.fullmatch(r"package:/data/app/[A-Za-z0-9_./~+=-]+/base\.apk",path) is not None)
        installed = self.work / "installed.apk"
        self.adb("pull", path.removeprefix("package:"), str(installed), timeout=60)
        expect_file(installed,p)
        installed.unlink()
        if self.profile == "stove":
            # First launch requests this one permission. Grant only the fresh
            # synthetic package to avoid the unrelated system modal; no timer or
            # notification behavior is exercised by this minimal smoke.
            self.shell("pm","grant",self.pkg,"android.permission.POST_NOTIFICATIONS")
            check("android.permission.POST_NOTIFICATIONS: granted=true" in
                  self.shell("dumpsys","package",self.pkg))
        self.offline()
        passed()
        phase("COLD_LAUNCH")
        self.start()
        passed()

    def current_label(self, regex):
        def find(root):
            values = {n.get("content-desc") for n in self.own(root)
                      if re.fullmatch(regex,n.get("content-desc",""))}
            return next(iter(values)) if len(values)==1 else None
        return self.wait(find)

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

    def inventory_row(self,root):
        # Recent-name chip can repeat the name. Select only the current stock
        # row's exact owned count control and physical card-name scope.
        controls=[n for n in self.own(root) if n.get("content-desc") in
            ("Count physical stock: SmokeStockA, recorded 3 pcs",
             "Physical count unavailable: SmokeStockA")]
        if len(controls)!=1:
            return None
        count=controls[0]
        for scope in self.ancestry(root,count):
            if scope is root or scope.get("package")!=self.pkg:
                break
            if scope.get("scrollable")=="true":
                break
            owned=[n for n in scope.iter("node") if n.get("package")==self.pkg]
            names=[n for n in owned if n.get("text")=="SmokeStockA"]
            if len(names)!=1 or self.common_scope(root,[names[0],count]) is not scope:
                continue
            # Do not require the separate physical-count feature to be admitted.
            # If its control is unavailable, exact quantity/unit text must be
            # independently visible inside this same physical stock card.
            if count.get("content-desc")=="Physical count unavailable: SmokeStockA":
                amounts=[n for n in owned if n.get("text") in ("3","3, Count","3\nCount")]
                units=[n for n in owned if n.get("text")=="pcs"]
                if len(amounts)!=1 or len(units)!=1:
                    return None
                if self.common_scope(root,[names[0],count,amounts[0],units[0]]) is not scope:
                    return None
            return scope
        return None

    def inventory(self):
        phase("INVENTORY_MAIN")
        self.tap("EN")
        self.wait(lambda r:bool(self.text(r,"Inventory")) and
                  self.target(r,"Add Stock","content-desc") is not None)
        passed()
        phase("INVENTORY_ADD")
        self.tap("Add Stock","content-desc")
        self.visible("Add Stock")
        self.enter("e.g. Milk","SmokeStockA")
        self.hide_ime()
        self.tap("Enter exact quantity")
        self.enter("Quantity (pcs)","3",old="1")
        self.hide_ime()
        self.act_scoped(lambda r:self.modal(r,"Enter exact quantity",["3"],"Apply"))
        self.act_scoped(lambda r:self.full_form_save(r,"Add Stock",["SmokeStockA"]))
        self.wait(self.inventory_row)
        passed()
        phase("INVENTORY_RELAUNCH")
        self.reopen()
        self.wait(self.inventory_row)
        passed()

    def recipe_card(self,root):
        name=self.unique_node(root,"SmokeRecipeA","text")
        note=self.unique_node(root,"SmokeNoteA","text")
        action=self.target(root,"View steps: SmokeRecipeA","content-desc")
        scope=self.common_scope(root,[name,note,action])
        if scope is None or scope.get("scrollable")=="true":
            return None
        return action

    def stove(self):
        phase("STOVE_MAIN")
        self.tap("设置")
        self.tap("English")
        self.wait(lambda r:bool(self.text(r,"Settings")) and
                  self.target(r,"Recipes") is not None)
        self.tap("Recipes")
        self.wait(lambda r:self.target(r,"New recipe") is not None)
        passed()
        phase("STOVE_RECIPE")
        self.tap("New recipe")
        self.enter("Dish name","SmokeRecipeA")
        self.hide_ime()
        self.enter("Notes (optional)","SmokeNoteA")
        self.hide_ime()
        self.tap("Add step")
        self.find_scroll(lambda r:self.target(r,"What to do",editable=True))
        self.enter("What to do","SmokeStepA")
        self.hide_ime()
        # Step title is meaningful; no duration/notification/timer test.
        # Return to verified editor title/name/note and Save one time.
        save=lambda r:self.full_form_save(r,"New recipe",["SmokeRecipeA","SmokeNoteA"])
        for i in range(4):
            if save(self.snapshot()) is not None:
                break
            if i==3:
                raise Hold()
            self.scroll("up")
        self.act_scoped(save)
        self.wait(self.recipe_card)
        passed()
        phase("STOVE_RELAUNCH")
        self.reopen()
        # AppRoot may reopen Cooking; exact Recipes tab is used only if the
        # owned persisted recipe card is not already visible.
        if self.recipe_card(self.snapshot()) is None:
            self.tap("Recipes")
        self.wait(self.recipe_card)
        self.act_scoped(self.recipe_card)
        self.act_scoped(lambda r:self.modal(r,"Recipe steps",
            ["SmokeRecipeA","SmokeNoteA","Step 1","SmokeStepA","No timer"],"Close"))
        self.wait(self.recipe_card)
        passed()

def main():
    parser=argparse.ArgumentParser()
    parser.add_argument("action",choices=("fetch","smoke"))
    parser.add_argument("pins")
    parser.add_argument("root")
    parser.add_argument("--serial",default="emulator-5562")
    a=parser.parse_args()
    p=load_pins(a.pins)
    root=Path(a.root).resolve(strict=True)
    check(root.is_dir() and root.name.startswith("next-signed-smoke-"))
    if a.action=="fetch":
        fetch(p,root)
        return
    # Runtime step must not inherit the draft read token.
    check(not os.environ.get("QA_READ_TOKEN"))
    apk=root/"signed.apk"
    identity(apk,p)
    print("QA_SIGNED_PACKAGE="+PROFILES[p["profile"]][1],flush=True)
    print("QA_SIGNED_SHA256="+p["signed_sha256"],flush=True)
    print("QA_SIGNED_BYTES="+str(p["signed_bytes"]),flush=True)
    print("QA_SIGNED_CERT_SHA256="+p["cert_sha256"],flush=True)
    d=Device(a.serial,p["profile"],root)
    d.setup(apk,p)
    if p["profile"]=="inventory":
        d.inventory()
    else:
        d.stove()
    phase("UNCHANGED")
    d.offline()
    expect_file(apk,p)
    passed()
    print("QA_SIGNED_SMOKE_RUNTIME=PASS",flush=True)


if __name__=="__main__":
    try:
        main()
    except Exception as exc:
        if PHASE == "DRAFT_ASSET":
            if isinstance(exc, urllib.error.HTTPError):
                status = ("HTTP_" + str(exc.code) if exc.code in
                          (400, 401, 403, 404, 405, 409, 422, 429, 500, 502, 503, 504)
                          else "HTTP_OTHER")
                exc.close()
            elif isinstance(exc, urllib.error.URLError):
                status = "TRANSPORT_ERROR"
            elif isinstance(exc, Hold):
                status = "PIN_OR_POLICY_MISMATCH"
            else:
                status = "UNEXPECTED_ERROR"
            fetch_diagnostic(status)
        print("QA_SIGNED_SMOKE_HOLD="+PHASE,flush=True)
        sys.exit(2)
