"""Isolated self-target controller witness, no target process mutation or document action."""
import hashlib
import pathlib
import os
import selectors
import subprocess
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
           (q.TEST,"app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"),
           (CONTROLLER,"qaController/build/outputs/apk/debug/qaController-debug.apk"))
    for pkg,rel in paths:
        if pkg==CONTROLLER:controller_uid(q)
        else:q.uid(pkg)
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

CONTROLLER="cn.levanll.qa.recoverycontroller"
CONTROLLER_CLASS=CONTROLLER+".ControllerInstrumentation"
CONTROLLER_RUNNER=CONTROLLER+"/"+CONTROLLER_CLASS
CONTROLLER_SHORT=CONTROLLER+"/.ControllerInstrumentation"

def controller_uid(q):
    line=q.shell("pm","list","packages","-U",CONTROLLER)
    m=re.fullmatch(r"package:"+re.escape(CONTROLLER)+r" uid:(1[0-9]{4})",line)
    q.need(m is not None and q.shell("run-as",CONTROLLER,"id","-u")==m[1])
    return m[1]

def distinct_registration(q):
    q.owned()
    entries=((q.TARGET,q.uid(q.TARGET)),(q.TEST,q.uid(q.TEST)),(CONTROLLER,controller_uid(q)))
    q.need(len({uid for _,uid in entries})==3)
    for package,uid in entries:
        q.need(q.shell("pm","list","packages","-U","--user","0","--uid",uid)==
               "package:"+package+" uid:"+uid)
    listing=q.shell("pm","list","instrumentation").splitlines()
    relevant=[x for x in listing if any(package in x for package,_ in entries)]
    q.need(sorted(relevant)==sorted(("instrumentation:"+q.runner+" (target="+q.TARGET+")",
                                   "instrumentation:"+CONTROLLER_SHORT+" (target="+CONTROLLER+")")))
    q.need(q.shell("pm","list","instrumentation",q.TEST)=="")
    print("QA_RECOVERY_CONTROLLER_DISTINCT_UID_SELF_REGISTRATION=PASS",flush=True)
    return entries[-1][1]

def accessibility_disabled(q):
    # Never toggle services or settings; this fresh AVD must have none.
    q.need(q.shell("settings","get","secure","accessibility_enabled")=="0" and
           q.shell("settings","get","secure","enabled_accessibility_services") in ("null",""))

def controller_process(q,uid):
    pid=q.shell("pidof",CONTROLLER)
    q.need(re.fullmatch("[1-9][0-9]{0,8}",pid) is not None)
    listing=q.shell("ps","-A","-o","PID,NAME").splitlines()
    q.need(bool(listing) and listing[0].split()==["PID","NAME"])
    hits=[]
    for line in listing[1:]:
        fields=line.split(None,1)
        q.need(len(fields)==2 and re.fullmatch("[1-9][0-9]{0,8}",fields[0]) is not None)
        if fields[1]==CONTROLLER or fields[1].startswith(CONTROLLER+":"):
            q.need(fields[1]==CONTROLLER);hits.append(fields[0])
    q.need(hits==[pid] and controller_uid(q)==uid)
    cmd=q.raw(q.base+["exec-out","run-as",CONTROLLER,"cat","/proc/"+pid+"/cmdline"],4096)
    prefix=CONTROLLER.encode("ascii");suffix=cmd[len(prefix):] if cmd.startswith(prefix) else b""
    q.need(bool(suffix) and suffix==b"\0"*len(suffix))
    status=q.shell("run-as",CONTROLLER,"cat","/proc/"+pid+"/status")
    q.need(re.findall(r"(?m)^Uid:\s+(\d+)\s+(\d+)\s+(\d+)\s+(\d+)\s*$",status)==[(uid,uid,uid,uid)])
    st=q.shell("run-as",CONTROLLER,"cat","/proc/"+pid+"/stat")
    q.need(st.startswith(pid+" (") and ")" in st)
    fields=st.rsplit(")",1)[1].split()
    q.need(len(fields)>19 and re.fullmatch("[0-9]+",fields[19]) is not None)
    return pid,fields[19],uid

