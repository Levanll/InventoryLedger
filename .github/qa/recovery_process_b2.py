"""Isolated B2 V4 no-kill old-picker hierarchy diagnostic, no root or Save."""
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
    if value=="android:id/icon":return "ANDROID_ICON"
    if value=="android:id/summary":return "ANDROID_SUMMARY"
    for name in ("action_icon_area","action_icon","item_root"):
        if resource_is(value,name):return name.upper()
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
                 "android.widget.ListView":"LIST_VIEW","android.widget.Button":"BUTTON",
                 "com.android.documentsui.sidebar.RootItemView":"ROOT_ITEM_VIEW",
                 "android.widget.LinearLayout":"LINEAR_LAYOUT","android.widget.FrameLayout":"FRAME_LAYOUT"}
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

def exact_live_picker(q,old_picker,pid):
    q.owned()
    q.need(not q.dead_picker and q.external_owner(q.component)==old_picker and q.exact_main_pid()==pid)
    q.no_active_instrumentation()

def diagnostic(q,root,point,old_picker,pid):
    q.need(point in ("PRE_SHOW_1","PRE_SHOW_2","VERBOSE_1","VERBOSE_2","COMPRESSED_1","COMPRESSED_2"))
    exact_live_picker(q,old_picker,pid)
    labels=(q.nodes(root,q.picker,"Show roots","content-desc"),
            q.nodes(root,q.picker,"Hide roots","content-desc"),
            q.nodes(root,q.picker,GOOD),q.nodes(root,q.picker,DENIED),
            q.nodes(root,q.picker,FILENAME))
    profiles=tuple(node_profile(q,root,items) for items in labels)
    ids=("toolbar","roots_list","container_roots","drawer_roots","roots_toolbar")
    resources=tuple(node_profile(q,root,resource_nodes(q,root,name)) for name in ids)
    exact_live_picker(q,old_picker,pid)
    print("QA_RECOVERY_B2_V4_PICKER_OBSERVATION="+point+";EXACT;"+";".join(profiles+resources),flush=True)

def line_class(node):
    names={"android.widget.TextView":"TEXT","androidx.appcompat.widget.AppCompatTextView":"TEXT",
           "android.widget.LinearLayout":"LINEAR_LAYOUT","android.widget.FrameLayout":"FRAME_LAYOUT",
           "android.widget.RelativeLayout":"RELATIVE_LAYOUT","android.widget.ListView":"LIST_VIEW",
           "android.view.ViewGroup":"VIEW_GROUP","android.view.View":"VIEW",
           "com.android.documentsui.sidebar.RootItemView":"ROOT_ITEM_VIEW"}
    return names.get(node.get("class",""),"OTHER")

