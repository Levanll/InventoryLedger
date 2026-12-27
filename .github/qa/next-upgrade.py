#!/usr/bin/env python3
"""Next same-package signed upgrade QA; disposable synthetic API34 only."""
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

PROFILES = {"inventory": ("Levanll/InventoryLedger", "cn.levanll.inventory.next",
             "cn.levanll.inventory.MainActivity", "1.4.3", 9,
             "next-v1.4.3", "InventoryLedger-Next-1.4.3.apk")}
PKG="cn.levanll.inventory.next"
REPO="Levanll/InventoryLedger"
OLD_SOURCE="e87b98afa56a607accf2bdb2fdc8dad3443a6486"
NEW_SOURCE="1fd3378dd6a01cc69f0d4576100a0256dc988e1b"
CERT="8a15bedb28f4b45fec8151a8a017c2a4ae91fee42b04d15b2d3c4a8226251fbd"
OLD_SHA="e90bcd033c9cdf249f6504f7f272744c970b4f4cb4915908e5c4117a35ea70eb"
OLD_ASSET=947334301
ACTIVE="NextUpgradeA"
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
    print("QA_NEXT_UPGRADE_" + PHASE + "=PASS", flush=True)


def load_pins(path):
    p=json.loads(Path(path).read_text(encoding="utf-8"))
    check(set(p)=={"old","new","candidate_branch"})
    check(p["candidate_branch"]=="next")
    for x in (p["old"],p["new"]):
        check(set(x)=={"release_id","asset_id","signed_sha256","signed_bytes",
                       "cert_sha256","asset_name","target_commitish","tag_ref_sha","tag_ref_type"})
        check(all(type(x[k]) is int and x[k]>0 for k in ("release_id","asset_id","signed_bytes")))
        check(x["signed_bytes"]<=128*1024*1024 and SHA.fullmatch(x["signed_sha256"]) is not None)
        check(x["cert_sha256"]==CERT and COMMIT.fullmatch(x["tag_ref_sha"]) is not None)
        check(x["tag_ref_type"] in ("commit","tag","absent"))
        check(re.fullmatch(r"[A-Za-z0-9._-]+\.apk",x["asset_name"]) is not None)
    check(COMMIT.fullmatch(NEW_SOURCE) is not None)
    check(p["old"]=={"release_id":498596238,"asset_id":OLD_ASSET,"signed_sha256":OLD_SHA,
          "signed_bytes":2922617,"cert_sha256":CERT,"asset_name":"InventoryLedger-Next-1.4.1.apk",
          "target_commitish":"next","tag_ref_sha":OLD_SOURCE,"tag_ref_type":"commit"})
    check(p["old"]["tag_ref_type"] in ("commit","tag"))
    check(p["new"]=={"release_id":499111579,"asset_id":949950883,
          "signed_sha256":"78226b3a56654262773c83d91b8844463dc2e8b0bd58b8bc0e67b4fc7b6dcdac",
          "signed_bytes":2922617,"cert_sha256":CERT,"asset_name":PROFILES["inventory"][6],
          "target_commitish":"next","tag_ref_sha":NEW_SOURCE,"tag_ref_type":"absent"})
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


def verify_remote(p,token,which):
    old=which=="old"
    x=p[which]
    tag="next-v1.4.1" if old else "next-v1.4.3"
    source=OLD_SOURCE if old else NEW_SOURCE
    fetch_stage("OLD_REF" if old else "NEW_REF")
    if not old:
        ref=json_api(REPO,"git/ref/heads/"+p["candidate_branch"],token)
        check(ref["ref"]=="refs/heads/"+p["candidate_branch"] and
              ref["object"]["type"]=="commit" and ref["object"]["sha"]==source)
    try:
        ref=json_api(REPO,"git/ref/tags/"+tag,token)
    except urllib.error.HTTPError as exc:
        check(not old and x["tag_ref_type"]=="absent" and exc.code==404)
        exc.close()
    else:
        check(ref["ref"]=="refs/tags/"+tag and ref["object"]["type"]==x["tag_ref_type"] and
              ref["object"]["sha"]==x["tag_ref_sha"])
        if x["tag_ref_type"]=="tag":
            obj=json_api(REPO,"git/tags/"+x["tag_ref_sha"],token)
            check(obj["sha"]==x["tag_ref_sha"] and obj["tag"]==tag and
                  obj["object"]["type"]=="commit" and obj["object"]["sha"]==source)
        else:
            check(ref["object"]["sha"]==source)
    fetch_stage("OLD_RELEASE" if old else "NEW_RELEASE")
    rel=json_api(REPO,"releases/"+str(x["release_id"]),token)
    check(rel["id"]==x["release_id"] and rel["draft"] is (not old) and
          rel["prerelease"] is True and rel["tag_name"]==tag and
          rel["target_commitish"]==x["target_commitish"])
    check(len(rel["assets"])==1)
    found=[asset for asset in rel["assets"] if asset["id"]==x["asset_id"]]
    check(len(found)==1 and sum(a["name"]==x["asset_name"] for a in rel["assets"])==1)
    asset=found[0]
    check(asset["name"]==x["asset_name"] and asset["state"]=="uploaded" and
          asset["size"]==x["signed_bytes"] and asset.get("digest")=="sha256:"+x["signed_sha256"])


