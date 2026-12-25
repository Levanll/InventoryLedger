"""Direct synthetic controls of exact annotation-aware scalar acceptance."""
import unittest
from used_up_count_annotated_acceptance import AnnotatedScalarRefused, verify

IMPORTS = (
    "package cn.levanll.inventory.data.dao;\n"
    "import androidx.annotation.NonNull;\n"
    "import android.database.Cursor;\n"
    "import android.os.CancellationSignal;\n"
    "import androidx.room.CoroutinesRoom;\n"
    "import androidx.room.util.DBUtil;\n"
    "import java.util.concurrent.Callable;\n"
)
SIG = (
    "final String escapedKeyword, final String barcodeKeyword, final int filterCat, "
    "final List<Long> categoryIds, final Continuation<? super Long> $completion) "
)
BODY = (
    "final CancellationSignal sig = DBUtil.createCancellationSignal(); "
    "return CoroutinesRoom.execute(__db, false, sig, new Callable<Long>() { "
    "@Override @NonNull public Long call() throws Exception { "
    "final Cursor c = DBUtil.query(__db, _statement, false, null); "
    "if (c.moveToFirst()) { return c.getLong(0); } return 0L; "
    "} }, $completion); }"
)
MARKERS = [
    "QA_USED_UP_COUNT_ANNOTATED_ORIGINAL_R4=REFUSED_SCALAR_EXACT_LONG_CALLABLE",
    "QA_USED_UP_COUNT_ANNOTATED_CALLABLE=EXACT_OVERRIDE_THEN_ANDROIDX_NONNULL:LONG:LINKED_ARG4",
    "QA_USED_UP_COUNT_ANNOTATED_EXECUTE=NONTRANSACTION:LINKED_ARG4:SAME_SIGNAL:FINAL_DOLLAR_COMPLETION",
    "QA_USED_UP_COUNT_ANNOTATED_CURSOR=LINKED_CALL:ACQUIRED_STATEMENT:GETLONG0:MOVE_FIRST",
]


def source(imports, sig, body, extra=""):
    return imports + "public final class ItemDao_Impl { " + extra + " public Object countUsedUp(" + sig + "{" + body + " }"


