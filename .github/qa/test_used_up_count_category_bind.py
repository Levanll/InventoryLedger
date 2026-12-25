"""Synthetic direct controls of the deployed closed category-bind parser."""
import unittest
from used_up_count_category_bind import (
    METHODS, CategoryBindRefused, category_bind_shape, require_same_category_shapes
)


def body(method, kind="long"):
    start = 6 if method == "countUsedUp" else 7
    text = f"_argIndex = {start - 1}; _statement.bindLong(_argIndex, filterCat);"
    text += f"_argIndex = {start}; for ({kind} _item : categoryIds) {{"
    if kind == "Long":
        text += "if (_item == null) { _statement.bindNull(_argIndex); } else {"
    text += "_statement.bindLong(_argIndex, _item);"
    if kind == "Long":
        text += "}"
    text += "_argIndex++;}"
    if method == "search":
        text += "_argIndex = 7 + _inputSize; _statement.bindLong(_argIndex, limit);"
        text += "_argIndex = 8 + _inputSize; _statement.bindLong(_argIndex, offset);"
    return text + "return CoroutinesRoom.execute(__db, false, _cancellationSignal, _callable);"


class CategoryBindTests(unittest.TestCase):
    def parse(self, method, text):
        return category_bind_shape(text, "_statement", "_argIndex", "_inputSize", method)

    def test_primitive_exact_all_three(self):
        shapes = {m: self.parse(m, body(m)) for m in METHODS}
        self.assertEqual(require_same_category_shapes(shapes), "PRIMITIVE_LONG")

    def test_boxed_exact_null_guard_all_three(self):
        shapes = {m: self.parse(m, body(m, "Long")) for m in METHODS}
        self.assertEqual(require_same_category_shapes(shapes), "BOXED_LONG_EXACT_NULL_GUARD")

    def test_wrong_start_slot_and_type_refused(self):
        for mutated in (
            body("countUsedUp").replace("_argIndex = 6;", "_argIndex = 7;"),
            body("countUsedUp").replace("_argIndex = 5;", "_argIndex = 4;"),
            body("countUsedUp").replace("long _item", "int _item"),
            body("countUsedUp").replace("long _item", "Integer _item"),
        ):
            with self.assertRaises(CategoryBindRefused):
                self.parse("countUsedUp", mutated)

    def test_wrong_statement_slot_or_item_refused(self):
        base = body("countUsedUp")
        for mutated in (
            base.replace("_statement.bindLong(_argIndex, _item)", "_other.bindLong(_argIndex, _item)"),
            base.replace("_statement.bindLong(_argIndex, _item)", "_statement.bindLong(otherIndex, _item)"),
            base.replace("_statement.bindLong(_argIndex, _item)", "_statement.bindLong(_argIndex, otherValue)"),
        ):
            with self.assertRaises(CategoryBindRefused):
                self.parse("countUsedUp", mutated)

    def test_extra_statement_and_double_increment_refused(self):
        base = body("countUsedUp")
        for mutated in (
            base.replace("_argIndex++;", "other(); _argIndex++;"),
            base.replace("_argIndex++;", "_argIndex++; _argIndex++;"),
            base.replace("_argIndex++;", "_argIndex += 1;"),
        ):
            with self.assertRaises(CategoryBindRefused):
                self.parse("countUsedUp", mutated)

    def test_boxed_unknown_or_missing_guard_refused(self):
        for mutated in (
            body("countUsedUp").replace("long _item", "Long _item"),
            body("countUsedUp", "Long").replace("_item == null", "_item != null"),
            body("countUsedUp", "Long").replace("bindNull(_argIndex)", "bindNull(otherIndex)"),
        ):
            with self.assertRaises(CategoryBindRefused):
                self.parse("countUsedUp", mutated)

    def test_trailing_bind_or_slot_use_refused(self):
        base = body("countUsedUp")
        for extra in ("_argIndex++;", "_statement.bindLong(_argIndex, 5);",
                      "_statement.bindNull(2);", "consume(categoryIds);"):
            with self.assertRaises(CategoryBindRefused):
                self.parse("countUsedUp", base.replace("return CoroutinesRoom", extra + "return CoroutinesRoom"))
        with self.assertRaises(CategoryBindRefused):
            self.parse("search", body("search").replace("8 + _inputSize", "7 + _inputSize"))

    def test_duplicate_or_missing_category_loop_refused(self):
        base = body("countUsedUp")
        for mutated in (
            "for (long _other : categoryIds) {} " + base,
            base.replace("categoryIds)", "otherIds)"),
            base.replace("filterCat);", "otherFlag);"),
        ):
            with self.assertRaises(CategoryBindRefused):
                self.parse("countUsedUp", mutated)

    def test_cross_method_shape_mismatch_and_missing_refused(self):
        for shapes in (
            {"search": "PRIMITIVE_LONG", "listUsedUp": "PRIMITIVE_LONG",
             "countUsedUp": "BOXED_LONG_EXACT_NULL_GUARD"},
            {"search": "PRIMITIVE_LONG", "countUsedUp": "PRIMITIVE_LONG"},
        ):
            with self.assertRaises(CategoryBindRefused):
                require_same_category_shapes(shapes)


if __name__ == "__main__":
    expected = [
        "test_primitive_exact_all_three", "test_boxed_exact_null_guard_all_three",
        "test_wrong_start_slot_and_type_refused", "test_wrong_statement_slot_or_item_refused",
        "test_extra_statement_and_double_increment_refused", "test_boxed_unknown_or_missing_guard_refused",
        "test_trailing_bind_or_slot_use_refused", "test_duplicate_or_missing_category_loop_refused",
        "test_cross_method_shape_mismatch_and_missing_refused",
    ]
    discovered = unittest.defaultTestLoader.getTestCaseNames(CategoryBindTests)
    if len(discovered) != 9 or len(expected) != 9 or set(discovered) != set(expected):
        raise SystemExit("category_bind_parser_method_set")
    suite = unittest.TestSuite(CategoryBindTests(name) for name in expected)
    result = unittest.TextTestRunner(verbosity=2).run(suite)
    if result.testsRun != 9 or not result.wasSuccessful() or result.skipped:
        raise SystemExit("category_bind_parser_tests")
    print("QA_USED_UP_COUNT_CATEGORY_BIND_PARSER_TESTS=9:0:0:0")
