"""Direct synthetic controls for deployed strict scalar-return parser."""
import unittest
from used_up_count_scalar_return import ScalarReturnRefused, verify_scalar_return

SIG = (
    "final String escapedKeyword, final String barcodeKeyword, final int filterCat, "
    "final List<Long> categoryIds, final Continuation<? super Long> $completion) "
)
BODY = (
    "final CancellationSignal _cancellationSignal = DBUtil.createCancellationSignal(); "
    "return CoroutinesRoom.execute(__db, false, _cancellationSignal, new Callable<Long>() { "
    "@Override public Long call() throws Exception { return 7L; } }, $completion); }"
)
MARKERS = [
    "QA_USED_UP_COUNT_RETURN_CONTINUATION=FINAL_LONG_DOLLAR_COMPLETION",
    "QA_USED_UP_COUNT_RETURN_CALLABLE=LONG_CALL_THROWS_EXCEPTION",
    "QA_USED_UP_COUNT_RETURN_EXECUTE=NONTRANSACTION_SAME_SIGNAL",
    "QA_USED_UP_COUNT_RETURN_FINAL_ARG=SAME_DOLLAR_COMPLETION",
]


class ScalarReturnTests(unittest.TestCase):
    def reject(self, signature, body, expected, emitted=()):
        observed = []
        with self.assertRaises(ScalarReturnRefused) as result:
            verify_scalar_return(signature, body, observed.append)
        self.assertEqual(str(result.exception), expected)
        self.assertEqual(observed, list(emitted))

    def test_exact_source_backed_dollar_name_and_callable(self):
        observed = []
        verify_scalar_return(SIG, BODY, observed.append)
        self.assertEqual(observed, MARKERS)

    def test_wrong_word_suffix_or_modifier_refused(self):
        for signature in (
            SIG.replace("$completion", "continuation"),
            SIG.replace("$completion", "$completion_0"),
            SIG.replace("final Continuation", "Continuation"),
        ):
            self.reject(signature, BODY, "scalar_exact_long_continuation")

    def test_wrong_generic_or_duplicate_signature_refused(self):
        for signature in (
            SIG.replace("? super Long", "? super Integer"),
            SIG.replace("? super Long", "Long"),
            "final Continuation<? super Long> $completion, " + SIG,
        ):
            self.reject(signature, BODY, "scalar_exact_long_continuation")

    def test_wrong_callable_generic_or_call_return_refused(self):
        for body in (
            BODY.replace("new Callable<Long>", "new Callable<Integer>"),
            BODY.replace("public Long call()", "public long call()"),
            BODY.replace("throws Exception", ""),
        ):
            self.reject(SIG, body, "scalar_exact_long_callable", MARKERS[:1])

    def test_duplicate_callable_refused(self):
        self.reject(SIG, "new Callable<Integer>() {} " + BODY,
                    "scalar_exact_long_callable", MARKERS[:1])

    def test_missing_signal_provenance_refused(self):
        body = BODY.replace("DBUtil.createCancellationSignal()", "otherSignal()")
        self.reject(SIG, body, "scalar_exact_cancellation_signal", MARKERS[:2])

    def test_wrong_signal_transaction_or_execute_refused(self):
        for body in (
            BODY.replace("false, _cancellationSignal,", "false, otherSignal,"),
            BODY.replace("execute(__db, false,", "execute(__db, true,"),
            "CoroutinesRoom.execute(other); " + BODY,
        ):
            self.reject(SIG, body, "scalar_exact_nontransaction_execute", MARKERS[:2])

    def test_wrong_or_extra_final_continuation_argument_refused(self):
        for body in (
            BODY.replace("}, $completion);", "}, continuation);"),
            BODY.replace("}, $completion);", "}, $completion, extra);"),
            BODY.replace("}, $completion);", "}, extra, $completion);"),
        ):
            # The third variant has the same final suffix but an extra arg
            # between the callable close and continuation; exact delimiter gate.
            self.reject(SIG, body, "scalar_exact_final_continuation_argument", MARKERS[:3])

    def test_duplicate_reference_or_trailing_statement_refused(self):
        for body in (
            BODY.replace("return 7L;", "consume($completion); return 7L;"),
            BODY + " unexpected();",
        ):
            self.reject(SIG, body, "scalar_exact_final_continuation_argument", MARKERS[:3])


if __name__ == "__main__":
    expected = [
        "test_exact_source_backed_dollar_name_and_callable",
        "test_wrong_word_suffix_or_modifier_refused",
        "test_wrong_generic_or_duplicate_signature_refused",
        "test_wrong_callable_generic_or_call_return_refused",
        "test_duplicate_callable_refused", "test_missing_signal_provenance_refused",
        "test_wrong_signal_transaction_or_execute_refused",
        "test_wrong_or_extra_final_continuation_argument_refused",
        "test_duplicate_reference_or_trailing_statement_refused",
    ]
    discovered = unittest.defaultTestLoader.getTestCaseNames(ScalarReturnTests)
    if len(expected) != 9 or len(discovered) != 9 or set(discovered) != set(expected):
        raise SystemExit("scalar_return_parser_method_set")
    result = unittest.TextTestRunner(verbosity=2).run(
        unittest.TestSuite(ScalarReturnTests(name) for name in expected))
    if result.testsRun != 9 or not result.wasSuccessful() or result.skipped:
        raise SystemExit("scalar_return_parser_tests")
    print("QA_USED_UP_COUNT_SCALAR_RETURN_PARSER_TESTS=9:0:0:0")
