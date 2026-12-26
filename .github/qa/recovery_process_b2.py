"""Isolated synthetic process replacement B2. One safe background am kill only."""
import hashlib
import pathlib
import re
import time

ROUTE_IDS=("toolbar","horizontal_breadcrumb","breadcrumb","header_title","header_container","app_bar",
           "title","roots_list","container_roots","drawer_roots","roots_toolbar","container_save")
DRAWER_IDS=("roots_list","container_roots","drawer_roots","roots_toolbar")
GOOD="QA Recovery Good"
DENIED="QA Recovery Denied"
FILENAME="inventoryledger-recovery-v1.json"
CANCELLED="已取消，不会写入数据；系统可能留下空文件。"
TERMINAL_PREFIXES=("已写入并完成本次回读校验","已取消，不会写入数据","未能完成位置选择",
                   "所选文档不可访问","无法取得完整数据","无法确认导出完整性")

def installed_now(q):
    # Only exact owned installed package base APK and expected local bytes.
    q.owned()
    paths=((q.TARGET,"app/build/outputs/apk/debug/app-debug.apk"),
           (q.TEST,"app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"))
    for pkg,rel in paths:
        q.uid(pkg)
        path=q.shell("pm","path",pkg)
        q.need(re.fullmatch(r"package:/data/app/[A-Za-z0-9_./~+=-]+/base\.apk",path) is not None)
        location=path.removeprefix("package:")
        digest=hashlib.sha256((pathlib.Path(q.source)/rel).read_bytes()).hexdigest()
        receipt=q.shell("sha256sum",location)
        q.need(re.fullmatch(re.escape(digest)+r"\s+"+re.escape(location),receipt) is not None)
    q.owned()

def provider_roots_seen(q):
    # Fixed own provider discovery receipt, not a provider bootstrap/query.
    q.owned();q.uid(q.TEST)
    command="test -d shared_prefs && test ! -L shared_prefs && "\
            "test -f shared_prefs/qa-recovery-discovery.xml && test ! -L shared_prefs/qa-recovery-discovery.xml && "\
            "stat -c %s shared_prefs/qa-recovery-discovery.xml"
    size=q.shell("run-as "+q.TEST+" sh -c '"+command+"'")
    q.need(re.fullmatch("[1-9][0-9]{0,3}",size) and int(size)<=4096)
    payload=q.raw(q.base+["exec-out","run-as",q.TEST,"cat","shared_prefs/qa-recovery-discovery.xml"],4096)
    q.need(len(payload)==int(size) and b"<!" not in payload)
    root=q.XML.fromstring(payload)
    q.need(root.tag=="map" and not root.attrib and len(root)==3)
    values={}
    for child in root:
        key=child.attrib.get("name");value=child.attrib.get("value","")
        q.need(child.tag=="int" and set(child.attrib)=={"name","value"} and not len(child) and
               key in ("started","roots_requested","roots_returned") and key not in values and
               re.fullmatch("[1-9][0-9]{0,3}|10000",value) is not None)
        values[key]=int(value)
    q.need(values["roots_requested"]==values["roots_returned"])
    print("QA_RECOVERY_B2_OWN_PROVIDER_ROOTS_DISCOVERED=PASS",flush=True)

def provider_empty(q):
    # Exact test UID, fixed private synthetic file length and fixed counter XML.
    q.owned();q.uid(q.TEST)
    check="test -d app_qa-recovery-documents && test ! -L app_qa-recovery-documents && "\
          "test -f app_qa-recovery-documents/good.json && test ! -L app_qa-recovery-documents/good.json && "\
          "test ! -e app_qa-recovery-documents/denied.json && test ! -L app_qa-recovery-documents/denied.json && "\
          "test -d shared_prefs && test ! -L shared_prefs && "\
          "test -f shared_prefs/qa-recovery-receipts.xml && test ! -L shared_prefs/qa-recovery-receipts.xml && "\
          "stat -c %s app_qa-recovery-documents/good.json shared_prefs/qa-recovery-receipts.xml"
    sizes=q.shell("run-as "+q.TEST+" sh -c '"+check+"'").splitlines()
    q.need(len(sizes)==2 and sizes[0]=="0" and re.fullmatch("[1-9][0-9]{0,3}",sizes[1]) and int(sizes[1])<=4096)
    payload=q.raw(q.base+["exec-out","run-as",q.TEST,"cat","shared_prefs/qa-recovery-receipts.xml"],4096)
    q.need(len(payload)==int(sizes[1]) and b"<!" not in payload)
    root=q.XML.fromstring(payload)
    q.need(root.tag=="map" and not root.attrib and len(root)==1)
    item=root[0]
    q.need(item.tag=="int" and item.attrib=={"name":"qa-good-document:qa_creates","value":"1"} and len(item)==0)
    # Writes, reads and read-ok can only be positive committed counters; their
    # absence plus zero exact bytes proves no provider open/write/read admitted.
    print("QA_RECOVERY_B2_PROVIDER_EMPTY=CREATE1;WRITE0;READ0;READ_OK0;BYTES0",flush=True)