def active_controller(q,uid):
    q.trace("CONTROLLER_ACTIVE_OWNER")
    dump=q.shell("dumpsys","activity","instrumentation")
    q.need(q.TARGET not in dump and q.runner not in dump and q.TEST not in dump)
    # Android14 ActiveInstrumentation.dump fixed mClass/target processes fields;
    # no generic component matching, no extra instrumentation.
    q.need(len(re.findall(r"(?m)^\s*Active instrumentation:\s*$",dump))==1)
    q.need(len(re.findall(r"(?m)^\s*Instrumentation #[0-9]+: ",dump))==1)
    classes=re.findall(r"(?m)^\s*mClass=([^\n]+)$",dump)
    q.need(classes==["ComponentInfo{"+CONTROLLER_RUNNER+"} mFinished=false"])
    targets=re.findall(r"(?m)^\s*mTargetProcesses=([^\n]+)$",dump)
    q.need(targets==["["+CONTROLLER+"]"])
    info=re.findall(r"(?m)^\s*mTargetInfo=([^\n]+)$",dump)
    q.need(len(info)==1 and re.fullmatch(r"ApplicationInfo\{[0-9a-f]+ "+re.escape(CONTROLLER)+r"\}",info[0]) is not None)
    identity=controller_process(q,uid)
    runs=re.findall(r"(?m)^\s*#[0-9]+: ProcessRecord\{([^\n]+)\}$",dump)
    q.need(len(runs)==1 and re.fullmatch(r"[0-9a-f]+ "+re.escape(identity[0])+":"+
                re.escape(CONTROLLER)+r"/u0a"+str(int(uid)-10000),runs[0]) is not None)
    return identity

def controller_absent(q):
    q.owned()
    active=q.shell("dumpsys","activity","instrumentation")
    q.need(CONTROLLER not in active and q.TARGET not in active and q.runner not in active)
    rows=q.shell("ps","-A","-o","PID,NAME").splitlines()
    q.need(bool(rows) and rows[0].split()==["PID","NAME"])
    for row in rows[1:]:
        fields=row.split(None,1)
        q.need(len(fields)==2 and re.fullmatch("[1-9][0-9]{0,8}",fields[0]) is not None and
               fields[1]!=CONTROLLER and not fields[1].startswith(CONTROLLER+":"))
    p=subprocess.run(q.base+["shell","pidof",CONTROLLER],stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=5)
    q.need(p.returncode==1 and not p.stdout and not p.stderr)

def same_live(q,old_picker,pid,main_rec,bucket):
    q.owned()
    q.need(not q.dead_picker and q.external_owner(q.component)==old_picker and q.exact_main_pid()==pid)
    q.need(q.stopped_main(main_rec,old_picker,pid)==bucket)
    q.no_active_instrumentation()

