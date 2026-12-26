"""Isolated B2 old-picker diagnostic only. One safe background am kill, at most one Show roots tap, never Save."""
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

def count_enum(items):
    return "ZERO" if not items else "ONE" if len(items)==1 else "MANY"

def bool_enum(value):
    return "YES" if value=="true" else "NO" if value=="false" else "UNKNOWN"

def resource_role(n):
    value=n.get("resource-id","")
    if not value:return "NONE"
    if value=="android:id/title":return "ANDROID_TITLE"
    for name in ROUTE_IDS:
        if resource_is(value,name):return name.upper()
    return "OTHER"

def visible_enum(q,n):
    try:
        q.bounds(n)
        return "IN_BOUNDS"
    except q.Hold:
        return "OUT_OR_UNKNOWN"

def node_profile(q,root,hits):
    count=count_enum(hits)
    if count!="ONE":return count+",NA,NA,NA,NA,NA,NA,NA"
    node=hits[0]
    klass=node.get("class","")
    class_names={"android.widget.ImageButton":"IMAGE_BUTTON",
                 "androidx.appcompat.widget.AppCompatImageButton":"IMAGE_BUTTON",
                 "android.widget.TextView":"TEXT",
                 "androidx.appcompat.widget.AppCompatTextView":"TEXT",
                 "android.widget.EditText":"EDIT_TEXT",
                 "androidx.appcompat.widget.AppCompatEditText":"EDIT_TEXT",
                 "android.widget.ListView":"LIST_VIEW","android.widget.Button":"BUTTON"}
    chain=q.lineage(root,node)
    # Fixed nearest known role; never emit raw resource IDs or UI text.
    anchor="NONE"
    click="NONE"
    for item in chain[:10]:
        if item.get("package")!=q.picker:
            anchor="FOREIGN_OR_UNKNOWN"
            break
        role=resource_role(item)
        if role in ("TOOLBAR","ROOTS_LIST","HORIZONTAL_BREADCRUMB","APP_BAR","ROOTS_TOOLBAR"):
            anchor=role
            break
    for index,item in enumerate(chain[:4]):
        if item.get("package")!=q.picker:
            click="FOREIGN_OR_UNKNOWN"
            break
        if item.get("clickable")=="true":
            click=("SELF" if index==0 else "ANCESTOR") if item.get("enabled")=="true" else "DISABLED"
            break
    return ",".join((count,class_names.get(klass,"OTHER"),bool_enum(node.get("enabled")),
                     visible_enum(q,node),click,resource_role(node),anchor,bool_enum(node.get("scrollable"))))

def diagnostic(q,root,point,old_picker):
    q.need(point in ("PRE_SHOW_1","PRE_SHOW_2","POST_SHOW_1","POST_SHOW_2"))
    q.need(q.external_owner(q.component)==old_picker and q.dead_picker)
    labels=(q.nodes(root,q.picker,"Show roots","content-desc"),
            q.nodes(root,q.picker,"Hide roots","content-desc"),
            q.nodes(root,q.picker,GOOD),q.nodes(root,q.picker,DENIED),
            q.nodes(root,q.picker,FILENAME))
    # Fixed known resources only, counts plus bounds/class/role/ancestry.
    profiles=tuple(node_profile(q,root,items) for items in labels)
    ids=("toolbar","roots_list","container_roots","drawer_roots","roots_toolbar")
    resources=tuple(node_profile(q,root,resource_nodes(q,root,name)) for name in ids)
    # Emit only after a renewed exact old-task/target-absence check.
    q.need(q.external_owner(q.component)==old_picker and q.dead_picker)
    print("QA_RECOVERY_B2_OLD_PICKER_OBSERVATION="+point+";EXACT;"+";".join(profiles+resources),flush=True)

def old_picker_diagnostic(q,old_picker):
    # At most one guarded Show roots tap, no root selection or Save.
    q.trace("B2_DIAG_PRE_SHOW_FIRST")
    r1=q.snap(q.component);diagnostic(q,r1,"PRE_SHOW_1",old_picker)
    q.trace("B2_DIAG_PRE_SHOW_SECOND")
    r2=q.snap(q.component);diagnostic(q,r2,"PRE_SHOW_2",old_picker)
    q.trace("B2_DIAG_SHOW_CONTROL_EXACT")
    n1=show_root_control(q,r1);n2=show_root_control(q,r2)
    b=q.bounds(n1);sig=q.signature(r1,n1)
    q.need(q.bounds(n2)==b and q.signature(r2,n2)==sig)
    q.need(q.external_owner(q.component)==old_picker and q.dead_picker)
    q.shell("input","tap",str((b[0]+b[2])//2),str((b[1]+b[3])//2))
    print("QA_RECOVERY_B2_ONE_SHOW_ROOTS_TAP=REQUESTED",flush=True)
    q.trace("B2_DIAG_POST_SHOW_FIRST")
    r3=q.snap(q.component);diagnostic(q,r3,"POST_SHOW_1",old_picker)
    time.sleep(.3)
    q.trace("B2_DIAG_POST_SHOW_SECOND")
    r4=q.snap(q.component);diagnostic(q,r4,"POST_SHOW_2",old_picker)
    q.trace("B2_DIAG_NO_DOCUMENT")
    q.need(q.external_owner(q.component)==old_picker and q.dead_picker)
    q.provider_absent()
    q.need(q.external_owner(q.component)==old_picker and q.dead_picker)
    print("QA_RECOVERY_B2_OLD_PICKER_DIAGNOSTIC=COMPLETE_NO_ROOT_NO_SAVE",flush=True)

def run_b2(q):
    q.owned()
    q.instrument("cn.levanll.inventory.qa.RecoveryExportActivityQaTest",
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
    old_picker_diagnostic(q,old_picker)
