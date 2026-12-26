"""Pure strict Android14 global active instrumentation process-dump parser."""
import re

class Hold(Exception):
    pass

def need(ok):
    if not ok:raise Hold()

TARGET="cn.levanll.inventory.next"
TEST=TARGET+".test"
runner=TEST+"/androidx.test.runner.AndroidJUnitRunner"

CONTROLLER_PACKAGE="cn.levanll.qa.recoverycontroller"
CONTROLLER_FULL=CONTROLLER_PACKAGE+"/"+CONTROLLER_PACKAGE+".ControllerInstrumentation"

def active_section(dump,report):
    # Android14 exact unfiltered processes dump: ProcessList.dumpProcessesLSP
    # prints global active instrumentation before "  OOM levels:"; AMS
    # dumpActiveInstruments prints header only if an active record exists.
    # The global first/ordered known anchors and terminal AMS line prove the
    # active section was traversed, not an unsupported subcommand/error.
    need(0<len(dump.encode("utf-8"))<=2*1024*1024 and "\0" not in dump)
    need(not re.search(r"(?i)DUMP TIMEOUT|DUMP TRUNCATED|Bad activity command|No activities match",dump))
    lines=dump.splitlines()
    header="ACTIVITY MANAGER RUNNING PROCESSES (dumpsys activity processes)"
    need(bool(lines) and lines[0]==header and lines.count(header)==1)
    report("CONTROLLER_DUMP_HEADER_EXACT")
    anchors=("  All known processes:","  OOM levels:","  UID states:")
    indices=[]
    for anchor in anchors:
        need(lines.count(anchor)==1);indices.append(lines.index(anchor))
    need(0<indices[0]<indices[1]<indices[2]<len(lines)-1)
    need(re.fullmatch(r"  mForceBackgroundCheck=(?:true|false)",lines[-1]) is not None)
    need(sum(bool(re.match(r"^\s*mForceBackgroundCheck=",x)) for x in lines)==1)
    report("CONTROLLER_DUMP_COMPLETE_ANCHORS")
    # Reject malformed or out-of-section suspicious headings and record
    # prefixes; target process strings elsewhere are ordinary process data.
    headings=[i for i,x in enumerate(lines) if re.match(r"^\s*Active instrumentation",x)]
    records=[i for i,x in enumerate(lines) if re.match(r"^\s*Instrumentation\b",x)]
    if not headings:
        need(not records)
        report("CONTROLLER_DUMP_COMPLETE_ABSENCE")
        return []
    need(len(headings)==1 and lines[headings[0]]=="  Active instrumentation:" and
         indices[0]<headings[0]<indices[1])
    start=headings[0]
    need(len(records)==1 and records[0]==start+1)
    section=lines[start+1:indices[1]]
    while section and not section[-1]:section.pop()
    need(bool(section) and not any(not x for x in section))
    report("CONTROLLER_DUMP_ONE_ACTIVE_SECTION")
    return section

