"""Exact deployed diagnostic parser controls; fabricated nonexecutable headers only."""
import struct
import unittest
import sys
import os
import signal
import tempfile
import time
from pathlib import Path
from unittest.mock import patch
import io
import zipfile
from types import SimpleNamespace
from active_card_class_gate import (
    Refused, classic_class_count, parse_defined_rows, ordered_dex_names, parse_dex_list,
    add_dex_classes, report_ownership, parse_graph, CONFIGS, FAMILIES,
    RENDERERS, APP_CLASS, TEST_CLASSES, zip_dex_infos, read_exact_dex, DEX_MAX,
    require_graph, require_ownership,
    DEX_TOTAL, validate_dex_aggregate, bounded_child,
)


def fabricated_header(version=b"035"):
    # Only a header and table witness, deliberately not executable/full valid DEX.
    d = bytearray(184)
    d[:8] = b"dex\n" + version + b"\x00"
    struct.pack_into("<III", d, 32, len(d), 112, 0x12345678)
    struct.pack_into("<II", d, 64, 2, 112)
    struct.pack_into("<II", d, 96, 2, 120)
    struct.pack_into("<I", d, 120, 0)
    struct.pack_into("<I", d, 152, 1)
    return d


def mutate(d, offset, value):
    out = bytearray(d)
    struct.pack_into("<I", out, offset, value)
    return out


def row(name, state="d"):
    return f"C {state} 1 1 85 {name}\n".encode()


def graph():
    return "".join(f"QA_COMPOSE_GRAPH={c}:{f}:ANDROID_PINNED:R1_PASS\n" for c in CONFIGS for f in FAMILIES).encode()


