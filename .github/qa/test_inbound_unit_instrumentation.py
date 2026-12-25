"""Direct tests against the exact parser imported by the runtime launcher."""
import unittest
from inbound_unit_instrumentation import (
    Singleton, Refused, UI, ROOM, FONT, PROBE, MODES, STATUS, STATUS_CODE, RESULT, FINAL, DIAG_METHOD, DIAG_FIELDS,
)

def bundle(identity, method, code):
    stream = "\n" + identity + ":" if code == "1" else "."
    return [
        STATUS + "class=" + identity,
        STATUS + "current=1",
        STATUS + "id=AndroidJUnitRunner",
        STATUS + "numtests=1",
        STATUS + "stream=" + stream,
        STATUS + "test=" + method,
        STATUS_CODE + code,
    ]

def custom(phase="baseline", raw="ABSENT", bits="3f800000"):
    return [
        STATUS + "qa_font_effective_bits=" + bits,
        STATUS + "qa_font_phase=" + phase,
        STATUS + "qa_font_raw_class=" + raw,
        STATUS_CODE + "2",
    ]

SUMMARY = [RESULT + "stream=", "", "Time: 1.234", "", "OK (1 test)", "", FINAL + "-1"]

def feed(parser, lines, exit_code=0):
    # Preserve the Android raw multiline values while feeding the same
    # per-line API that the launcher uses after bounded byte framing.
    for value in lines:
        if isinstance(value, bytes):
            parser.handle(value)
        else:
            for line in value.split("\n"):
                parser.handle(line.encode("utf-8"))
    return parser.complete(exit_code)