def fetch(p,root):
    phase("DRAFT_ASSET")
    token=os.environ.pop("QA_READ_TOKEN","")
    check(token and not any(c in token for c in "\r\n"))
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
        print("QA_NEXT_UPGRADE_"+which.upper()+"_ASSET=PASS",flush=True)
    passed()


def run(args, timeout=30):
    out = subprocess.run([str(x) for x in args], stdout=subprocess.PIPE,
                         stderr=subprocess.PIPE, timeout=timeout, check=False)
    check(out.returncode == 0 and len(out.stdout) <= 2 * 1024 * 1024
          and len(out.stderr) <= 1024 * 1024)
    return out.stdout.decode("utf-8", errors="strict")


def identity(path, p, which):
    phase("OLD_SIGNED_IDENTITY" if which=="old" else "NEW_SIGNED_IDENTITY")
    expect_file(path, p)
    pkg=PKG
    name,code=("1.4.1",7) if which=="old" else ("1.4.3",9)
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

    def exact_component(self,line):
        # Next package and activity namespace differ. Only the full real component is valid.
        exact=(self.component,)
        return any(re.search(r"(?<![A-Za-z0-9_.$/])"+re.escape(x)+r"(?=\s|\}|$)",line) for x in exact)

    def activity_window(self):
        resumed=[l for l in self.shell("dumpsys","activity","activities").splitlines()
                 if re.search(r"(?:mResumedActivity|topResumedActivity)\s*[:=]",l)]
        focus=[l for l in self.shell("dumpsys","window").splitlines() if "mCurrentFocus=" in l]
        return resumed,focus

    def current(self):
        resumed,focus=self.activity_window()
        check(resumed and all(self.exact_component(l) for l in resumed))
        check(len(focus)==1 and self.exact_component(focus[0]))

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
    check(root.tag=="map")
    keys={}
    for n in root:
        name=n.get("name")
        check(name is not None and name not in keys and len(n)==0)
        keys[name]=(n.tag,n.get("value"),n.text)
    check(path.name=="i18n.xml" and keys=={"lang":("string",None,"en")})
    return hashlib.sha256(raw).hexdigest(),keys


def report_digest(name,snap):
    blob=json.dumps(snap,ensure_ascii=False,sort_keys=True,separators=(",",":"),allow_nan=False)
    print("QA_NEXT_UPGRADE_SNAPSHOT_"+name+"="+hashlib.sha256(blob.encode("utf-8")).hexdigest(),flush=True)


def find_item(snap,name):
    cols=TABLES["item"]
    matches=[r for r in snap["data"]["item"] if atom(r,cols,"name")==name]
    check(len(matches)==1)
    return matches[0]