class AnnotatedScalarTests(unittest.TestCase):
    def check(self, imports=IMPORTS, sig=SIG, body=BODY, extra=""):
        observed = []
        verify(source(imports, sig, body, extra), sig, body, "_statement", observed.append)
        self.assertEqual(observed, MARKERS)

    def reject(self, imports=IMPORTS, sig=SIG, body=BODY, extra=""):
        with self.assertRaises(AnnotatedScalarRefused):
            verify(source(imports, sig, body, extra), sig, body, "_statement")

    def test_exact_ordered_pair_and_linked_body(self):
        self.check()

    def test_exact_qualified_annotations(self):
        self.check(imports=IMPORTS.replace("import androidx.annotation.NonNull;\n", ""),
                   body=BODY.replace("@Override @NonNull", "@java.lang.Override @androidx.annotation.NonNull"))

    def test_missing_extra_duplicate_reversed_annotation_refused(self):
        for header in ("@Override", "@NonNull", "@Override @NonNull @Opaque",
                       "@Override @NonNull @NonNull", "@NonNull @Override",
                       "@Override @Override @NonNull"):
            self.reject(body=BODY.replace("@Override @NonNull", header))

    def test_nullable_unknown_or_argument_annotation_refused(self):
        for header in ("@Override @Nullable", "@Override @Other",
                       "@Override @NonNull(1)", "@Override() @NonNull",
                       "@Override @foo.NonNull"):
            self.reject(body=BODY.replace("@Override @NonNull", header))

    def test_wrong_missing_conflicting_wildcard_import_refused(self):
        for imports in (
            IMPORTS.replace("import androidx.annotation.NonNull;", "import other.NonNull;"),
            IMPORTS.replace("import androidx.annotation.NonNull;\n", ""),
            IMPORTS + "import other.NonNull;\n",
            IMPORTS + "import other.Override;\n",
            IMPORTS + "import other.*;\n",
            IMPORTS.replace("import java.util.concurrent.Callable;", "import other.Callable;"),
        ):
            self.reject(imports=imports)

    def test_generated_shadow_and_generic_declaration_refused(self):
        for extra in ("class NonNull {}", "interface Override {}", "class Long {}",
                      "class Callable {}", "class Generic<NonNull> {}",
                      "public <Long> void ignored() {}"):
            self.reject(extra=extra)

    def test_source_method_detachment_refused(self):
        with self.assertRaises(AnnotatedScalarRefused):
            verify(source(IMPORTS, SIG, BODY.replace("return 0L", "return 1L")),
                   SIG, BODY, "_statement")

    def test_detached_callable_wrong_arg_or_nested_call_refused(self):
        moved = ("new Callable<Long>() { @Override @NonNull public Long call() throws Exception { return 0L; } }; "
                 "return CoroutinesRoom.execute(__db, false, sig, other, $completion); }")
        shifted = BODY.replace("false, sig, new Callable", "false, new Callable").replace(
            "}, $completion);", "}, sig, $completion);")
        nested = BODY.replace("@Override @NonNull public Long call()", "new Other() { @Override @NonNull public Long call()").replace(
            "}, $completion);", "}; }, $completion);")
        for body in (moved, shifted, nested):
            self.reject(body=body)

    def test_wrong_callable_generic_return_modifier_or_throws_refused(self):
        for body in (
            BODY.replace("Callable<Long>", "Callable<Integer>"),
            BODY.replace("public Long call()", "public long call()"),
            BODY.replace("public Long call()", "public final Long call()"),
            BODY.replace("throws Exception", ""),
        ):
            self.reject(body=body)

    def test_wrong_signal_transaction_final_or_continuation_refused(self):
        for body in (
            BODY.replace("false, sig,", "true, sig,"),
            BODY.replace("false, sig,", "false, other,"),
            BODY.replace("}, $completion);", "}, wrong);"),
            BODY.replace("DBUtil.createCancellationSignal()", "otherSignal()"),
        ):
            self.reject(body=body)
        self.reject(sig=SIG.replace("$completion", "continuation"))

    def test_wrong_or_detached_cursor_and_getter_refused(self):
        query = "final Cursor c = DBUtil.query(__db, _statement, false, null); "
        for body in (
            BODY.replace("_statement, false, null", "other, false, null"),
            BODY.replace("_statement, false, null", "_statement, true, null"),
            BODY.replace("c.getLong(0)", "c.getInt(0)"),
            BODY.replace("c.getLong(0)", "c.getLong(1)"),
            BODY.replace("c.getLong(0)", "c.getLong(0) + c.getLong(0)"),
            BODY.replace("c.moveToFirst()", "true"),
            query + BODY.replace(query, ""),
            BODY.replace(query, "new Other() { public void nested() { " + query + "} }; "),
        ):
            self.reject(body=body)


if __name__ == "__main__":
    names = [
        "test_exact_ordered_pair_and_linked_body", "test_exact_qualified_annotations",
        "test_missing_extra_duplicate_reversed_annotation_refused",
        "test_nullable_unknown_or_argument_annotation_refused",
        "test_wrong_missing_conflicting_wildcard_import_refused",
        "test_generated_shadow_and_generic_declaration_refused",
        "test_source_method_detachment_refused",
        "test_detached_callable_wrong_arg_or_nested_call_refused",
        "test_wrong_callable_generic_return_modifier_or_throws_refused",
        "test_wrong_signal_transaction_final_or_continuation_refused",
        "test_wrong_or_detached_cursor_and_getter_refused",
    ]
    discovered = unittest.defaultTestLoader.getTestCaseNames(AnnotatedScalarTests)
    if len(names) != 11 or len(discovered) != 11 or set(names) != set(discovered):
        raise SystemExit("ANNOTATED_SCALAR_METHOD_SET")
    result = unittest.TextTestRunner(verbosity=2).run(
        unittest.TestSuite(AnnotatedScalarTests(name) for name in names))
    if result.testsRun != 11 or not result.wasSuccessful() or result.skipped:
        raise SystemExit("ANNOTATED_SCALAR_TESTS")
    print("QA_USED_UP_COUNT_ANNOTATED_PARSER_TESTS=11:0:0:0")
