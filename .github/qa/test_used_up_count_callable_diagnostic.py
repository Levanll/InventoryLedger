"""Exact synthetic direct controls; no generated product text or external data."""
import unittest
from used_up_count_callable_diagnostic import diagnose, fixed_lines, DiagnosticRefused, lex

SIG = "final Continuation<? super Long> $completion) "
BODY = (
    "final CancellationSignal sig = DBUtil.createCancellationSignal(); "
    "return CoroutinesRoom.execute(__db, false, sig, new Callable<Long>() { "
    "@Override public Long call() throws Exception { "
    "final Cursor c = DBUtil.query(__db, _statement, false, null); "
    "if (c.moveToFirst()) { return c.getLong(0); } return 0L; "
    "} }, $completion); }"
)


class CallableDiagnosticTests(unittest.TestCase):
    def observe(self, body=BODY):
        result = diagnose(SIG, body, "_statement")
        lines = fixed_lines(result)
        self.assertEqual(len(lines), 34)
        self.assertTrue(all(x.startswith("QA_USED_UP_COUNT_DIAG_") for x in lines))
        return result, "\n".join(lines)

    def test_canonical_exact_source_shape(self):
        r, _ = self.observe()
        expected = {
            "NEW_COUNT": "ONE", "NEW_OWNER": "SIMPLE", "NEW_GENERIC": "LONG_SIMPLE",
            "NEW_CONSTRUCTION": "EMPTY_CTOR_OPEN", "CALL_COUNT": "ONE",
            "CALL_RETURN": "LONG_SIMPLE", "CALL_VISIBILITY": "PUBLIC", "CALL_MODIFIER": "NO_FINAL",
            "CALL_ANNOTATION": "OVERRIDE_SIMPLE", "CALL_THROWS": "EXCEPTION_SIMPLE",
            "CALL_PARAMETERS": "EMPTY", "SIGNAL_COUNT": "ONE", "SIGNAL_TYPE": "SIMPLE",
            "EXECUTE_COUNT": "ONE", "EXECUTE_SAME_SIGNAL": "YES", "EXECUTE_NONTRANSACTION": "YES",
            "FINAL_CONTINUATION": "YES", "CURSOR_COUNT": "ONE", "CURSOR_TYPE": "SIMPLE",
            "CURSOR_ACQUIRED_STATEMENT": "YES", "CURSOR_FALSE_NULL": "YES",
            "CURSOR_GETLONG0_COUNT": "ONE", "CURSOR_OTHER_GETTER": "NO", "CURSOR_MOVE_FIRST": "YES",
            "ORIGINAL_NEW_CALLABLE": "YES", "ORIGINAL_CALL_METHOD": "YES",
            "ORIGINAL_SIGNAL": "YES", "ORIGINAL_EXECUTE": "YES", "ORIGINAL_FINAL_CONTINUATION": "YES",
            "ORIGINAL_CURSOR": "YES", "ORIGINAL_GETLONG": "YES",
            "CALLABLE_ARG4_BOUND": "YES", "CALL_DECL_IN_CALLABLE": "YES", "CURSOR_IN_CALL": "YES",
        }
        self.assertEqual(r, expected)

    def test_qualified_owner_type_annotation_exception_distinctions(self):
        body = BODY.replace("new Callable<Long>", "new java.util.concurrent.Callable<java.lang.Long>")
        body = body.replace("@Override public Long call() throws Exception",
                            "@java.lang.Override public java.lang.Long call() throws java.lang.Exception")
        r, _ = self.observe(body)
        self.assertEqual(r["NEW_OWNER"], "QUALIFIED")
        self.assertEqual(r["NEW_GENERIC"], "LONG_JAVA_LANG")
        self.assertEqual(r["CALL_RETURN"], "LONG_JAVA_LANG")
        self.assertEqual(r["CALL_ANNOTATION"], "OVERRIDE_JAVA_LANG")
        self.assertEqual(r["CALL_THROWS"], "EXCEPTION_JAVA_LANG")
        self.assertEqual(r["ORIGINAL_NEW_CALLABLE"], "NO")
        self.assertEqual(r["ORIGINAL_CALL_METHOD"], "NO")

    def test_primitive_call_and_invalid_generic_are_not_boxed(self):
        r, _ = self.observe(BODY.replace("Callable<Long>", "Callable<long>").replace(
            "public Long call()", "public long call()"))
        self.assertEqual(r["NEW_GENERIC"], "PRIMITIVE_LONG_INVALID_GENERIC")
        self.assertEqual(r["CALL_RETURN"], "PRIMITIVE_LONG")
        self.assertEqual(r["ORIGINAL_CALL_METHOD"], "NO")

    def test_missing_or_other_throws_and_final_modifier(self):
        r, _ = self.observe(BODY.replace("public Long call() throws Exception", "public final Long call()"))
        self.assertEqual(r["CALL_MODIFIER"], "FINAL")
        self.assertEqual(r["CALL_THROWS"], "ABSENT")
        self.assertEqual(r["ORIGINAL_CALL_METHOD"], "NO")
        r, _ = self.observe(BODY.replace("throws Exception", "throws SomeOtherError"))
        self.assertEqual(r["CALL_THROWS"], "OTHER_OR_UNKNOWN")

    def test_extra_or_absent_annotation_and_parameters(self):
        r, _ = self.observe(BODY.replace("@Override public", "@Override @SomeOpaque public"))
        self.assertEqual(r["CALL_ANNOTATION"], "OVERRIDE_PLUS_OTHER")
        r, _ = self.observe(BODY.replace("@Override public", "public").replace("call()", "call(int x)"))
        self.assertEqual(r["CALL_ANNOTATION"], "ABSENT")
        self.assertEqual(r["CALL_PARAMETERS"], "OTHER_OR_UNKNOWN")

    def test_multiple_or_missing_candidates_never_select_first(self):
        r, _ = self.observe(BODY + " new Callable<Long>() { @Override public Long call() throws Exception {} }")
        self.assertEqual(r["NEW_COUNT"], "MULTIPLE")
        self.assertEqual(r["NEW_GENERIC"], "UNKNOWN")
        self.assertEqual(r["CALL_COUNT"], "MULTIPLE")
        self.assertEqual(r["CALL_RETURN"], "UNKNOWN")
        r, _ = self.observe("return 0L; }")
        self.assertEqual(r["NEW_COUNT"], "ZERO")
        self.assertEqual(r["CALL_COUNT"], "ZERO")

    def test_wrong_signal_transaction_or_final_argument_independent(self):
        r, _ = self.observe(BODY.replace("false, sig,", "true, other,").replace(
            "}, $completion);", "}, wrong);"))
        self.assertEqual(r["EXECUTE_COUNT"], "ONE")
        self.assertEqual(r["EXECUTE_SAME_SIGNAL"], "NO")
        self.assertEqual(r["EXECUTE_NONTRANSACTION"], "NO")
        self.assertEqual(r["FINAL_CONTINUATION"], "NO")
        self.assertEqual(r["ORIGINAL_EXECUTE"], "NO")

    def test_qualified_signal_and_cursor_type_are_observations(self):
        r, _ = self.observe(BODY.replace("CancellationSignal sig", "android.os.CancellationSignal sig")
                            .replace("Cursor c", "android.database.Cursor c"))
        self.assertEqual(r["SIGNAL_TYPE"], "QUALIFIED")
        self.assertEqual(r["CURSOR_TYPE"], "QUALIFIED")
        self.assertEqual(r["EXECUTE_SAME_SIGNAL"], "YES")
        self.assertEqual(r["ORIGINAL_SIGNAL"], "NO")
        # R4 cursor regex sees trailing simple type even with qualification;
        # diagnostic lexical classifier does not confuse this with SIMPLE.

    def test_cursor_wrong_statement_flags_index_and_other_getters(self):
        r, _ = self.observe(BODY.replace("_statement, false, null", "wrongStatement, true, null")
                            .replace("c.getLong(0)", "c.getLong(1) + c.getInt(0)"))
        self.assertEqual(r["CURSOR_ACQUIRED_STATEMENT"], "NO")
        self.assertEqual(r["CURSOR_FALSE_NULL"], "NO")
        self.assertEqual(r["CURSOR_GETLONG0_COUNT"], "ZERO")
        self.assertEqual(r["CURSOR_OTHER_GETTER"], "YES")
        r, _ = self.observe(BODY.replace("c.getLong(0)", "c.getLong(0) + c.getLong(0)"))
        self.assertEqual(r["CURSOR_GETLONG0_COUNT"], "MULTIPLE")

    def test_comment_string_decoys_not_lexical_candidates(self):
        r, _ = self.observe('/* new Callable<Long>() { @Override public Long call() throws Exception {} } */ '
                            '"new Callable<Long>() { @Override public Long call() throws Exception {"; }')
        self.assertEqual(r["NEW_COUNT"], "ZERO")
        self.assertEqual(r["CALL_COUNT"], "ZERO")
        self.assertNotEqual(r["ORIGINAL_CALL_METHOD"], "YES")  # two raw decoys, not unique

    def test_opaque_unknown_and_lexical_refusal_never_emit_raw(self):
        secret = "OpaqueClassMarker_NOT_FOR_OUTPUT"
        r, lines = self.observe(BODY.replace("Callable<Long>", f"Callable<{secret}>")
                                .replace("public Long call()", f"public {secret} call()"))
        self.assertEqual(r["NEW_GENERIC"], "OTHER_OR_UNKNOWN")
        self.assertEqual(r["CALL_RETURN"], "OTHER_OR_UNKNOWN")
        self.assertNotIn(secret, lines)
        for body in ("/* unclosed", "\\u006eew", "bad \x00", "bad \u2620"):
            with self.assertRaises(DiagnosticRefused):
                lex(body)

    def test_detached_callable_or_wrong_execute_argument_not_bound(self):
        body = ("new Callable<Long>() { @Override public Long call() throws Exception { "
                "return 0L; } }; return CoroutinesRoom.execute(__db, false, sig, other, $completion); }")
        r, _ = self.observe(body)
        self.assertEqual(r["NEW_COUNT"], "ONE")
        self.assertEqual(r["CALLABLE_ARG4_BOUND"], "NO")
        self.assertEqual(r["NEW_GENERIC"], "UNKNOWN")
        self.assertEqual(r["CALL_DECL_IN_CALLABLE"], "UNKNOWN")
        shifted = BODY.replace("false, sig, new Callable", "false, new Callable").replace(
            "}, $completion);", "}, sig, $completion);")
        r, _ = self.observe(shifted)
        self.assertEqual(r["CALLABLE_ARG4_BOUND"], "NO")
        self.assertEqual(r["NEW_OWNER"], "UNKNOWN")

    def test_call_expression_is_not_declaration(self):
        body = ("final CancellationSignal sig = DBUtil.createCancellationSignal(); "
                "return CoroutinesRoom.execute(__db, false, sig, new Callable<Long>() { "
                "if (call()) { ignored(); } }, $completion); }")
        r, _ = self.observe(body)
        self.assertEqual(r["CALLABLE_ARG4_BOUND"], "YES")
        self.assertEqual(r["CALL_COUNT"], "ZERO")
        self.assertEqual(r["CALL_DECL_IN_CALLABLE"], "UNKNOWN")
        self.assertEqual(r["CALL_RETURN"], "UNKNOWN")
        self.assertEqual(r["CURSOR_IN_CALL"], "UNKNOWN")

    def test_wrong_nested_call_and_detached_valid_call_refused(self):
        body = ("return CoroutinesRoom.execute(__db, false, sig, new Callable<Long>() { "
                "new Other() { @Override public Long call() throws Exception { return 0L; } }; "
                "}, $completion); }")
        r, _ = self.observe(body)
        self.assertEqual(r["CALLABLE_ARG4_BOUND"], "YES")
        self.assertEqual(r["CALL_COUNT"], "ONE")
        self.assertEqual(r["CALL_DECL_IN_CALLABLE"], "NO")
        self.assertEqual(r["CALL_RETURN"], "UNKNOWN")
        detached = ("new Other() { @Override public Long call() throws Exception { return 0L; } }; "
                    "return CoroutinesRoom.execute(__db, false, sig, new Callable<Long>() {}, $completion); }")
        r, _ = self.observe(detached)
        self.assertEqual(r["CALL_DECL_IN_CALLABLE"], "NO")

    def test_duplicate_call_declaration_or_unknown_header_not_bound(self):
        body = BODY.replace("} }, $completion);", "} @Override public Long call() throws Exception { return 0L; } }, $completion);")
        r, _ = self.observe(body)
        self.assertEqual(r["CALL_COUNT"], "MULTIPLE")
        self.assertEqual(r["CALL_DECL_IN_CALLABLE"], "UNKNOWN")
        self.assertEqual(r["CURSOR_IN_CALL"], "UNKNOWN")
        r, _ = self.observe(BODY.replace("@Override public", "@Opaque(7) public"))
        self.assertEqual(r["CALL_COUNT"], "ZERO")
        self.assertEqual(r["CALL_DECL_IN_CALLABLE"], "UNKNOWN")

    def test_detached_or_nested_cursor_cannot_own_call(self):
        query = "final Cursor c = DBUtil.query(__db, _statement, false, null); "
        detached = query + BODY.replace(query, "")
        r, _ = self.observe(detached)
        self.assertEqual(r["CALL_DECL_IN_CALLABLE"], "YES")
        self.assertEqual(r["CURSOR_COUNT"], "ONE")
        self.assertEqual(r["CURSOR_IN_CALL"], "NO")
        self.assertEqual(r["CURSOR_GETLONG0_COUNT"], "UNKNOWN")
        nested = BODY.replace(query, "new Other() { public void work() { " + query + "} }; ")
        r, _ = self.observe(nested)
        self.assertEqual(r["CURSOR_IN_CALL"], "NO")
        self.assertEqual(r["CURSOR_ACQUIRED_STATEMENT"], "UNKNOWN")

    def test_duplicate_cursor_and_unknown_anonymous_range_not_bound(self):
        query = "final Cursor c = DBUtil.query(__db, _statement, false, null); "
        r, _ = self.observe(query + BODY)
        self.assertEqual(r["CURSOR_COUNT"], "MULTIPLE")
        self.assertEqual(r["CURSOR_IN_CALL"], "UNKNOWN")
        self.assertEqual(r["CURSOR_GETLONG0_COUNT"], "UNKNOWN")
        r, _ = self.observe(BODY.replace("}, $completion);", ", $completion);"))
        self.assertNotEqual(r["CALLABLE_ARG4_BOUND"], "YES")
        self.assertEqual(r["CALL_DECL_IN_CALLABLE"], "UNKNOWN")

    def test_enum_domain_refuses_arbitrary_or_cross_key_values(self):
        r, _ = self.observe()
        for value in ("OpaqueOutputSecret", "LONG_SIMPLE"):
            wrong = dict(r)
            wrong["NEW_COUNT"] = value
            with self.assertRaises(DiagnosticRefused):
                fixed_lines(wrong)