class DiagnosticTests(unittest.TestCase):
    def refuses(self, stage, fn, *args):
        with self.assertRaises(Refused) as ctx:
            fn(*args)
        self.assertEqual(stage, str(ctx.exception))

    def test_supported_classic_header_count(self):
        for version in (b"035", b"037", b"038", b"039", b"040"):
            self.assertEqual(2, classic_class_count(fabricated_header(version)))

    def test_header_magic_endian_size_refuse(self):
        d = fabricated_header()
        for version in (b"034", b"036", b"041", b"999"):
            self.refuses("dex_magic", classic_class_count, fabricated_header(version))
        self.refuses("dex_size", classic_class_count, d[:111])
        self.refuses("dex_header_size", classic_class_count, mutate(d,32,len(d)-1))
        self.refuses("dex_header_size", classic_class_count, mutate(d,36,113))
        self.refuses("dex_endian", classic_class_count, mutate(d,40,0x78563412))

    def test_header_table_bounds_alignment_overlap(self):
        d = fabricated_header()
        for off,val in ((64,0),(64,65536),(68,0),(68,113),(68,184)):
            self.refuses("dex_type_table", classic_class_count, mutate(d,off,val))
        for off,val in ((96,0),(96,3),(100,0),(100,121),(100,184)):
            self.refuses("dex_class_table", classic_class_count, mutate(d,off,val))
        self.refuses("dex_table_overlap", classic_class_count, mutate(d,100,112))

    def test_header_class_index_unique_in_range(self):
        d=fabricated_header()
        self.refuses("dex_class_index", classic_class_count, mutate(d,152,0))
        self.refuses("dex_class_index", classic_class_count, mutate(d,152,2))

    def test_sdk_defined_rows_exact_complete(self):
        d=fabricated_header()
        raw=b"P d 2 2 100 example\n"+row("example.Alpha")+b"M d 1 1 45 example.Alpha void run()\n"+row("example.Beta")
        self.assertEqual({"example.Alpha","example.Beta"},parse_defined_rows(raw,classic_class_count(d)))

    def test_sdk_short_extra_duplicate_refuse(self):
        raw=row("example.Alpha")+row("example.Beta")
        self.refuses("sdk_class_count",parse_defined_rows,row("example.Alpha"),2)
        self.refuses("sdk_class_count",parse_defined_rows,raw+row("example.Gamma"),2)
        self.refuses("duplicate_class_in_dex",parse_defined_rows,row("example.Alpha")*2,2)
        self.refuses("terminal_lf",parse_defined_rows,b"",2)

    def test_sdk_unknown_hidden_reference_and_invalid_utf8(self):
        for raw,stage in ((b" "+row("example.Alpha"),"line_shape"),
                          (b"\t"+row("example.Alpha"),"line_shape"),
                          (b"\xc2\xa0"+row("example.Alpha"),"line_shape"),
                          (b"\xe2\x80\x8b"+row("example.Alpha"),"line_shape"),
                          (row("example.Alpha","r"),"sdk_class_definition"),
                          (b"C d 1 1 bad x\n","sdk_row_grammar"),
                          (b"UNKNOWN tree\n","sdk_row_grammar"),
                          (b"C d 1 1 5 a b\n","sdk_class_name"),
                          (b"\xff","invalid_utf8"),
                          (b"C d 1 1 5 x\r\n","line_shape")):
            self.refuses(stage,parse_defined_rows,raw,1)

    def test_exact_dex_list_all_files_and_duplicates(self):
        expected=ordered_dex_names(["classes2.dex","classes.dex"])
        self.assertEqual(("classes.dex","classes2.dex"),expected)
        parse_dex_list(b"classes2.dex\nclasses.dex\n",expected)
        for raw in (b"classes.dex\n",b"classes.dex\nclasses.dex\n",b"classes.dex\nclasses3.dex\n"):
            self.refuses("sdk_dex_list_match",parse_dex_list,raw,expected)
        for names in (["classes.dex","classes.dex"],["classes1.dex"],["assets/classes.dex"]):
            self.refuses("dex_names",ordered_dex_names,names)
        self.refuses("dex_sequence",ordered_dex_names,["classes.dex","classes3.dex"])

    def test_per_dex_inventory_duplicate_reject(self):
        all_names=set()
        add_dex_classes(all_names,parse_defined_rows(row("example.Alpha"),1))
        add_dex_classes(all_names,parse_defined_rows(row("example.Beta"),1))
        self.assertEqual({"example.Alpha","example.Beta"},all_names)
        self.refuses("duplicate_class_in_apk",add_dex_classes,all_names,parse_defined_rows(row("example.Alpha"),1))

    def test_actual_ownership_aliases_and_compose_intersection(self):
        app=set(RENDERERS.values())|{APP_CLASS}
        test=set(TEST_CLASSES.values())
        result,overlap=report_ownership(app,test)
        self.assertFalse(overlap)
        self.assertTrue(all(result[k]=="APP_ONLY" for k in list(RENDERERS)+["MAIN_ACTIVITY"]))
        self.assertTrue(all(result[k]=="TEST_ONLY" for k in TEST_CLASSES))
        test.add(RENDERERS["SIMPLE_TEXT_NODE"])
        result,overlap=report_ownership(app,test)
        self.assertTrue(overlap)
        self.assertEqual("DUPLICATE",result["SIMPLE_TEXT_NODE"])
        result,_=report_ownership(app-{RENDERERS["MATERIAL_TEXT"]},test)
        self.assertEqual("NOT_FOUND",result["MATERIAL_TEXT"])

    def test_graph_exact_order_and_original_predicate(self):
        g=graph()
        self.assertEqual(10,len(parse_graph(g)))
        line=b"QA_COMPOSE_GRAPH=debugAndroidTestRuntimeClasspath:foundation:ANDROID_PINNED:R1_PASS"
        for state in ("BASE_ONLY_PINNED","ABSENT_KNOWN_OWNERS","VERSION_MISMATCH"):
            raw=g.replace(line,b"QA_COMPOSE_GRAPH=debugAndroidTestRuntimeClasspath:foundation:"+state.encode()+b":R1_REFUSE")
            self.assertEqual((state,"R1_REFUSE"),parse_graph(raw)[(CONFIGS[1],FAMILIES[0])])
        for r1 in ("R1_PASS","R1_REFUSE"):
            raw=g.replace(line,b"QA_COMPOSE_GRAPH=debugAndroidTestRuntimeClasspath:foundation:UNEXPECTED_BRIDGE:"+r1.encode())
            self.assertEqual(("UNEXPECTED_BRIDGE",r1),parse_graph(raw)[(CONFIGS[1],FAMILIES[0])])
        self.refuses("graph_predicate",parse_graph,g.replace(line,line.replace(b"R1_PASS",b"R1_REFUSE")))
        self.refuses("graph_count",parse_graph,g+line+b"\n")
        self.refuses("graph_order_or_enum",parse_graph,g.replace(line,line.replace(b"foundation:",b"ui:")))
        self.refuses("graph_order_or_enum",parse_graph,g.replace(line,line.replace(b"ANDROID_PINNED",b"unexpected")))
        self.refuses("terminal_lf",parse_graph,g[:-1])

    def test_zip_declared_bound_and_exact_crc_length(self):
        buf=io.BytesIO()
        data=fabricated_header()
        with zipfile.ZipFile(buf,"w") as z:
            z.writestr("classes.dex",data)
        with zipfile.ZipFile(buf) as z:
            expected,infos=zip_dex_infos(z)
            self.assertEqual(("classes.dex",),expected)
            self.assertEqual(bytes(data),read_exact_dex(z,infos["classes.dex"]))
        # A fake declared over-cap entry must be rejected before z.open is used.
        info=SimpleNamespace(filename="classes.dex",file_size=DEX_MAX+1,flag_bits=0,is_dir=lambda:False)
        fake=SimpleNamespace(infolist=lambda:[info])
        self.refuses("zip_dex_size_or_type",zip_dex_infos,fake)
        self.refuses("zip_dex_bound",read_exact_dex,fake,info)
        # Actual shared read primitive fails fixed CRC and exact-size mismatches.
        fake=SimpleNamespace(open=lambda *_:io.BytesIO(data))
        info=SimpleNamespace(file_size=len(data),CRC=0)
        self.refuses("zip_dex_crc",read_exact_dex,fake,info)
        info=SimpleNamespace(file_size=len(data)-1,CRC=0)
        self.refuses("zip_dex_length",read_exact_dex,fake,info)

    def test_aggregate_declaration_bound_before_opening(self):
        # Aggregate checked on declared sizes alone, before any ZIP open/decompression.
        info=SimpleNamespace(file_size=DEX_MAX)
        records=[(None,None,None,{"classes.dex":info,"classes2.dex":info}),
                 (None,None,None,{"classes.dex":info,"classes2.dex":info})]
        validate_dex_aggregate(records)
        records[1][3]["classes3.dex"]=SimpleNamespace(file_size=1)
        self.refuses("dex_aggregate_bound",validate_dex_aggregate,records)

    def test_child_success_cap_exit_stderr_timeout(self):
        self.assertEqual(b"ok",bounded_child([sys.executable,"-c","import sys;sys.stdout.write('ok')"],stdout_cap=2,timeout=5))
        self.refuses("child_exit",bounded_child,[sys.executable,"-c","raise SystemExit(1)"])
        self.refuses("child_stderr",bounded_child,[sys.executable,"-c","import sys;sys.stderr.write('private')"])
        with self.assertRaises(Refused) as ctx:
            bounded_child([sys.executable,"-c","print('123456')"],stdout_cap=3,timeout=5)
        self.assertEqual("child_output_bound",str(ctx.exception))
        with self.assertRaises(Refused) as ctx:
            bounded_child([sys.executable,"-c","import time;time.sleep(5)"],timeout=0.1)
        self.assertEqual("child_timeout",str(ctx.exception))

    def test_canonical_dot_fqcn_equal_count_and_terminal_framing(self):
        good=row("androidx.compose.TextKt$lambda_1")+row("generated.-$Lambda$2")
        self.assertEqual({"androidx.compose.TextKt$lambda_1","generated.-$Lambda$2"},parse_defined_rows(good,2))
        # Even with the correct number of rows, these are not canonical names.
        for invalid in ("androidx/compose/TextKt","Landroidx/compose/TextKt;","[Landroidx.compose.TextKt;",
                        "androidx..compose.TextKt",".androidx.compose.TextKt","androidx.compose.TextKt.",
                        "androidx.cοmpose.TextKt","androidx.compose.[TextKt","I","int",
                        "androidx.compose.TextKt\x00","androidx.compose.TextKt\u200b"):
            bad=row("example.Alpha")+row(invalid)
            with self.assertRaises(Refused):
                parse_defined_rows(bad,2)
        self.refuses("terminal_lf",parse_defined_rows,good[:-1],2)
        self.refuses("terminal_lf",parse_dex_list,b"classes.dex",("classes.dex",))

    def test_owned_descendant_timeout_after_leader_exit(self):
        # Observe, but never replace, the real group signal. Child inherits
        # the pipe, writes only a private identity receipt then sleeps.
        descendant = (
            "import os,sys,time,pathlib;"
            "s=pathlib.Path('/proc/self/stat').read_text().rsplit(')',1)[1].split();"
            "pathlib.Path(sys.argv[1]).write_text(f'{os.getpid()} {os.getpgrp()} {os.getsid(0)} {s[19]}');"
            "time.sleep(30)"
        )
        leader = (
            "import os,sys,time,pathlib,subprocess;"
            "subprocess.Popen([sys.executable,'-c',sys.argv[1],sys.argv[2]]);"
            "p=pathlib.Path(sys.argv[2]);"
            "deadline=time.monotonic()+2;"
            "\nwhile not p.exists() and time.monotonic()<deadline: time.sleep(.01)\n"
            "assert p.exists();"
            "pathlib.Path(sys.argv[3]).write_text(str(os.getpid()))"
        )
        with tempfile.TemporaryDirectory() as scratch:
            ready=Path(scratch)/"descendant"
            parent=Path(scratch)/"leader"
            actual_killpg=os.killpg
            observations=[]
            def observe_then_signal(pgid,sig):
                status=os.waitid(os.P_PID,pgid,os.WEXITED|os.WNOWAIT|os.WNOHANG)
                observations.append((pgid,sig,status is not None and
                                     status.si_code==os.CLD_EXITED and status.si_status==0))
                return actual_killpg(pgid,sig)
            with patch("active_card_class_gate.os.killpg",side_effect=observe_then_signal):
                with self.assertRaises(Refused) as ctx:
                    bounded_child([sys.executable,"-c",leader,descendant,str(ready),str(parent)],timeout=3)
                self.assertEqual("child_timeout",str(ctx.exception))
            # Parent already exited normally before signal, and exact child's
            # session/group was that leader, not an unrelated host process.
            self.assertTrue(ready.is_file() and parent.is_file())
            pid,pgid,sid,start=map(int,ready.read_text().split())
            self.assertEqual(int(parent.read_text()),pgid)
            self.assertEqual(pgid,sid)
            self.assertEqual([(pgid,signal.SIGKILL,True)],observations)
            deadline=time.monotonic()+2
            while True:
                try:
                    stat=Path(f"/proc/{pid}/stat").read_text().rsplit(")",1)[1].split()
                    # An exited zombie or original identity gone is not live.
                    if int(stat[19])!=start or stat[0] in ("Z","X"):
                        break
                except FileNotFoundError:
                    break
                self.assertLess(time.monotonic(),deadline,"owned descendant remained live")
                time.sleep(.02)

    def test_strict_current_graph_rejects_unknown_or_mismatched_test_owners(self):
        good = {(c, f): ("ANDROID_PINNED", "R1_PASS") for c in CONFIGS for f in FAMILIES}
        require_graph(good)
        for state in (("BASE_ONLY_PINNED", "R1_REFUSE"), ("ABSENT_KNOWN_OWNERS", "R1_REFUSE")):
            acceptable = dict(good)
            acceptable[(CONFIGS[1], FAMILIES[0])] = state
            require_graph(acceptable)
        for state in (("VERSION_MISMATCH", "R1_REFUSE"), ("UNEXPECTED_BRIDGE", "R1_PASS")):
            bad = dict(good)
            bad[(CONFIGS[1], FAMILIES[0])] = state
            self.refuses("test_graph_unconfirmed", require_graph, bad)
        bad = dict(good)
        bad[(CONFIGS[0], FAMILIES[0])] = ("ABSENT_KNOWN_OWNERS", "R1_REFUSE")
        self.refuses("app_graph_not_pinned", require_graph, bad)

    def test_strict_all_product_and_test_alias_ownership(self):
        good = {k: "APP_ONLY" for k in set(RENDERERS) | {"MAIN_ACTIVITY"}}
        good.update({k: "TEST_ONLY" for k in TEST_CLASSES})
        require_ownership(good, False)
        self.refuses("ownership_unconfirmed", require_ownership, good, True)
        for key in good:
            bad = dict(good)
            bad[key] = "NOT_FOUND"
            self.refuses("ownership_unconfirmed", require_ownership, bad, False)
        missing = dict(good)
        missing.pop("MAIN_ACTIVITY")
        self.refuses("ownership_alias_set", require_ownership, missing, False)


if __name__ == "__main__":
    suite=unittest.defaultTestLoader.loadTestsFromTestCase(DiagnosticTests)
    if suite.countTestCases()!=18:
        raise SystemExit("QA_ACTIVE_CARD_CLASS_PARSER=wrong_count")
    result=unittest.TextTestRunner(verbosity=2).run(suite)
    if result.testsRun!=18 or not result.wasSuccessful() or result.skipped or result.expectedFailures or result.unexpectedSuccesses:
        raise SystemExit("QA_ACTIVE_CARD_CLASS_PARSER=failed")
    print("QA_ACTIVE_CARD_CLASS_PARSER=18:passed")