def assert_no_stale_screen(q,root):
    own=[n for n in root.iter("node") if n.get("package")==q.TARGET]
    q.need(bool(own) and not any(n.get("text","").startswith(TERMINAL_PREFIXES) for n in own) and
           not any(n.get("text")=="选择位置并导出" for n in own))

def inventory_selected(q,root):
    hits=[]
    for n in q.nodes(root,q.TARGET,"库存"):
        if any(a.get("package")==q.TARGET and a.get("selected")=="true" for a in q.lineage(root,n)[:4]):
            hits.append(n)
    if not hits:return None
    q.need(len(hits)==1);q.bounds(hits[0]);return hits[0]

def open_review(q):
    root,_=q.await_node(q.MAIN,lambda r:inventory_selected(q,r))
    assert_no_stale_screen(q,root)
    q.act(q.MAIN,lambda r:q.clickable(r,q.TARGET,"统计"))
    q.act(q.MAIN,lambda r:q.clickable(r,q.TARGET,"设置","content-desc"))
    q.visible(q.MAIN,"设置")
    q.scroll_find(q.MAIN,"本地检查与恢复文档")
    q.visible(q.MAIN,"本地恢复合约检查")
    assert_no_stale_screen(q,q.snap(q.MAIN))

def choose_location(q):
    # A fresh actual explicit disclosure click and explicit Choose.
    q.scroll_find(q.MAIN,"保存恢复文档")
    q.visible(q.MAIN,"保存恢复文档")
    print("QA_RECOVERY_B2_EXPLICIT_DISCLOSURE=PASS",flush=True)
    q.scroll_find(q.MAIN,"选择位置并导出")
    return q.wait_current(q.component)

def resource_is(value,name):
    return value in ("com.android.documentsui:id/"+name,"com.google.android.documentsui:id/"+name)

def resource_nodes(q,root,name):
    return [n for n in root.iter("node") if n.get("package")==q.picker and resource_is(n.get("resource-id"),name)]

def visible_unique_resource(q,root,name):
    matches=resource_nodes(q,root,name)
    q.need(len(matches)==1);q.bounds(matches[0]);return matches[0]

def drawer(q,root,opening):
    show=q.nodes(root,q.picker,"Show roots","content-desc")
    hide=q.nodes(root,q.picker,"Hide roots","content-desc")
    q.need(len(show)==1 and not hide and show[0].get("enabled")=="true")
    q.bounds(show[0])
    toolbar=visible_unique_resource(q,root,"toolbar")
    q.need(toolbar in q.lineage(root,show[0]))
    for name in DRAWER_IDS:
        if opening:visible_unique_resource(q,root,name)
        else:q.need(not resource_nodes(q,root,name))

def filename(q,root):
    hits=q.nodes(root,q.picker,FILENAME)
    q.need(len(hits)==1 and hits[0].get("class")=="android.widget.EditText" and hits[0].get("enabled")=="true")
    q.bounds(hits[0])

def show_root_control(q,root):
    drawer(q,root,False)
    filename(q,root)
    n=q.nodes(root,q.picker,"Show roots","content-desc")[0]
    q.need(n.get("class") in ("android.widget.ImageButton","androidx.appcompat.widget.AppCompatImageButton"))
    owner=q.clickable(root,q.picker,"Show roots","content-desc")
    q.need(owner is n)
    return owner

def good_root_control(q,root):
    drawer(q,root,True)
    labels=q.nodes(root,q.picker,GOOD)
    q.need(len(labels)==1 and len(q.nodes(root,q.picker,DENIED))==1)
    label=labels[0];q.bounds(label)
    roots=visible_unique_resource(q,root,"roots_list")
    q.need(roots in q.lineage(root,label))
    owner=q.clickable(root,q.picker,GOOD)
    q.need(owner is not None and owner is not roots and roots in q.lineage(root,owner))
    return owner

def route_id(node):
    value=node.get("resource-id","")
    if not value:return "NONE"
    if value=="android:id/title":return "ANDROID_TITLE"
    for name in ROUTE_IDS:
        if resource_is(value,name):return name
    return "OTHER"