def lineage_profile(q,root,label,roots):
    # Exact known label only, bounded path through the exact roots_list.
    chain=q.lineage(root,label)
    if roots not in chain or chain.index(roots)>=10:
        return "UNBOUND_OR_OVER_LIMIT",None
    sub=chain[:chain.index(roots)+1]
    if any(n.get("package")!=q.picker for n in sub):
        return "FOREIGN_OR_UNKNOWN",None
    lb=q.bounds(label)
    parts=[]
    for i,node in enumerate(sub):
        inside="NO_OR_UNKNOWN"
        try:
            if q.contains(q.bounds(node),lb):inside="YES"
        except q.Hold:
            pass
        direct="YES" if i==len(sub)-2 else "NO"
        parts.append(",".join((line_class(node),resource_role(node),bool_enum(node.get("enabled")),
                               bool_enum(node.get("clickable")),visible_enum(q,node),inside,direct)))
    # Report actionability only as candidate; no row actions in this fixture.
    row=sub[-2] if len(sub)>=2 else None
    if row is None or row is label or line_class(row) not in ("ROOT_ITEM_VIEW","LINEAR_LAYOUT"):
        return ":".join(parts),None
    if row.get("enabled")!="true" or row.get("clickable")!="true":
        return ":".join(parts),None
    # No skipping a disabled/unknown/clickable descendant to another owner.
    if any(n.get("enabled")!="true" or n.get("clickable")!="false" for n in sub[:-2]):
        return ":".join(parts),None
    rb=q.bounds(row);listb=q.bounds(roots)
    if not(q.contains(rb,lb) and q.contains(listb,rb) and 0<rb[3]-rb[1]<q.H//2):
        return ":".join(parts),None
    return ":".join(parts),(row,rb,q.signature(root,row))

def row_diagnostic(q,root,point,old_picker,pid):
    exact_live_picker(q,old_picker,pid)
    candidates=[]
    # A known structural OPEN profile is required; no alternate roots.
    structure=True
    try:
        drawer(q,root,True);filename(q,root)
    except q.Hold:
        structure=False
    try:
        roots=visible_unique_resource(q,root,"roots_list")
        q.need(roots.get("class")=="android.widget.ListView" and roots.get("enabled")=="true")
    except q.Hold:
        exact_live_picker(q,old_picker,pid)
        print("QA_RECOVERY_B2_V4_ROW_STRUCTURE="+point+";ROOTS_LIST_UNCONFIRMED",flush=True)
        return None
    exact_live_picker(q,old_picker,pid)
    print("QA_RECOVERY_B2_V4_ROW_STRUCTURE="+point+";"+("EXACT_OPEN" if structure else "OPEN_PROFILE_UNCONFIRMED"),flush=True)
    for key,label in (("GOOD",GOOD),("DENIED",DENIED)):
        labels=q.nodes(root,q.picker,label)
        if len(labels)!=1:
            profile=count_enum(labels);candidate=None
        elif labels[0].get("resource-id")!="android:id/title" or line_class(labels[0])!="TEXT":
            profile="KNOWN_TITLE_UNCONFIRMED";candidate=None
        else:
            try:
                profile,candidate=lineage_profile(q,root,labels[0],roots)
            except q.Hold:
                profile="BOUNDS_OR_PATH_UNCONFIRMED";candidate=None
        exact_live_picker(q,old_picker,pid)
        print("QA_RECOVERY_B2_V4_ROW_LINEAGE="+point+";"+key+";"+profile,flush=True)
        candidates.append(candidate)
    a,b=candidates
    if not structure or a is None or b is None or a[0] is b[0]:
        return None
    x,y=a[1],b[1]
    if not(x[2]<=y[0] or y[2]<=x[0] or x[3]<=y[1] or y[3]<=x[1]):
        return None
    return (a[1],a[2],b[1],b[2])

def old_picker_diagnostic(q,old_picker,pid,main_rec,bucket):
    q.trace("B2_V4_PRE_SHOW_FIRST")
    r1=q.snap(q.component);diagnostic(q,r1,"PRE_SHOW_1",old_picker,pid)
    q.trace("B2_V4_PRE_SHOW_SECOND")
    r2=q.snap(q.component);diagnostic(q,r2,"PRE_SHOW_2",old_picker,pid)
    q.trace("B2_V4_SHOW_CONTROL_EXACT")
    n1=show_root_control(q,r1);n2=show_root_control(q,r2)
    b=q.bounds(n1);sig=q.signature(r1,n1)
    q.need(q.bounds(n2)==b and q.signature(r2,n2)==sig)
    q.need(q.stopped_main(main_rec,old_picker,pid)==bucket)
    exact_live_picker(q,old_picker,pid)
    q.shell("input","tap",str((b[0]+b[2])//2),str((b[1]+b[3])//2))
    print("QA_RECOVERY_B2_V4_ONE_SHOW_ROOTS_TAP=REQUESTED",flush=True)
    results=[]
    # Same task/PID; two fixed verbose and two explicit compressed snapshots.
    # Exact supported Android14 DumpCommand --compressed option; no fallback.
    for point,compressed in (("VERBOSE_1",False),("VERBOSE_2",False),
                             ("COMPRESSED_1",True),("COMPRESSED_2",True)):
        q.trace("B2_V4_"+point)
        exact_live_picker(q,old_picker,pid)
        root=q.snap(q.component,compressed=compressed)
        diagnostic(q,root,point,old_picker,pid)
        results.append(row_diagnostic(q,root,point,old_picker,pid))
        time.sleep(.3)
    q.trace("B2_V4_NO_DOCUMENT")
    q.need(q.stopped_main(main_rec,old_picker,pid)==bucket)
    exact_live_picker(q,old_picker,pid)
    q.provider_absent()
    exact_live_picker(q,old_picker,pid)
    verbose=results[0] is not None and results[0]==results[1]
    compressed=results[2] is not None and results[2]==results[3]
    print("QA_RECOVERY_B2_V4_ROW_PROFILE=VERBOSE_"+("CANDIDATE" if verbose else "UNCONFIRMED")+
          ";COMPRESSED_"+("CANDIDATE" if compressed else "UNCONFIRMED"),flush=True)
    q.need(verbose or compressed)
    print("QA_RECOVERY_B2_V4_NO_KILL_DIAGNOSTIC=COMPLETE_NO_ROOT_NO_SAVE",flush=True)

def run_b2(q):
    q.owned()
    q.instrument("cn.levanll.inventory.qa.RecoveryExportActivityQaTest",
        "seedOwnedProcessPreflightAndRecordDigest",
        ("PROCESS_SEED_BODY","PREFLIGHT_ARGUMENT","PREFLIGHT_TARGET_ID","PREFLIGHT_TEST_ID",
         "PREFLIGHT_DB_ABSENT","PREFLIGHT_PREFS_ABSENT","PREFLIGHT_PICKER_PIN","FRESH_OWNED",
         "SEED_BEGIN","SEED_COMPLETE","PROCESS_BASELINE_DIGEST"),120)
    q.provider_absent()
    # Only initial launch before opening the old picker; no process mutation.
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
    installed_now(q)
    q.provider_absent()
    q.need(q.stopped_main(old_main,old_picker,old_pid)==first)
    q.need(q.external_owner(q.component)==old_picker and q.exact_main_pid()==old_pid)
    print("QA_RECOVERY_B2_V4_LIVE_STOPPED=EXACT_SAME_TASK;"+first,flush=True)
    old_picker_diagnostic(q,old_picker,old_pid,old_main,first)