class ExactSingletonTests(unittest.TestCase):
    def ui(self):
        return Singleton(UI, MODES["normal"][1])

    def font(self):
        return Singleton(FONT, PROBE, "baseline", "")

    def parts(self):
        return bundle(UI, MODES["normal"][1], "1"), bundle(UI, MODES["normal"][1], "0")

    def reject(self, parser, lines, stage=None, exit_code=0):
        with self.assertRaises(Refused) as ctx:
            feed(parser, lines, exit_code)
        if stage is not None:
            self.assertEqual(stage, str(ctx.exception))

    def test_exact_raw_success_all_22_declared_nonfont_methods(self):
        self.assertEqual(22, len(MODES))
        for mode, (identity, method) in MODES.items():
            with self.subTest(mode=mode):
                events = []
                parser = Singleton(identity, method, emit=events.append)
                self.assertEqual(f"QA_PASSED_CLASS={identity}:methods=1:exit0",
                                 feed(parser, bundle(identity, method, "1") + bundle(identity, method, "0") + SUMMARY + [""]))
                self.assertEqual([f"QA_TEST_STATUS={identity}#{method}:1", f"QA_TEST_STATUS={identity}#{method}:0"], events)

    def test_exact_font_baseline_effective_and_final_success(self):
        for phase, expected, raw in (("baseline", "", "ABSENT"), ("effective", "CANONICAL", "CANONICAL"),
                                     ("final", "ONE", "ONE"), ("final", "TWO_DECIMALS", "TWO_DECIMALS")):
            with self.subTest(phase=phase, raw=raw):
                parser = Singleton(FONT, PROBE, phase, expected)
                lines = bundle(FONT, PROBE, "1") + custom(phase, raw) + bundle(FONT, PROBE, "0") + SUMMARY
                self.assertEqual(f"QA_FONT_PROBE_RESULT={phase}:{raw}:3f800000:start1:pass0:exit0:runner-1:OK1", feed(parser, lines))

    def test_early_final_or_ok_rejects_even_if_valid_tail_follows(self):
        start, end = self.parts()
        for bad, stage in ((FINAL + "-1", "final_order_or_code"), ("OK (1 test)", "summary_ok_order"),
                           (RESULT + "stream=", "result_stream_order")):
            for prefix in ([], start):
                with self.subTest(bad=bad, prefix=len(prefix)):
                    self.reject(self.ui(), prefix + [bad] + start + end + SUMMARY, stage)

    def test_malformed_reserved_prefixes_and_unknown_result_key(self):
        start, end = self.parts()
        for bad in ("INSTRUMENTATION_FAILED", "INSTRUMENTATION_FAILED:bad",
                    "INSTRUMENTATION_ABORTED", "INSTRUMENTATION_RESULT:shortMsg=bad",
                    "INSTRUMENTATION_RESULT: unexpected=pass", " INSTRUMENTATION_CODE: -1",
                    "INSTRUMENTATION_FAKE: 0", "onError: commandError=true"):
            with self.subTest(bad=bad):
                self.reject(self.ui(), start + end + [bad] + SUMMARY, "reserved_prefix")

    def test_final_must_be_last_except_empty_lines_and_exact_code(self):
        start, end = self.parts()
        for bad in ("ignored", STATUS + "id=AndroidJUnitRunner", FINAL + "-1", "OK (1 test)"):
            self.reject(self.ui(), start + end + SUMMARY + [bad], "after_final")
        for wrong in ("-1 extra", "1 -1", "0", " -1"):
            self.reject(self.ui(), start + end + SUMMARY[:-1] + [FINAL + wrong], "final_order_or_code")

    def test_duplicate_or_bad_status_keys_and_wrong_identity(self):
        start, end = self.parts()
        self.reject(self.ui(), [start[0]] + start + end + SUMMARY, "malformed_status_key")
        self.reject(self.ui(), [STATUS + "bogus=1"] + start + end + SUMMARY, "malformed_status_key")
        wrong = start.copy()
        wrong[0] = STATUS + "class=other"
        self.reject(self.ui(), wrong + end + SUMMARY, "start_bundle_or_order")
        self.reject(self.ui(), start + start + end + SUMMARY, "unexpected_nonblank")
        self.reject(self.ui(), start + end + end + SUMMARY, "status_order")

    def test_stream_summary_order_and_duplicates(self):
        start, end = self.parts()
        for tail in ([SUMMARY[0], SUMMARY[4], SUMMARY[2], SUMMARY[-1]],
                     [SUMMARY[0], SUMMARY[2], SUMMARY[2], SUMMARY[4], SUMMARY[-1]],
                     [SUMMARY[0], SUMMARY[2], SUMMARY[4], SUMMARY[4], SUMMARY[-1]],
                     [SUMMARY[0], SUMMARY[0]] + SUMMARY[1:],
                     [SUMMARY[-1]]):
            self.reject(self.ui(), start + end + list(tail))

    def test_contradictory_skip_failure_and_invalid_utf8(self):
        start, end = self.parts()
        for bad in ("FAILURES!!!", "Tests run: 1, Failures: 1", "Ignored: 1", "Skipped 1 test",
                    "Tests skipped: 1", "All tests ignored"):
            self.reject(self.ui(), start + end + SUMMARY[:3] + [bad] + SUMMARY[3:], "unexpected_nonblank")
        self.reject(self.ui(), start + [b"\xff"] + end + SUMMARY, "invalid_utf8")

    def test_font_custom_requires_exact_once_between_start_and_pass(self):
        start, end = bundle(FONT, PROBE, "1"), bundle(FONT, PROBE, "0")
        for lines in (custom() + start + end + SUMMARY, start + end + SUMMARY,
                      start + custom() + custom() + end + SUMMARY,
                      start + custom(bits="40000000") + end + SUMMARY,
                      start + custom(phase="final") + end + SUMMARY,
                      start + custom(raw="unknown") + end + SUMMARY):
            self.reject(self.font(), lines)
        self.reject(Singleton(FONT, PROBE, "final", "ONE"),
                    start + custom("final", "ABSENT") + end + SUMMARY, "font_raw_class_mismatch")
        ustart, uend = self.parts()
        self.reject(self.ui(), ustart + custom() + uend + SUMMARY, "font_custom_bundle_or_order")

    def test_success_stack_negative_codes_and_missing_completion_refuse(self):
        start, end = self.parts()
        self.reject(self.ui(), start + [STATUS + "stack=hidden"] + end + SUMMARY, "pass_bundle_or_order")
        for code in ("-1", "-2", "-3", "-4", "1 0", "0 extra"):
            self.reject(self.ui(), start + end[:-1] + [STATUS_CODE + code] + SUMMARY)
        self.reject(self.ui(), start + end + SUMMARY[:-1], "completion")
        self.reject(self.ui(), start + end + SUMMARY, "adb_exit", exit_code=1)

    def test_valid_negative_diagnostics_only_fixed_stage_and_bounded_frame(self):
        start, end = self.parts()
        events = []
        parser = Singleton(UI, MODES["normal"][1], emit=events.append)
        fault = [
            STATUS + "stack=java.lang.AssertionError: QA_INBOUND_UNIT_UI_EXACT_DUPLICATE_UNBOUND",
            "\tat cn.levanll.inventory.InboundUnitMismatchActivityTest.foo(InboundUnitMismatchActivityTest.kt:123)",
            "\t unrelated secret text",
        ]
        self.reject(parser, start + end[:-1] + fault + [STATUS_CODE + "-2"], "method_failed_skipped_or_malformed_code")
        self.assertEqual([f"QA_TEST_STATUS={UI}#{MODES['normal'][1]}:1",
                          "QA_INBOUND_UNIT_UI_ASSERTION_STAGE=EXACT_DUPLICATE_UNBOUND",
                          "QA_INBOUND_UNIT_UI_ASSERTION_LINES=123"], events)
        events = []
        parser = Singleton(UI, MODES["normal"][1], emit=events.append)
        self.reject(parser, start + end[:-1] + fault + [STATUS_CODE + "-3"], "method_failed_skipped_or_malformed_code")
        self.assertEqual([f"QA_TEST_STATUS={UI}#{MODES['normal'][1]}:1"], events)


    def test_room_identity_allowlist_and_fixed_failure_only_diagnostic(self):
        identity, method = MODES["new1"]
        self.assertEqual(ROOM, identity)
        with self.assertRaises(Refused):
            Singleton(UI, method)
        with self.assertRaises(Refused):
            Singleton(identity, MODES["expiry1"][1])
        start, end = bundle(identity, method, "1"), bundle(identity, method, "0")
        events = []
        parser = Singleton(identity, method, emit=events.append)
        fault = [STATUS + "stack=java.lang.AssertionError: QA_INBOUND_UNIT_ROOM_HELD_WRITER_CONTENDER_ENTERED",
                 "\\tat cn.levanll.inventory.domain.InboundUnitSafetyRoomTest.foo(InboundUnitSafetyRoomTest.kt:321)".replace("\\t", "\t")]
        self.reject(parser, start + end[:-1] + fault + [STATUS_CODE + "-2"], "method_failed_skipped_or_malformed_code")
        self.assertEqual([f"QA_TEST_STATUS={identity}#{method}:1",
                          "QA_INBOUND_UNIT_ROOM_ASSERTION_STAGE=HELD_WRITER_CONTENDER_ENTERED",
                          "QA_INBOUND_UNIT_ROOM_ASSERTION_LINES=321"], events)
        self.reject(Singleton(identity, method), start + end + SUMMARY + ["FAILURES!!!"], "after_final")


    def diagnostic_parts(self):
        return bundle(UI, DIAG_METHOD, "1"), bundle(UI, DIAG_METHOD, "0")

    def diagnostic_bundle(self, **changes):
        data = dict(zip(DIAG_FIELDS, ("APPEND_LABEL_V1","YES","YES","NO","YES","NO","ONE","LT","EQ","EQ","EQ","EQ","GT_TWO")))
        data.update(changes)
        return [STATUS + k + "=" + v for k,v in data.items()] + [STATUS_CODE + "2"]

    def test_diagnostic_exact_custom_and_only_after_complete(self):
        start,end = self.diagnostic_parts()
        events = []
        p = Singleton(UI, DIAG_METHOD, emit=events.append)
        self.assertEqual("QA_INBOUND_UNIT_DIAGNOSTIC_OBSERVED=APPEND_LABEL_V1:YES:YES:NO:YES:NO:ONE:LT:EQ:EQ:EQ:EQ:GT_TWO:start1:custom2:pass0:exit0:runner-1:OK1",
                         feed(p, start+self.diagnostic_bundle()+end+SUMMARY))
        self.assertEqual([f"QA_TEST_STATUS={UI}#{DIAG_METHOD}:1",f"QA_TEST_STATUS={UI}#{DIAG_METHOD}:0"],events)
        p = Singleton(UI, DIAG_METHOD, emit=events.append)
        self.reject(p,start+self.diagnostic_bundle()+end+SUMMARY[:-1],"completion")
        # An honest height-only or no-overflow observation can also be diagnostic.
        for h,v in (("YES","YES"),("NO","NO")):
            d = self.diagnostic_bundle(qa_unit_overflow_width="NO",qa_unit_layout_multi_width="EQ",
                                       qa_unit_paragraph_layout_ratio="LE_ONE",qa_unit_overflow_height=h,qa_unit_visual_overflow=v)
            self.assertTrue(feed(Singleton(UI,DIAG_METHOD),start+d+end+SUMMARY).startswith("QA_INBOUND_UNIT_DIAGNOSTIC_OBSERVED="))

    def test_diagnostic_missing_duplicate_early_late_and_other_modes(self):
        start,end=self.diagnostic_parts()
        d=self.diagnostic_bundle()
        for lines in (d+start+end+SUMMARY,start+end+SUMMARY,start+d+d+end+SUMMARY,
                      start+end+d+SUMMARY,start+d+end+SUMMARY+[STATUS_CODE+"2"]):
            self.reject(Singleton(UI,DIAG_METHOD),lines)
        a,b=self.parts()
        self.reject(self.ui(),a+d+b+SUMMARY,"malformed_status_key")
        a,b=bundle(FONT,PROBE,"1"),bundle(FONT,PROBE,"0")
        self.reject(self.font(),a+d+b+SUMMARY,"malformed_status_key")

    def test_diagnostic_rejects_malformed_key_enum_stack_and_summary(self):
        start,end=self.diagnostic_parts()
        d=self.diagnostic_bundle()
        for bad in (d[1:],d[:1]+d, d[:-1]+[STATUS+"raw=unexpected",d[-1]],
                    d[:-1]+[STATUS+"stack=unexpected",d[-1]],
                    self.diagnostic_bundle(qa_unit_input_equal="unknown"),
                    self.diagnostic_bundle(qa_unit_node_layout_width="1")):
            self.reject(Singleton(UI,DIAG_METHOD),start+bad+end+SUMMARY)
        for tail in (SUMMARY+["FAILURES!!!"],SUMMARY[:-1],SUMMARY+[FINAL+"-1"]):
            self.reject(Singleton(UI,DIAG_METHOD),start+d+end+tail)

    def test_diagnostic_rejects_only_mathematical_contradictions(self):
        start,end=self.diagnostic_parts()
        for update in ({"qa_unit_visual_overflow":"NO"},{"qa_unit_layout_multi_width":"EQ"},
                       {"qa_unit_paragraph_layout_ratio":"LE_ONE"},{"qa_unit_layout_multi_height":"LT"}):
            self.reject(Singleton(UI,DIAG_METHOD),start+self.diagnostic_bundle(**update)+end+SUMMARY,"diagnostic_contradiction")
        # Node tolerance cannot imply the exact fractional paragraph-width predicate.
        for relation in ("LT","EQ","GT"):
            self.assertTrue(feed(Singleton(UI,DIAG_METHOD),start+self.diagnostic_bundle(qa_unit_node_layout_width=relation)+end+SUMMARY).startswith("QA_INBOUND_UNIT_DIAGNOSTIC_OBSERVED="))

if __name__ == "__main__":
    suite = unittest.defaultTestLoader.loadTestsFromTestCase(ExactSingletonTests)
    if suite.countTestCases() != 16:
        raise SystemExit("QA_INBOUND_UNIT_PROTOCOL_TESTS=wrong_count")
    result = unittest.TextTestRunner(verbosity=2).run(suite)
    if (result.testsRun != 16 or not result.wasSuccessful() or result.skipped or
            result.expectedFailures or result.unexpectedSuccesses):
        raise SystemExit("QA_INBOUND_UNIT_PROTOCOL_TESTS=failed")
    print("QA_INBOUND_UNIT_PROTOCOL_TESTS=16:passed")