def verify_old_seed(snap,now):
    cols=TABLES["item"]; rc=TABLES["stock_record"]
    check(len(snap["data"]["item"])==1 and len(snap["data"]["stock_record"])==1)
    item=find_item(snap,ACTIVE)
    check(atom(item,cols,"quantity")==3 and atom(item,cols,"unit")=="件"
          and atom(item,cols,"spec")=="" and atom(item,cols,"deleted_at") is None)
    check(atom(item,cols,"expiry_enabled")==1 and atom(item,cols,"shelf_life_days")==7)
    ident=atom(item,cols,"id"); prod=atom(item,cols,"production_date")
    check(type(ident) is int and ident>0 and type(prod) is int and 0<=now-prod<86_400_000)
    check(4<=((prod+7*86_400_000-now)//86_400_000)<=7)
    rec=[r for r in snap["data"]["stock_record"] if atom(r,rc,"item_id")==ident]
    check([(atom(r,rc,"type"),atom(r,rc,"delta"),atom(r,rc,"before_qty"),atom(r,rc,"after_qty"))
           for r in rec]==[("IN",3,0,3)])
    for t in ("category","category_rule","form_memo"):
        check(len(snap["data"][t])>0)
    check(any(atom(r,TABLES["form_memo"],"key")=="seed_version" and
              atom(r,TABLES["form_memo"],"value")=="2" for r in snap["data"]["form_memo"]))
    check(len(snap["data"]["barcode_memo"])==0 and snap["prefs"]["update_check.xml"] is None)
    print("QA_NEXT_UPGRADE_OLD_SEED_SCOPE=ACTIVE_ONE_ONE_HISTORY_TRACKED_EXPIRY;ZERO_SOFT_DELETE_UNEXERCISED",flush=True)
    return ident


def classify_root_response(exit_code,stdout,stderr):
    # Official Android 14 adbd affirmative/denial responses only.
    # The host may return success even when the daemon explicitly denies root.
    if len(stdout)>4096 or len(stderr)>4096:
        return "OVERSIZE"
    def exact_line(blob,expected):
        return blob in (expected,expected+b"\n",expected+b"\r\n")
    denial=b"adbd cannot run as root in production builds"
    if exact_line(stdout,denial) or exact_line(stderr,denial):
        return "EXPLICIT_DENIAL"
    if exit_code!=0:
        return "NONZERO"
    if stderr:
        return "UNEXPECTED_STDERR"
    if exact_line(stdout,b"restarting adbd as root"):
        return "ACK_RESTART"
    if exact_line(stdout,b"adbd is already running as root"):
        return "ACK_ALREADY_ROOT"
    return "UNKNOWN_RESPONSE"


class CompatDevice(Device):
    def uid_now(self):
        line=self.shell("pm","list","packages","-U",self.pkg).splitlines()
        matches=[re.fullmatch(r"package:"+re.escape(self.pkg)+r" uid:(\d+)",x) for x in line]
        matches=[m for m in matches if m]
        check(len(matches)==1)
        names=self.shell("pm","list","packages").splitlines()
        check("package:cn.levanll.inventory" not in names and "package:cn.levanll.inventory.test" not in names
              and "package:cn.levanll.inventory.next.test" not in names)
        uid=int(matches[0][1]); check(10000<=uid<20000)
        return uid

    def installed(self,p,version,code):
        print("QA_NEXT_UPGRADE_INSTALLED_STEP=UID_RECHECK",flush=True)
        check(self.uid_now()==self.uid)
        print("QA_NEXT_UPGRADE_INSTALLED_STEP=PACKAGE_METADATA",flush=True)
        dump=self.shell("dumpsys","package",self.pkg)
        check(re.search(r"(?m)^\s*versionCode="+str(code)+r"(?:\s|$)",dump) and
              re.search(r"(?m)^\s*versionName="+re.escape(version)+r"\s*$",dump))
        check(not re.search(r"(?m)^\s*flags=\[[^\]]*\bDEBUGGABLE\b",dump))
        print("QA_NEXT_UPGRADE_INSTALLED_STEP=BASE_PATH",flush=True)
        path=self.shell("pm","path",self.pkg).strip()
        check(re.fullmatch(r"package:/data/app/[A-Za-z0-9_./~+=-]+/base\.apk",path) is not None)
        target=self.work/"installed.apk"
        check(not target.exists())
        print("QA_NEXT_UPGRADE_INSTALLED_STEP=BASE_PULL",flush=True)
        self.adb("pull",path.removeprefix("package:"),str(target),timeout=60)
        print("QA_NEXT_UPGRADE_INSTALLED_STEP=BASE_DIGEST",flush=True)
        expect_file(target,p)
        target.unlink()
        print("QA_NEXT_UPGRADE_INSTALLED_STEP=VERIFIED",flush=True)

    def initial_device(self):
        phase("OWNED_DEVICE")
        stage=lambda s:print("QA_NEXT_UPGRADE_DEVICE_STEP="+s,flush=True)
        stage("SERIAL_API")
        check(self.serial=="emulator-5562")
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
        check(all("package:"+p not in names for p in ("cn.levanll.inventory","cn.levanll.inventory.test",
                  "cn.levanll.inventory.next","cn.levanll.inventory.next.test")))
        stage("INITIAL_OFFLINE")
        self.shell("cmd","connectivity","airplane-mode","enable")
        self.shell("svc","wifi","disable")
        self.shell("svc","data","disable")
        end=time.monotonic()+20
        while True:
            try:
                self.offline(); break
            except Hold:
                check(time.monotonic()<end); time.sleep(0.5)
        stage("TRUSTED_AVD")
        avd_name="next-signed-"+re.sub("[^A-Za-z0-9]","",self.work.name)
        avd=self.adb("emu","avd","name",timeout=5).splitlines()
        check(avd==[avd_name,"OK"])
        def dev_stage(s):
            print("QA_NEXT_UPGRADE_ROOT_READINESS="+s,flush=True)
        def bounded_timeout(end):
            left=end-time.monotonic()
            check(left>0)
            return min(5,left)
        def devs(end):
            lines=run(["adb","devices"],timeout=bounded_timeout(end)).splitlines()
            check(lines and lines[0]=="List of devices attached")
            es=[x.split() for x in lines[1:] if x.strip()]
            # Poll only absent or exactly our offline serial, never unauthorized or another device.
            if es in ([],[[self.serial,"offline"]]):
                dev_stage("ABSENT_OR_OWN_OFFLINE")
                return False
            check(es==[[self.serial,"device"]])
            return True
        def observation(end):
            if not devs(end):
                return None
            def adb_read(*args):
                return self.adb(*args,timeout=bounded_timeout(end))
            def shell_read(*args):
                return self.shell(*args,timeout=bounded_timeout(end)).strip()
            dev_stage("VERIFY_AVD")
            obs=adb_read("emu","avd","name").splitlines()
            check(obs==avd)
            dev_stage("VERIFY_BUILD")
            check(shell_read("getprop","ro.build.fingerprint")==fp)
            check(shell_read("getprop","ro.build.type")=="userdebug")
            check(shell_read("getprop","ro.debuggable")=="1")
            dev_stage("VERIFY_UID")
            uid=shell_read("id","-u")
            check(uid in ("0","2000"))
            dev_stage("VERIFY_ABSENT_PACKAGES")
            names=shell_read("pm","list","packages").splitlines()
            check(names.count("package:android")==1 and all(re.fullmatch(r"package:[A-Za-z0-9_.$]+",x) for x in names))
            check(all("package:"+p not in names for p in ("cn.levanll.inventory","cn.levanll.inventory.test",
                      "cn.levanll.inventory.next","cn.levanll.inventory.next.test")))
            dev_stage("VERIFY_OFFLINE")
            check(shell_read("settings","get","global","airplane_mode_on")=="1")
            check(shell_read("settings","get","global","mobile_data")=="0")
            check(re.search(r"(?i)wifi is disabled",shell_read("cmd","wifi","status")) is not None)
            check("Active default network: none" in shell_read("dumpsys","connectivity"))
            # No other serial or changed authorization state may appear during a valid observation.
            if not devs(end):
                return None
            dev_stage("OWN_UID_ZERO" if uid=="0" else "OWN_UID_SHELL")
            return uid
        stage("ADB_PRE_ROOT_READINESS")
        end=time.monotonic()+30
        prev=None
        while True:
            uid=observation(end)
            if uid is not None and uid==prev:
                break
            prev=uid
            check(time.monotonic()<end)
            time.sleep(0.5)
        # Exactly one root command, only after two fresh owned stable observations.
        stage("ADB_ROOT")
        try:
            result=subprocess.run(["adb","-s",self.serial,"root"],stdout=subprocess.PIPE,
                                  stderr=subprocess.PIPE,timeout=20,check=False)
        except subprocess.TimeoutExpired:
            print("QA_NEXT_UPGRADE_ROOT_EXIT=TIMEOUT",flush=True)
            print("QA_NEXT_UPGRADE_ROOT_RESPONSE=UNAVAILABLE",flush=True)
            raise Hold()
        except OSError:
            print("QA_NEXT_UPGRADE_ROOT_EXIT=UNAVAILABLE",flush=True)
            print("QA_NEXT_UPGRADE_ROOT_RESPONSE=UNAVAILABLE",flush=True)
            raise Hold()
        root_class=classify_root_response(result.returncode,result.stdout,result.stderr)
        print("QA_NEXT_UPGRADE_ROOT_EXIT="+("ZERO" if result.returncode==0 else "NONZERO"),flush=True)
        print("QA_NEXT_UPGRADE_ROOT_RESPONSE="+root_class,flush=True)
        check(root_class in ("ACK_RESTART","ACK_ALREADY_ROOT"))
        stage("ADB_RECONNECT")
        end=time.monotonic()+30
        stable=0
        while True:
            uid=observation(end)
            if uid=="0":
                stable+=1
                if stable==2:
                    break
            else:
                stable=0
                if uid is not None:
                    check(uid=="2000" and root_class=="ACK_RESTART")
            check(time.monotonic()<end)
            time.sleep(0.5)
        stage("ROOT_UID_SERIAL_EXACT")
        check(devs(end))
        check(self.shell("id","-u",timeout=bounded_timeout(end)).strip()=="0")
        stage("FINAL_OFFLINE_SETTLE")
        end=time.monotonic()+15
        while True:
            try:
                self.offline(); break
            except (Hold,subprocess.TimeoutExpired):
                check(time.monotonic()<end); time.sleep(0.5)
        passed()

    def old_install(self,apk,p):
        phase("OLD_INSTALL_UID")
        check(self.adb("install",str(apk),timeout=90).splitlines().count("Success")==1)
        self.uid=self.uid_now()
        self.installed(p,"1.4.1",7)
        self.offline()
        self.start()
        # Next update channel is unconfigured; no legacy consent action.
        self.wait(lambda r:bool(self.text(r,"库存")) and self.target(r,"入库","content-desc") is not None)
        passed()

    def inventory_row(self,root):
        controls=[n for n in self.own(root) if n.get("content-desc") in
            (f"Count physical stock: {ACTIVE}, recorded 3 pcs",
             f"Physical count unavailable: {ACTIVE}")]
        if len(controls)!=1:
            return None
        count=controls[0]
        for scope in self.ancestry(root,count):
            if scope is root or scope.get("package")!=self.pkg or scope.get("scrollable")=="true":
                break
            own=[n for n in scope.iter("node") if n.get("package")==self.pkg]
            names=[n for n in own if n.get("text")==ACTIVE]
            if len(names)!=1 or self.common_scope(root,[names[0],count]) is not scope:
                continue
            if count.get("content-desc")==f"Physical count unavailable: {ACTIVE}":
                amounts=[n for n in own if n.get("text") in ("3","3, Count","3\nCount")]
                units=[n for n in own if n.get("text")=="pcs"]
                if len(amounts)!=1 or len(units)!=1 or self.common_scope(root,[names[0],count,amounts[0],units[0]]) is not scope:
                    return None
            return scope
        return None

    def form_scope_raw(self,root):
        # Exact owned full-screen editor, as in the already successful Next
        # first-release full_form_save helper. Layout-only Rows may not be
        # accessibility nodes. Never accept the XML hierarchy root.
        title=self.unique_node(root,"Add Stock","text")
        save=self.target(root,"Save")
        back=self.target(root,"Back","content-desc")
        nodes=[title,save,back]
        if any(n is None for n in nodes):
            return None
        others=[set(self.ancestry(root,n)) for n in nodes[1:]]
        scope=next((n for n in self.ancestry(root,title) if all(n in a for a in others)),None)
        if scope is None or scope is root or scope.get("package")!=self.pkg:
            return None
        x1,y1,x2,y2=self.bounds(scope)
        for n in nodes:
            a,b,c,d=self.bounds(n)
            if not(x1<=a<c<=x2 and y1<=b<d<=y2):
                return None
        return scope

    def form_signature(self,root,initial=False):
        scope=self.form_scope_raw(root)
        scroll=self.owned_scroll(root,self.form_scope_raw)
        if scope is None or scroll is None:
            return None
        if initial:
            nodes=[self.unique_node(root,ACTIVE,"text"), self.unique_node(root,"3","text"),
                   self.target(root,"Enter exact quantity"),
                   self.unique_node(root,"Decrease inbound quantity","content-desc"),
                   self.unique_node(root,"Increase inbound quantity","content-desc")]
            if any(n is None or scroll not in self.ancestry(root,n) for n in nodes):
                return None
            x1,y1,x2,y2=self.bounds(scroll)
            for n in nodes:
                a,b,c,d=self.bounds(n)
                if not(x1<=a<c<=x2 and y1<=b<d<=y2):
                    return None
        return (self.locator(root,scope),self.bounds(scope),self.locator(root,scroll),self.bounds(scroll))

    def anchor_form(self):
        # The actual old form has exact name, quantity3 and quantity controls
        # before any scroll. Subsequent scrolls may hide them, but the same
        # stable form and scroll identity plus fixed title/Save/Back is required.
        first=self.snapshot()
        self.form_diagnostic(first,"ANCHOR")
        one=self.form_signature(first,initial=True)
        check(one is not None)
        second=self.snapshot()
        check(self.form_signature(second,initial=True)==one)
        self.form_identity=one

    def form_scope(self,root):
        if getattr(self,"form_identity",None) is None or self.form_signature(root)!=self.form_identity:
            return None
        return self.form_scope_raw(root)

    def form_diagnostic(self,root,where):
        check(where in ("ANCHOR","TRACK_OFF","TRACK_ON","HOLD"))
        def count(n): return "ZERO" if n==0 else ("ONE" if n==1 else "MANY")
        def flag(v): return v.upper() if v in ("true","false") else "UNKNOWN"
        try:
            scope=self.form_scope_raw(root)
            scroll=self.owned_scroll(root,self.form_scope_raw)
            scope_code="NONE" if scope is None else ("FULL" if self.bounds(scope)==(0,0,self.width,self.height) else "INSET")
            scrolls=[] if scope is None else [n for n in scope.iter("node") if n.get("package")==self.pkg and n.get("scrollable")=="true"]
            labels=[] if scope is None else [n for n in scope.iter("node") if n.get("package")==self.pkg and n.get("text")=="Track expiry"]
            switches=[] if scope is None else [n for n in scope.iter("node") if n.get("package")==self.pkg and n.get("class")=="android.widget.Switch"]
            attr=["NA"]*4
            common="NA"
            if len(switches)==1:
                n=switches[0]; attr=[flag(n.get(k)) for k in ("checkable","checked","enabled","clickable")]
            if len(labels)==1 and len(switches)==1:
                owner=next((n for n in self.ancestry(root,labels[0]) if n in self.ancestry(root,switches[0])),None)
                common="SCROLL" if owner is scroll and owner is not None else ("FORM" if owner is scope and owner is not None else
                    ("LOCAL" if owner is not None and owner is not root and owner.get("package")==self.pkg else "OTHER"))
            fields=[where,count(len(self.text(root,"Add Stock"))),count(len(self.text(root,"Save"))),
                    "ENABLED" if self.target(root,"Save") is not None else "UNCONFIRMED",
                    count(len(self.text(root,ACTIVE))),count(len(self.text(root,"3"))),scope_code,
                    count(len(scrolls)),"EXACT" if scroll is not None else "UNCONFIRMED",
                    count(len(labels)),count(len(switches)),*attr,common]
            print("QA_NEXT_UPGRADE_FORM_DIAGNOSTIC="+";".join(fields),flush=True)
        except (Hold,ValueError,TypeError,AttributeError):
            print("QA_NEXT_UPGRADE_FORM_DIAGNOSTIC="+where+";UNCONFIRMED",flush=True)

    def expiry_dialog_scope(self,root):
        title=self.unique_node(root,"Expiry review","text")
        close=self.target(root,"Close")
        refresh=self.target(root,"Refresh")
        scope=self.common_scope(root,[title,close,refresh])
        if scope is None:
            return None
        x1,y1,x2,y2=self.bounds(scope)
        if x1==0 or y1==0 or x2==self.width or y2==self.height:
            return None
        return scope

    def owned_scroll(self,root,scope_finder):
        scope=scope_finder(root)
        if scope is None:
            return None
        nodes=[n for n in scope.iter("node") if n.get("package")==self.pkg and
               n.get("scrollable")=="true" and n.get("enabled")=="true"]
        if len(nodes)!=1:
            return None
        n=nodes[0]; b=self.bounds(n); a=self.bounds(scope)
        if not(a[0]<=b[0]<b[2]<=a[2] and a[1]<=b[1]<b[3]<=a[3]):
            return None
        if b[2]-b[0]<200 or b[3]-b[1]<240:
            return None
        return n

    def find_scoped(self,finder,scope_finder,direction):
        check(direction in ("down","up"))
        for attempt in range(6):
            root=self.snapshot()
            scope=scope_finder(root)
            check(scope is not None)
            found=finder(root)
            if found is not None:
                check(scope in self.ancestry(root,found))
                return found
            if attempt==5:
                raise Hold()
            scroll=self.owned_scroll(root,scope_finder)
            check(scroll is not None)
            b=self.bounds(scroll); loc=self.locator(root,scroll)
            second=self.snapshot()
            check(scope_finder(second) is not None and finder(second) is None)
            again=self.owned_scroll(second,scope_finder)
            check(again is not None and self.bounds(again)==b and self.locator(second,again)==loc)
            x=(b[0]+b[2])//2
            y1=b[1]+(b[3]-b[1])*3//4; y2=b[1]+(b[3]-b[1])//4
            if direction=="up":
                y1,y2=y2,y1
            self.current()
            self.shell("input","swipe",str(x),str(y1),str(x),str(y2),"450")
        raise Hold()

    def track_switch(self,root,checked):
        scope=self.form_scope(root)
        scroll=self.owned_scroll(root,self.form_scope)
        if scope is None or scroll is None or checked not in ("false","true"):
            return None
        labels=[n for n in scope.iter("node") if n.get("package")==self.pkg and n.get("text")=="Track expiry"]
        switches=[n for n in scope.iter("node") if n.get("package")==self.pkg and n.get("class")=="android.widget.Switch"]
        if len(labels)!=1 or len(switches)!=1:
            return None
        label,n=labels[0],switches[0]
        if any(scroll not in self.ancestry(root,x) for x in (label,n)):
            return None
        if not(n.get("checkable")=="true" and n.get("checked")==checked and
               n.get("enabled")=="true" and n.get("clickable")=="true"):
            return None
        x1,y1,x2,y2=self.bounds(scroll)
        for node in (label,n):
            a,b,c,d=self.bounds(node)
            if not(x1<=a<c<=x2 and y1<=b<d<=y2):
                return None
        # Both unique exact controls are in the same verified scroll
        # container. The source Row has no semantics modifier; local Row
        # ancestry is not required. Only the actual checkable Switch is tapped.
        return n

    def scoped_target(self,root,scope_finder,label):
        scope=scope_finder(root); n=self.target(root,label)
        return n if scope is not None and n is not None and scope in self.ancestry(root,n) else None

    def scoped_text(self,root,scope_finder,label):
        scope=scope_finder(root); n=self.unique_node(root,label,"text")
        return n if scope is not None and n is not None and scope in self.ancestry(root,n) else None

    def old_ui_seed(self):
        phase("OLD_UI_SEED")
        self.tap("EN")
        self.wait(lambda r:bool(self.text(r,"Inventory")) and self.target(r,"Add Stock","content-desc") is not None)
        print("QA_NEXT_UPGRADE_OLD_UI_STEP=EN_INVENTORY",flush=True)
        self.tap("Add Stock","content-desc")
        self.visible("Add Stock")
        self.enter("e.g. Milk",ACTIVE)
        self.hide_ime()
        self.tap("Enter exact quantity")
        self.enter("Quantity (pcs)","3",old="1")
        self.hide_ime()
        self.act_scoped(lambda r:self.modal(r,"Enter exact quantity",["3"],"Apply"))
        print("QA_NEXT_UPGRADE_OLD_UI_STEP=QTY3",flush=True)
        try:
            self.anchor_form()
            off=lambda r:self.track_switch(r,"false")
            self.find_scoped(off,self.form_scope,"down")
            self.form_diagnostic(self.snapshot(),"TRACK_OFF")
            self.act_scoped(off)
            on=lambda r:self.track_switch(r,"true")
            self.wait(on)
            self.form_diagnostic(self.snapshot(),"TRACK_ON")
            print("QA_NEXT_UPGRADE_OLD_UI_STEP=TRACK_EXPIRY",flush=True)
            preset=lambda r:self.scoped_target(r,self.form_scope,"7 d")
            self.find_scoped(preset,self.form_scope,"down")
            self.act_scoped(preset)
            # Exact stored production/shelf-life and band are proven from typed old baseline.
            print("QA_NEXT_UPGRADE_OLD_UI_STEP=PRESET7_SENT",flush=True)
            def save(r):
                scope=self.form_scope(r)
                target=self.full_form_save(r,"Add Stock",[ACTIVE,"3"])
                return target if scope is not None and target is not None and scope in self.ancestry(r,target) else None
            self.find_scoped(save,self.form_scope,"up")
            self.act_scoped(save)
        except Hold:
            try:
                self.form_diagnostic(self.snapshot(),"HOLD")
            except Exception:
                print("QA_NEXT_UPGRADE_FORM_DIAGNOSTIC=HOLD;UNCONFIRMED",flush=True)
            raise
        self.wait(self.inventory_row)
        self.offline(); passed()

    def force_stop(self):
        check(self.uid_now()==self.uid)
        self.offline()
        self.shell("am","force-stop","--user","0",self.pkg)
        end=time.monotonic()+15
        while True:
            names=self.shell("ps","-A","-o","NAME").splitlines()
            if not any(n.strip()==self.pkg or n.strip().startswith(self.pkg+":") for n in names):
                break
            check(time.monotonic()<end); time.sleep(0.25)
        check(self.uid_now()==self.uid)

    def stopped(self):
        names=self.shell("ps","-A","-o","NAME").splitlines()
        check(not any(n.strip()==self.pkg or n.strip().startswith(self.pkg+":") for n in names))
        check(self.uid_now()==self.uid and self.shell("id","-u").strip()=="0")

    def owned_dir(self,path):
        check(re.fullmatch(r"/data/(?:data|user/0)/cn\.levanll\.inventory\.next(?:/(?:databases|shared_prefs))?",path))
        cmd=("if [ -L "+path+" ] || [ ! -d "+path+" ]; then exit 2; fi; "
             "readlink -f "+path+"; stat -c %u "+path)
        check(self.shell(cmd).splitlines()==[path,str(self.uid)])

    def root_dir(self):
        check(self.shell("id","-u").strip()=="0")
        p=self.shell("readlink","-f","/data/user/0/"+self.pkg).strip()
        check(p in ("/data/user/0/"+self.pkg,"/data/data/"+self.pkg))
        self.owned_dir(p)
        return p

    def owned_listing(self,base,child):
        # Fixed fresh synthetic app directories. Enumerate visible and hidden
        # entries with shell globbing; reject any unknown path without output
        # or reading it (including broken links, backup and transient files).
        allowed={"databases":("inventory.db","inventory.db-wal","inventory.db-shm"),
                 "shared_prefs":("i18n.xml",)}[child]
        parent=base+"/"+child
        self.owned_dir(base); self.owned_dir(parent)
        cases="|".join(parent+"/"+name for name in allowed)
        cmd=("for entry in "+parent+"/* "+parent+"/.[!.]* "+parent+"/..?*; do "
             'if [ -e "$entry" ] || [ -L "$entry" ]; then case "$entry" in '+
             cases+') printf "%s\\n" "${entry##*/}";; *) exit 2;; esac; fi; done')
        names=self.shell(cmd).splitlines()
        check(len(names)==len(set(names)) and set(names)<=set(allowed))
        self.owned_dir(base); self.owned_dir(parent)
        return tuple(sorted(names))

    def owned_capture_dirs(self,base):
        self.stopped()
        check(self.root_dir()==base)
        db=self.owned_listing(base,"databases")
        prefs=self.owned_listing(base,"shared_prefs")
        check("inventory.db" in db and prefs==("i18n.xml",))
        # Both exact Next sources have no configured updater; no XML other
        # than i18n is expected. update_check.xml is independently absent.
        self.stopped()
        return (db,prefs)

    def remote_meta(self,path,cap,required):
        # Exact fixed allowlisted path constructed below; no arbitrary shell input.
        check(re.fullmatch(r"/data/(?:data|user/0)/cn\.levanll\.inventory\.next/(?:databases/inventory\.db(?:-wal|-shm)?|shared_prefs/i18n\.xml)",path) is not None)
        self.stopped()
        self.owned_dir(path.rsplit("/",1)[0])
        cmd=("if [ -L "+path+" ]; then echo OTHER; elif [ -f "+path+
             " ]; then stat -c %s:%u:%a:%Y "+path+" && sha256sum "+path+
             "; elif [ -e "+path+" ]; then echo OTHER; else echo ABSENT; fi")
        value=self.shell(cmd).splitlines()
        if value==["ABSENT"]:
            check(not required)
            return None
        check(len(value)==2)
        m=re.fullmatch(r"(\d+):(\d+):([0-7]+):(\d+)",value[0])
        check(m and int(m[2])==self.uid and int(m[1])<=cap)
        h=re.fullmatch(r"([0-9a-f]{64})  "+re.escape(path),value[1])
        check(h is not None)
        return (int(m[1]),int(m[2]),m[3],int(m[4]),h[1])

    def capture(self):
        import tempfile
        self.force_stop()
        self.offline()
        base=self.root_dir()
        dirs=self.owned_capture_dirs(base)
        paths={
            "inventory.db":(base+"/databases/inventory.db",32*1024*1024,True),
            "inventory.db-wal":(base+"/databases/inventory.db-wal",32*1024*1024,False),
            "inventory.db-shm":(base+"/databases/inventory.db-shm",1024*1024,False),
            "i18n.xml":(base+"/shared_prefs/i18n.xml",65536,True)
        }
        first={name:self.remote_meta(*params) for name,params in paths.items()}
        check(set(dirs[0])=={name for name,meta in first.items() if name.startswith("inventory.db") and meta is not None})
        check(self.owned_capture_dirs(base)==dirs)
        with tempfile.TemporaryDirectory(prefix="compat-capture-",dir=self.work) as temp:
            host=Path(temp)
            for name,meta in first.items():
                if meta is None:
                    continue
                path,cap,_=paths[name]
                self.stopped()
                self.owned_dir(base); self.owned_dir(path.rsplit("/",1)[0])
                out=subprocess.run(["adb","-s",self.serial,"exec-out","cat",path],
                                   stdout=subprocess.PIPE,stderr=subprocess.PIPE,
                                   timeout=30,check=False)
                check(out.returncode==0 and len(out.stdout)==meta[0] and
                      len(out.stderr)<=1024*1024 and hashlib.sha256(out.stdout).hexdigest()==meta[4])
                with (host/name).open("xb") as f: f.write(out.stdout)
            check(self.owned_capture_dirs(base)==dirs)
            second={name:self.remote_meta(*params) for name,params in paths.items()}
            check(first==second and self.owned_capture_dirs(base)==dirs)
            print("QA_NEXT_UPGRADE_CAPTURE_DIRECTORIES=EXACT",flush=True)
            data=db_snapshot(host/"inventory.db")
            data["prefs"]={"i18n.xml":prefs_snapshot(host/"i18n.xml"),"update_check.xml":None}
        check(self.uid_now()==self.uid)
        self.offline()
        return data

    def candidate_upgrade(self,p):
        phase("UPGRADE_SAME_UID")
        self.installed(p["old"],"1.4.1",7)
        self.offline()
        check(self.adb("install","-r",str(self.work/"signed.apk"),timeout=90).strip().splitlines()[-1]=="Success")
        self.installed(p["new"],"1.4.3",9)
        self.offline()
        passed()

    def candidate_read(self):
        self.start()
        self.offline()
        self.wait(lambda r:bool(self.text(r,"Inventory")) and self.inventory_row(r) is not None)
        self.offline()

    def radio(self,root,label,checked):
        scope=self.expiry_dialog_scope(root)
        text=self.unique_node(root,label,"text")
        if scope is None or text is None or scope not in self.ancestry(root,text):
            return None
        # Compose 1.6.8 maps Selected/Role.RadioButton to checked+checkable,
        # and omits the accessibility click action for the already-selected node.
        for n in self.ancestry(root,text)[:3]:
            if n is scope or n.get("package")!=self.pkg:
                return None
            if n.get("class")=="android.widget.RadioButton":
                return n if n.get("checkable")=="true" and n.get("checked")==checked and n.get("enabled")=="true" and n.get("clickable")==("false" if checked=="true" else "true") else None
        return None

    def expiry_smoke(self,ident):
        phase("EXPIRY_VIEW_NO_WRITE")
        self.candidate_read()
        self.tap("Expiry")
        self.wait(self.expiry_dialog_scope)
        def txt(label,direction):
            return self.find_scoped(lambda r:self.scoped_text(r,self.expiry_dialog_scope,label),self.expiry_dialog_scope,direction)
        def select(label,direction):
            fn=lambda r:self.radio(r,label,"false")
            self.find_scoped(fn,self.expiry_dialog_scope,direction)
            self.act_scoped(fn)
            self.wait(lambda r:self.radio(r,label,"true"))
        txt("1 records","down")
        txt("Showing 1 of 1 records","down")
        self.find_scoped(lambda r:self.radio(r,"All · 1","true"),self.expiry_dialog_scope,"down")
        select("Expiring soon (4–7 whole days) · 1","down")
        txt("Showing 1 of 1 records","up")
        txt(f"Record 1 · ID {ident}","down")
        txt(ACTIVE,"down")
        txt("Expiring soon (4–7 whole days)","down")
        print("QA_NEXT_UPGRADE_EXPIRY_STEP=SOON_ROW_EXACT",flush=True)
        select("Expired · 0","up")
        txt("Showing 0 of 1 records","up")
        txt("No records with this status in this review.","down")
        print("QA_NEXT_UPGRADE_EXPIRY_STEP=EXPIRED_EMPTY_EXACT",flush=True)
        select("All · 1","up")
        txt("Showing 1 of 1 records","up")
        txt(f"Record 1 · ID {ident}","down")
        self.act_scoped(lambda r:self.scoped_target(r,self.expiry_dialog_scope,"Close"))
        self.wait(lambda r:self.inventory_row(r) is not None and self.expiry_dialog_scope(r) is None)
        self.offline()
        passed()

    def upgrade(self,p):
        self.initial_device()
        self.old_install(self.work/"old.apk",p["old"])
        self.old_ui_seed()
        phase("BASELINE_CANONICAL")
        before=self.capture()
        now=int(self.shell("date","+%s").strip())*1000
        ident=verify_old_seed(before,now)
        report_digest("BASELINE",before)
        passed()
        self.candidate_upgrade(p)
        phase("PRELAUNCH_EQ")
        s1=self.capture(); check(s1==before); report_digest("PRELAUNCH",s1); passed()
        phase("FIRST_LAUNCH_EQ")
        self.candidate_read()
        s2=self.capture(); check(s2==before); report_digest("FIRST_LAUNCH",s2); passed()
        phase("RELAUNCH_EQ")
        self.candidate_read()
        s3=self.capture(); check(s3==before); report_digest("RELAUNCH",s3); passed()
        self.expiry_smoke(ident)
        phase("POST_EXPIRY_VIEW_EQ")
        s4=self.capture(); check(s4==before); report_digest("POST_EXPIRY_VIEW",s4); passed()
        phase("TERMINAL_UNCHANGED")
        self.offline()
        self.installed(p["new"],"1.4.3",9)
        expect_file(self.work/"old.apk",p["old"])
        expect_file(self.work/"signed.apk",p["new"])
        passed()
        print("QA_NEXT_UPGRADE_RUNTIME=PASS",flush=True)


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument("action",choices=("fetch","smoke"))
    parser.add_argument("pins")
    parser.add_argument("root")
    parser.add_argument("--serial",default="emulator-5562")
    args=parser.parse_args()
    p=load_pins(args.pins)
    root=Path(args.root).resolve(strict=True)
    check(root.is_dir() and root.name.startswith("next-signed-smoke-"))
    if args.action=="fetch":
        fetch(p,root)
        return
    check(not os.environ.get("QA_READ_TOKEN"))
    identity(root/"old.apk",p["old"],"old")
    identity(root/"signed.apk",p["new"],"new")
    print("QA_NEXT_UPGRADE_OLD_SHA256="+p["old"]["signed_sha256"],flush=True)
    print("QA_NEXT_UPGRADE_NEW_SHA256="+p["new"]["signed_sha256"],flush=True)
    print("QA_NEXT_UPGRADE_CERT_SHA256="+CERT,flush=True)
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
        print("QA_NEXT_UPGRADE_HOLD="+PHASE,flush=True)
        sys.exit(2)