def one_show(q,old_picker,pid,main_rec,bucket):
    same_live(q,old_picker,pid,main_rec,bucket)
    first=q.snap(q.component);n1=show_root_control(q,first)
    second=q.snap(q.component);n2=show_root_control(q,second)
    b=q.bounds(n1);sig=q.signature(first,n1)
    q.need(q.bounds(n2)==b and q.signature(second,n2)==sig)
    same_live(q,old_picker,pid,main_rec,bucket)
    q.shell("input","tap",str((b[0]+b[2])//2),str((b[1]+b[3])//2))
    print("QA_RECOVERY_CONTROLLER_ONE_SHOW_ROOTS_TAP=REQUESTED",flush=True)
    for _ in range(2):
        same_live(q,old_picker,pid,main_rec,bucket)
        observed=q.snap(q.component)
        drawer(q,observed,True);filename(q,observed)
        q.need(len(q.nodes(observed,q.picker,GOOD))==1 and len(q.nodes(observed,q.picker,DENIED))==1)
    print("QA_RECOVERY_CONTROLLER_OPEN_PICKER_EXACT=PASS",flush=True)

def read_only_controller(q,old_picker,pid,main_rec,bucket,uid):
    same_live(q,old_picker,pid,main_rec,bucket)
    controller_absent(q);accessibility_disabled(q)
    # Sole self-target runner. No class override, launch flag, shell adoption,
    # target runner or process-control command.
    command=q.base+["shell","am","instrument","-w","-r","--user","0",
                    "-e","expectedPickerPackage",q.picker,CONTROLLER_RUNNER]
    proc=subprocess.Popen(command,stdout=subprocess.PIPE,stderr=subprocess.STDOUT)
    selector=selectors.DefaultSelector()
    q.need(proc.stdout is not None)
    selector.register(proc.stdout,selectors.EVENT_READ)
    pending=b"";total=0;deadline=time.monotonic()+55
    waiting=None;markers=[];terminal=False;code=False;identity=None
    last_status_time=0.0;next_check=0.0
    def check_active():
        first=active_controller(q,uid)
        same_live(q,old_picker,pid,main_rec,bucket)
        second=active_controller(q,uid)
        q.need(first==second and (identity is None or identity==first) and proc.poll() is None)
        return first
    def handle(line):
        nonlocal waiting,terminal,code,identity,last_status_time,next_check
        line=line.decode("utf-8","strict").rstrip("\r")
        if not line:return
        if line.startswith("INSTRUMENTATION_STATUS: qa_controller="):
            q.need(waiting is None and not terminal and not code)
            value=line.removeprefix("INSTRUMENTATION_STATUS: qa_controller=")
            if not markers:
                q.need(value=="READY")
            else:
                q.need(len(markers)<3 and re.fullmatch(
                    r"OBS"+str(len(markers))+r";(?:ROOT_ITEM_VIEW|LINEAR_LAYOUT);[1-3];(?:ROOT_ITEM_VIEW|LINEAR_LAYOUT);[1-3]",
                    value) is not None)
                if len(markers)==2:q.need(value[4:]==markers[1][4:])
            waiting=value
        elif line=="INSTRUMENTATION_STATUS_CODE: 2":
            q.need(waiting is not None and not terminal and proc.poll() is None)
            # Controller sleeps after every status, so independently verify
            # sole active owner and old target before/after actual observations.
            identity=check_active()
            last_status_time=time.monotonic();next_check=last_status_time+1.0
            markers.append(waiting)
            print("QA_RECOVERY_CONTROLLER_ACTIVE_WITNESS="+waiting,flush=True)
            waiting=None
        elif line=="INSTRUMENTATION_RESULT: qa_controller_terminal=READ_ONLY_WITNESS":
            q.need(waiting is None and len(markers)==3 and not terminal and not code)
            terminal=True
        elif line=="INSTRUMENTATION_CODE: -1":
            q.need(terminal and not code);code=True
        else:
            raise q.Hold()
    try:
        while True:
            q.need(time.monotonic()<deadline)
            ready=selector.select(timeout=.25)
            if not ready:
                q.need(proc.poll() is None)
                now=time.monotonic()
                # Additional bounded checkpoints while the controller is
                # sleeping between known markers; never turn absence into a retry.
                if markers and not terminal and now>=next_check and now-last_status_time<3.0:
                    q.need(check_active()==identity)
                    next_check=time.monotonic()+1.0
                continue
            data=os.read(proc.stdout.fileno(),4096)
            if not data:break
            total+=len(data);q.need(total<=65536)
            pending+=data
            while b"\n" in pending:
                line,pending=pending.split(b"\n",1)
                handle(line)
        q.need(not pending and terminal and code and len(markers)==3 and identity is not None and proc.wait(timeout=3)==0)
    finally:
        selector.close()
        if proc.poll() is None:
            # Only the exact host adb client owned by this function; no Android
            # process kill/force-stop/retry. Host emulator cleanup is separate.
            proc.terminate()
            try:proc.wait(timeout=3)
            except subprocess.TimeoutExpired:
                raise q.Hold() from None
    # Normal self-runner completion must leave no controller/target instrumentation.
    same_live(q,old_picker,pid,main_rec,bucket)
    controller_absent(q);accessibility_disabled(q)
    print("QA_RECOVERY_CONTROLLER_SELF_RUNNER_TERMINAL=READ_ONLY_WITNESS",flush=True)

def run_b2(q):
    q.owned()
    uid=distinct_registration(q);controller_absent(q);accessibility_disabled(q)
    installed_now(q)
    q.instrument("cn.levanll.inventory.qa.RecoveryExportActivityQaTest",
        "seedOwnedProcessPreflightAndRecordDigest",
        ("PROCESS_SEED_BODY","PREFLIGHT_ARGUMENT","PREFLIGHT_TARGET_ID","PREFLIGHT_TEST_ID",
         "PREFLIGHT_DB_ABSENT","PREFLIGHT_PREFS_ABSENT","PREFLIGHT_PICKER_PIN","FRESH_OWNED",
         "SEED_BEGIN","SEED_COMPLETE","PROCESS_BASELINE_DIGEST"),120)
    q.provider_absent()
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
    bucket=q.stopped_main(old_main,old_picker,old_pid)
    time.sleep(.3)
    q.need(q.stopped_main(old_main,old_picker,old_pid)==bucket)
    installed_now(q);q.provider_absent()
    same_live(q,old_picker,old_pid,old_main,bucket)
    print("QA_RECOVERY_CONTROLLER_ORIGINAL_LIVE_STOPPED=EXACT_SAME_TASK;"+bucket,flush=True)
    one_show(q,old_picker,old_pid,old_main,bucket)
    read_only_controller(q,old_picker,old_pid,old_main,bucket,uid)
    q.need(distinct_registration(q)==uid)
    installed_now(q);q.provider_absent()
    same_live(q,old_picker,old_pid,old_main,bucket)
    controller_absent(q);accessibility_disabled(q)
    print("QA_RECOVERY_CONTROLLER_NO_KILL_ROW_WITNESS=PASS_NO_ROOT_NO_SAVE",flush=True)