def controller_fields(section,report,expected_picker):
    # Exact ActiveInstrumentation.toString & dump fields from Android14.
    need(expected_picker in ("com.android.documentsui","com.google.android.documentsui"))
    need(bool(section) and len(section)<=256)
    name=re.escape(CONTROLLER_FULL)
    need(re.fullmatch(r"    Instrumentation #[0-9]+: ActiveInstrumentation\{[0-9a-f]+ \{"+name+r"\} 1 procs\}",section[0]) is not None)
    report("CONTROLLER_RECORD_HEADER_EXACT")
    # Direct fields have exact six-space prefixes; nested ApplicationInfo
    # fields are deeper. Reject malformed duplicate prefixes even if a valid
    # matching line also exists. The two permission flags lines have no prefix.
    direct=[]
    for i,x in enumerate(section[1:],1):
        if x.startswith("      ") and not x.startswith("       "):direct.append((i,x))
        elif x.startswith("        "):continue
        elif re.fullmatch(r"mHasBackground(?:ActivityStartsPermission|ForegroundServiceStartsPermission)=(?:true|false)",x):
            direct.append((i,x))
        else:raise Hold()
    need(len(direct)==9)
    expected=("mClass=","mRunningProcesses:","mTargetProcesses=","mTargetInfo=","mWatcher=",
              "mUiAutomationConnection=","mHasBackgroundActivityStartsPermission=",
              "mHasBackgroundForegroundServiceStartsPermission=","mArguments=")
    for (i,line),prefix in zip(direct,expected):
        need(line.lstrip().startswith(prefix))
    need(direct[0]==(1,"      mClass=ComponentInfo{"+CONTROLLER_FULL+"} mFinished=false"))
    need(direct[1]==(2,"      mRunningProcesses:"))
    need(direct[2]==(4,"      mTargetProcesses=["+CONTROLLER_PACKAGE+"]"))
    need(direct[3][0]==5 and re.fullmatch(r"      mTargetInfo=ApplicationInfo\{[0-9a-f]+ "+re.escape(CONTROLLER_PACKAGE)+r"\}",direct[3][1]) is not None)
    proc=re.fullmatch(r"        #0: ProcessRecord\{[0-9a-f]+ ([1-9][0-9]{0,8}):"+
                      re.escape(CONTROLLER_PACKAGE)+r"/u0a([0-9]{1,4})\}",section[3])
    need(proc is not None and 10000<=10000+int(proc[2])<=19999)
    # ApplicationInfo nested body may vary; it must remain beneath targetInfo
    # and cannot masquerade as direct fields, running process, or other record.
    for line in section[6:direct[4][0]]:
        need(line.startswith("        ") and not re.match(r"^\s*(?:#|mClass=|mRunningProcesses:|mTargetProcesses=|mTargetInfo=|mWatcher=|mUiAutomationConnection=|mArguments=|mHasBackgroundActivityStartsPermission=|mHasBackgroundForegroundServiceStartsPermission=|Instrumentation\s*#|Active instrumentation)",line))
    need(direct[4][0]+1==direct[5][0] and direct[5][0]+1==direct[6][0] and
         direct[6][0]+1==direct[7][0] and direct[7][0]+1==direct[8][0]==len(section)-1)
    need(re.fullmatch(r"      mWatcher=\S+",direct[4][1]) is not None)
    need(re.fullmatch(r"      mUiAutomationConnection=\S+",direct[5][1]) is not None)
    # Both unindented flags are exact source lines; the generic direct-field
    # collection above must never admit six-space variants or invalid values.
    need(re.fullmatch(r"mHasBackgroundActivityStartsPermission=(?:true|false)",direct[6][1]) is not None)
    need(re.fullmatch(r"mHasBackgroundForegroundServiceStartsPermission=(?:true|false)",direct[7][1]) is not None)
    # Bundle.toString() on decoded single-key ArrayMap has exactly this
    # representation. Parcelled/empty/extra/wrong arguments are unconfirmed.
    need(direct[8][1]=="      mArguments=Bundle[{expectedPickerPackage="+expected_picker+"}]")
    need(not any(TARGET in x or TEST in x or runner in x for x in section))
    report("CONTROLLER_RECORD_FIELDS_EXACT")
    return proc[1],str(10000+int(proc[2]))

