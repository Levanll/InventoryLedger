"""Direct tests against the exact parser imported by the runtime launcher."""
import unittest
from used_up_count_instrumentation import (
    Singleton, Refused, ROOM, METHODS, STATUS, STATUS_CODE, RESULT, FINAL,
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
        return Singleton(ROOM, METHODS[0])

    def parts(self):
        return bundle(ROOM, METHODS[0], "1"), bundle(ROOM, METHODS[0], "0")

    def reject(self, parser, lines, stage=None, exit_code=0):
        with self.assertRaises(Refused) as ctx:
            feed(parser, lines, exit_code)
        if stage is not None:
            self.assertEqual(stage, str(ctx.exception))

    def test_exact_raw_room_success_all_four_methods(self):
        for method in METHODS:
            with self.subTest(method=method):
                events = []
                parser = Singleton(ROOM, method, emit=events.append)
                self.assertEqual(f"QA_PASSED_CLASS={ROOM}:methods=1:exit0",
                                 feed(parser, bundle(ROOM, method, "1") + bundle(ROOM, method, "0") + SUMMARY + [""]))
                self.assertEqual([f"QA_TEST_STATUS={ROOM}#{method}:1", f"QA_TEST_STATUS={ROOM}#{method}:0"], events)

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

    def test_custom_status_or_unknown_method_never_accepts(self):
        start, end = self.parts()
        self.reject(self.ui(), start + [STATUS_CODE + "2"] + end + SUMMARY)
        self.reject(self.ui(), start + [STATUS + "qa_font_phase=baseline"] + end + SUMMARY, "malformed_status_key")
        with self.assertRaises(Refused):
            Singleton(ROOM, "unknownMethod")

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
        parser = Singleton(ROOM, METHODS[0], emit=events.append)
        fault = [
            STATUS + "stack=java.lang.IllegalStateException: synthetic_count_membership",
            "\tat cn.levanll.inventory.domain.UsedUpCountRoomTest.foo(UsedUpCountRoomTest.kt:123)",
            "\t unrelated secret text",
        ]
        self.reject(parser, start + end[:-1] + fault + [STATUS_CODE + "-2"], "method_failed_skipped_or_malformed_code")
        self.assertEqual([f"QA_TEST_STATUS={ROOM}#{METHODS[0]}:1",
                          "QA_USED_UP_COUNT_ROOM_ASSERTION_STAGE=synthetic_count_membership",
                          "QA_USED_UP_COUNT_ROOM_ASSERTION_LINES=123"], events)
        events = []
        parser = Singleton(ROOM, METHODS[0], emit=events.append)
        self.reject(parser, start + end[:-1] + fault + [STATUS_CODE + "-3"], "method_failed_skipped_or_malformed_code")
        self.assertEqual([f"QA_TEST_STATUS={ROOM}#{METHODS[0]}:1"], events)


if __name__ == "__main__":
    names = [
        "test_exact_raw_room_success_all_four_methods",
        "test_early_final_or_ok_rejects_even_if_valid_tail_follows",
        "test_malformed_reserved_prefixes_and_unknown_result_key",
        "test_final_must_be_last_except_empty_lines_and_exact_code",
        "test_duplicate_or_bad_status_keys_and_wrong_identity",
        "test_stream_summary_order_and_duplicates",
        "test_contradictory_skip_failure_and_invalid_utf8",
        "test_custom_status_or_unknown_method_never_accepts",
        "test_success_stack_negative_codes_and_missing_completion_refuse",
        "test_valid_negative_diagnostics_only_fixed_stage_and_bounded_frame",
    ]
    discovered = unittest.defaultTestLoader.getTestCaseNames(ExactSingletonTests)
    if len(names) != 10 or len(discovered) != 10 or set(names) != set(discovered):
        raise SystemExit("QA_USED_UP_COUNT_PROTOCOL_TESTS=wrong_count")
    suite = unittest.TestSuite(ExactSingletonTests(name) for name in names)
    result = unittest.TextTestRunner(verbosity=2).run(suite)
    if (result.testsRun != 10 or not result.wasSuccessful() or result.skipped or
            result.expectedFailures or result.unexpectedSuccesses):
        raise SystemExit("QA_USED_UP_COUNT_PROTOCOL_TESTS=failed")
    print("QA_USED_UP_COUNT_PROTOCOL_TESTS=10:passed")