def selected_good(q,root):
    drawer(q,root,False)
    filename(q,root)
    q.need(not q.nodes(root,q.picker,DENIED))
    labels=q.nodes(root,q.picker,GOOD)
    q.need(len(labels)==2)
    for role in ("toolbar","horizontal_breadcrumb","app_bar"):
        visible_unique_resource(q,root,role)
    roles={}
    for label in labels:
        q.need(label.get("enabled")=="true" and
               label.get("class") in ("android.widget.TextView","androidx.appcompat.widget.AppCompatTextView"))
        b=q.bounds(label);chain=[]
        for parent in q.lineage(root,label)[1:11]:
            q.need(parent.get("package")==q.picker)
            role=route_id(parent)
            if role not in ("OTHER","NONE"):
                q.need(q.contains(q.bounds(parent),b))
                chain.append(role)
        role=("toolbar" if chain==["toolbar","app_bar"] and route_id(label)=="NONE" else
              "horizontal_breadcrumb" if chain==["horizontal_breadcrumb","app_bar"] and route_id(label)=="OTHER" else None)
        q.need(role is not None and role not in roles)
        roles[role]=b
    q.need(set(roles)=={"toolbar","horizontal_breadcrumb"})
    a,b=roles["toolbar"],roles["horizontal_breadcrumb"]
    q.need(a[2]<=b[0] or b[2]<=a[0] or a[3]<=b[1] or b[3]<=a[1])
    return a,b

def save_control(q,root,expected):
    q.need(selected_good(q,root)==expected)
    labels=q.nodes(root,q.picker,"Save")+q.nodes(root,q.picker,"SAVE")
    q.need(len(labels)==1 and labels[0].get("class")=="android.widget.Button" and labels[0].get("enabled")=="true")
    owner=q.clickable(root,q.picker,labels[0].get("text"))
    q.need(owner is labels[0]);return owner