if __name__ == "__main__":
    names = [
        "test_canonical_exact_source_shape",
        "test_qualified_owner_type_annotation_exception_distinctions",
        "test_primitive_call_and_invalid_generic_are_not_boxed",
        "test_missing_or_other_throws_and_final_modifier",
        "test_extra_or_absent_annotation_and_parameters",
        "test_multiple_or_missing_candidates_never_select_first",
        "test_wrong_signal_transaction_or_final_argument_independent",
        "test_qualified_signal_and_cursor_type_are_observations",
        "test_cursor_wrong_statement_flags_index_and_other_getters",
        "test_comment_string_decoys_not_lexical_candidates",
        "test_opaque_unknown_and_lexical_refusal_never_emit_raw",
        "test_detached_callable_or_wrong_execute_argument_not_bound",
        "test_call_expression_is_not_declaration",
        "test_wrong_nested_call_and_detached_valid_call_refused",
        "test_duplicate_call_declaration_or_unknown_header_not_bound",
        "test_detached_or_nested_cursor_cannot_own_call",
        "test_duplicate_cursor_and_unknown_anonymous_range_not_bound",
        "test_enum_domain_refuses_arbitrary_or_cross_key_values",
    ]
    discovered = unittest.defaultTestLoader.getTestCaseNames(CallableDiagnosticTests)
    if len(names) != 18 or len(discovered) != 18 or set(names) != set(discovered):
        raise SystemExit("CALLABLE_DIAGNOSTIC_METHOD_SET")
    result = unittest.TextTestRunner(verbosity=2).run(
        unittest.TestSuite(CallableDiagnosticTests(name) for name in names))
    if result.testsRun != 18 or not result.wasSuccessful() or result.skipped:
        raise SystemExit("CALLABLE_DIAGNOSTIC_TESTS")
    print("QA_USED_UP_COUNT_CALLABLE_DIAGNOSTIC_TESTS=18:0:0:0")