def active_instrumentation_oracle():
    # Pure synthetic parser checks, no shell/device.
    quiet=lambda stage:None
    prefix=["ACTIVITY MANAGER RUNNING PROCESSES (dumpsys activity processes)",
            "  All known processes:","    process="+TARGET]
    suffix=["  OOM levels:","  UID states:","  mForceBackgroundCheck=false"]
    rec=["  Active instrumentation:",
         "    Instrumentation #0: ActiveInstrumentation{abc {"+CONTROLLER_FULL+"} 1 procs}",
         "      mClass=ComponentInfo{"+CONTROLLER_FULL+"} mFinished=false",
         "      mRunningProcesses:",
         "        #0: ProcessRecord{abc 123:"+CONTROLLER_PACKAGE+"/u0a45}",
         "      mTargetProcesses=["+CONTROLLER_PACKAGE+"]",
         "      mTargetInfo=ApplicationInfo{abc "+CONTROLLER_PACKAGE+"}",
         "        packageName="+CONTROLLER_PACKAGE,
         "      mWatcher=android.os.BinderProxy@abc",
         "      mUiAutomationConnection=android.os.BinderProxy@abc",
         "mHasBackgroundActivityStartsPermission=true",
         "mHasBackgroundForegroundServiceStartsPermission=true",
         "      mArguments=Bundle[{expectedPickerPackage=com.android.documentsui}]"]
    make=lambda middle:"\n".join(prefix+middle+[""]+suffix)
    need(active_section(make([]),quiet)==[])
    complete=make(rec)
    need(controller_fields(active_section(complete,quiet),quiet,"com.android.documentsui")==("123","10045"))
    google=complete.replace("expectedPickerPackage=com.android.documentsui","expectedPickerPackage=com.google.android.documentsui").replace("mHasBackgroundActivityStartsPermission=true","mHasBackgroundActivityStartsPermission=false").replace("mHasBackgroundForegroundServiceStartsPermission=true","mHasBackgroundForegroundServiceStartsPermission=false")
    need(controller_fields(active_section(google,quiet),quiet,"com.google.android.documentsui")==("123","10045"))
    invalid=[
        "Bad activity command, or no activities match: instrumentation",
        complete.replace(prefix[0],"ACTIVITY MANAGER UNKNOWN"),
        complete.replace(suffix[0],"  UNKNOWN:"),
        complete.replace(suffix[1],"  UNKNOWN:"),
        complete.replace(suffix[2],""),
        complete.replace(suffix[2],suffix[2]+"\n"+suffix[2]),
        complete.replace(prefix[1],prefix[1]+"\n"+prefix[1]),
        complete.replace("  Active instrumentation:"," Active instrumentation:"),
        complete.replace("  Active instrumentation:","  Active instrumentation: malformed"),
        make(rec+rec),
        make(rec[:1]+rec[1:]+rec[1:]),
        make(rec[1:]),
        make(rec[:1]),
        complete.replace("1 procs","2 procs"),
        complete.replace("mFinished=false","mFinished=true"),
        complete.replace("mTargetProcesses=["+CONTROLLER_PACKAGE+"]","mTargetProcesses=["+TARGET+"]"),
        complete.replace("mTargetProcesses=["+CONTROLLER_PACKAGE+"]","mTargetProcesses=["+CONTROLLER_PACKAGE+","+TARGET+"]"),
        complete.replace("mTargetInfo=ApplicationInfo{abc "+CONTROLLER_PACKAGE+"}","mTargetInfo=ApplicationInfo{abc "+TARGET+"}"),
        complete.replace("u0a45","u10a45"),
        complete.replace("123:","0:"),
        complete.replace("        #0:","        #1:"),
        complete.replace("      mArguments=","      mArguments=bad\n      mArguments="),
        complete.replace("      mClass=","      mClass=bad\n      mClass="),
        complete.replace("        packageName=","        mClass=bad\n        packageName="),
        complete.replace("        packageName=","        #1: fake\n        packageName="),
        complete.replace("      mWatcher=","      mUnexpected=foo\n      mWatcher="),
        complete.replace("      mWatcher=android.os.BinderProxy@abc\n",""),
        complete.replace("mHasBackgroundActivityStartsPermission=true","mHasBackgroundActivityStartsPermission=unknown"),
        complete.replace("      mArguments=","       mArguments="),
        complete.replace("      mArguments=Bundle[{expectedPickerPackage=com.android.documentsui}]","      mArguments=Bundle[{target="+TARGET+"}]"),
        complete.replace("  UID states:","  UID states:\n  Active instrumentation:"),
        make([]).replace(prefix[2],prefix[2]+"\n    Instrumentation #broken"),
        make([]).replace(prefix[2],prefix[2]+"\n  Active instrumentation?"),
        complete.replace("mForceBackgroundCheck=false","mForceBackgroundCheck=unknown"),
        complete.replace("mHasBackgroundActivityStartsPermission=true\n",""),
        complete.replace("mHasBackgroundForegroundServiceStartsPermission=true\n",""),
        complete.replace("mHasBackgroundActivityStartsPermission=true\n","mHasBackgroundActivityStartsPermission=true\nmHasBackgroundActivityStartsPermission=true\n"),
        complete.replace("mHasBackgroundForegroundServiceStartsPermission=true\n","mHasBackgroundForegroundServiceStartsPermission=true\nmHasBackgroundForegroundServiceStartsPermission=true\n"),
        complete.replace("mHasBackgroundForegroundServiceStartsPermission=true","mHasBackgroundForegroundServiceStartsPermission=unknown"),
        complete.replace("mHasBackgroundActivityStartsPermission=true","      mHasBackgroundActivityStartsPermission=true"),
        complete.replace("mHasBackgroundActivityStartsPermission=true","      mHasBackgroundActivityStartsPermission=invalid"),
        complete.replace("mHasBackgroundForegroundServiceStartsPermission=true","      mHasBackgroundForegroundServiceStartsPermission=true"),
        complete.replace("mHasBackgroundForegroundServiceStartsPermission=true","      mHasBackgroundForegroundServiceStartsPermission=invalid"),
        complete.replace("mHasBackgroundActivityStartsPermission=true","mHasBackgroundActivityStartsPermission=true "),
        complete.replace("mHasBackgroundForegroundServiceStartsPermission=true","mHasBackgroundForegroundServiceStartsPermission=true "),
        complete.replace("mHasBackgroundForegroundServiceStartsPermission=true","mHasBackgroundForegroundServicesStartsPermission=true"),
        complete.replace("mHasBackgroundActivityStartsPermission=true\nmHasBackgroundForegroundServiceStartsPermission=true","mHasBackgroundActivityStartsPermission=true mHasBackgroundForegroundServiceStartsPermission=true"),
        complete.replace("mHasBackgroundActivityStartsPermission=true\nmHasBackgroundForegroundServiceStartsPermission=true","mHasBackgroundForegroundServiceStartsPermission=true\nmHasBackgroundActivityStartsPermission=true"),
        complete.replace("        packageName=","        mHasBackgroundForegroundServiceStartsPermission=false\n        packageName="),
        make([]).replace(prefix[2],prefix[2]+"\n    Instrumentation#0: malformed"),
        make([]).replace(prefix[2],prefix[2]+"\n    Instrumentation"),
        make([]).replace(prefix[2],prefix[2]+"\n    Instrumentation : malformed"),
        make([]).replace(prefix[2],prefix[2]+"\n    Instrumentation broken"),
        make([]).replace(prefix[2],prefix[2]+"\n*** SERVICE activity DUMP TIMEOUT ***"),
        make([]).replace(prefix[2],prefix[2]+"\nDUMP TRUNCATED"),
        complete.replace(prefix[2],prefix[2]+"\nBad activity command, or no activities match: instrumentation"),
        complete.replace("Bundle[{expectedPickerPackage=com.android.documentsui}]","Bundle[mParcelledData.dataSize=100]"),
        complete.replace("Bundle[{expectedPickerPackage=com.android.documentsui}]","Bundle[{expectedPickerPackage=com.android.documentsui, extra=x}]"),
        complete.replace("Bundle[{expectedPickerPackage=com.android.documentsui}]","Bundle[EMPTY_PARCEL]"),
        google
    ]
    for candidate in invalid:
        try:
            sec=active_section(candidate,quiet)
            if sec:controller_fields(sec,quiet,"com.android.documentsui")
        except Hold:
            continue
        raise Hold()
    print("QA_RECOVERY_ACTIVE_INSTRUMENTATION_ORACLE=PASS;3 positive;"+str(len(invalid))+" negative",flush=True)