def old_picker_save(q,old_picker):
    # All snapshot/tap calls use q.dead_picker and exact process-absence guard.
    q.act(q.component,lambda root:show_root_control(q,root))
    q.act(q.component,lambda root:good_root_control(q,root))
    first,unused=q.await_node(q.component,lambda root:selected_good(q,root))
    route=selected_good(q,first)
    time.sleep(.25)
    q.need(selected_good(q,q.snap(q.component))==route)
    provider_roots_seen(q)
    q.provider_absent()
    # Three fresh same routed button snapshots; no filename editing/no other root.
    r1,n1=q.await_node(q.component,lambda root:save_control(q,root,route))
    b=q.bounds(n1);sig=q.signature(r1,n1)
    r2=q.snap(q.component);n2=save_control(q,r2,route)
    q.need(q.bounds(n2)==b and q.signature(r2,n2)==sig)
    r3=q.snap(q.component);n3=save_control(q,r3,route)
    q.need(q.bounds(n3)==b and q.signature(r3,n3)==sig)
    q.need(q.external_owner(q.component)==old_picker and q.dead_picker)
    q.shell("input","tap",str((b[0]+b[2])//2),str((b[1]+b[3])//2))
    print("QA_RECOVERY_B2_OLD_PICKER_SAVE_SENT=PASS",flush=True)

def run_b2(q):
    q.owned()
    original=q.instrument("cn.levanll.inventory.qa.RecoveryExportActivityQaTest",
        "seedOwnedProcessPreflightAndRecordDigest",
        ("PROCESS_SEED_BODY","PREFLIGHT_ARGUMENT","PREFLIGHT_TARGET_ID","PREFLIGHT_TEST_ID",
         "PREFLIGHT_DB_ABSENT","PREFLIGHT_PREFS_ABSENT","PREFLIGHT_PICKER_PIN","FRESH_OWNED",
         "SEED_BEGIN","SEED_COMPLETE","PROCESS_BASELINE_DIGEST"),120)
    q.provider_absent()
    # Only initial launch before opening the old picker; never after the kill.
    q.need("Status: ok" in q.shell("am","start","-W","-n",q.MAIN).splitlines())
    old_main=q.wait_current(q.MAIN);old_pid=q.exact_main_pid()
    q.pinned_main=old_main;q.pinned_pid=old_pid
    q.external_owner(q.MAIN)
    open_review(q)
    old_picker=choose_location(q)
    q.need(old_picker[2]==old_main[2] and old_picker!=old_main and q.exact_main_pid()==old_pid)
    q.pinned_picker=old_picker
    q.external_owner(q.component)
    root=q.snap(q.component);drawer(q,root,False);filename(q,root)
    first=q.stopped_main(old_main,old_picker,old_pid)
    time.sleep(.3)
    q.need(q.stopped_main(old_main,old_picker,old_pid)==first)
    print("QA_RECOVERY_B2_OLD_STOPPED=EXACT_SAME_TASK;"+first,flush=True)
    installed_now(q)
    q.provider_absent()
    q.need(q.stopped_main(old_main,old_picker,old_pid)==first)
    q.need(q.external_owner(q.component)==old_picker and q.exact_main_pid()==old_pid)
    # SINGLE documented ordinary safe-background package kill, no force-stop,
    # no signal/PID kill, no retry/escalation, exact synthetic app/AVD only.
    q.shell("am","kill","--user","0",q.TARGET)
    print("QA_RECOVERY_B2_ONE_BACKGROUND_AM_KILL=REQUESTED",flush=True)
    deadline=time.monotonic()+15
    while True:
        q.need(time.monotonic()<deadline)
        q.owned()
        q.need(q.current(q.component)==old_picker)
        q.no_active_instrumentation()
        if q.target_absent(old_pid):
            q.need(time.monotonic()<deadline)
            break
        q.need(time.monotonic()<deadline)
        time.sleep(.3)
    q.dead_picker=True
    q.need(q.external_owner(q.component)==old_picker)
    print("QA_RECOVERY_B2_OLD_PROCESS_GONE_PICKER_SAME=PASS",flush=True)
    old_picker_save(q,old_picker)
    try:
        new_main=q.wait_current(q.MAIN,seconds=25)
    except q.Hold:
        try:
            q.need(q.current(q.component)==old_picker)
            print("QA_RECOVERY_B2_RETURN=PICKER_STILL_PRESENT",flush=True)
        except q.Hold:
            print("QA_RECOVERY_B2_RETURN=OTHER_OR_UNCONFIRMED",flush=True)
        raise
    q.need(new_main[2]==old_main[2])
    new_pid=q.exact_main_pid()
    q.need(new_pid[0]!=old_pid[0] and int(new_pid[1])>int(old_pid[1]) and new_pid[2]==old_pid[2])
    q.pinned_main=new_main;q.pinned_pid=new_pid;q.pinned_picker=None;q.dead_picker=False
    q.external_owner(q.MAIN)
    print("QA_RECOVERY_B2_REPLACEMENT_REAL_PICKER_RETURN=PASS",flush=True)
    root,_=q.await_node(q.MAIN,lambda r:inventory_selected(q,r))
    assert_no_stale_screen(q,root)
    provider_empty(q)
    # No stale write/verified receipt: fresh review explicitly reopens consent.
    open_review(q)
    provider_empty(q)
    print("QA_RECOVERY_B2_NEW_REVIEW_REQUIRES_CONSENT=PASS",flush=True)
    new_picker=choose_location(q)
    q.need(new_picker[2]==new_main[2] and new_picker!=old_picker and new_picker!=new_main and q.exact_main_pid()==new_pid)
    q.pinned_picker=new_picker
    q.external_owner(q.component)
    root=q.snap(q.component);drawer(q,root,False);filename(q,root)
    second=q.stopped_main(new_main,new_picker,new_pid)
    time.sleep(.3)
    q.need(q.stopped_main(new_main,new_picker,new_pid)==second)
    q.need(q.external_owner(q.component)==new_picker and q.exact_main_pid()==new_pid)
    q.shell("input","keyevent","KEYCODE_BACK")
    q.need(q.wait_current(q.MAIN)==new_main and q.exact_main_pid()==new_pid)
    q.external_owner(q.MAIN)
    q.scroll_find(q.MAIN,CANCELLED,tap=False)
    q.need(q.external_owner(q.MAIN)==new_main and q.exact_main_pid()==new_pid)
    provider_empty(q)
    print("QA_RECOVERY_B2_FRESH_PICKER_CANCEL=PASS",flush=True)
    # Only after proven real replacement and fresh Cancel; terminal read-only
    # instrumentation may restart the target, not part of process proof.
    final=q.instrument("cn.levanll.inventory.qa.RecoveryExportActivityQaTest",
        "verifyOwnedProcessPreflightDigestReadOnly",
        ("PROCESS_VERIFY_BODY","PROCESS_EXISTING_SYNTHETIC_ONLY","PROCESS_FINAL_DIGEST"),120)
    q.need(original==final)
    provider_empty(q)
    print("QA_RECOVERY_B2_TYPED_PREFS_PERSISTED_GRANTS_UNCHANGED=PASS",flush=True)
    print("QA_RECOVERY_PROCESS_B2=PASS; actual process replacement via real picker; stale destination empty; fresh consent cancel; internal callback delivery unclaimed",flush=True)
