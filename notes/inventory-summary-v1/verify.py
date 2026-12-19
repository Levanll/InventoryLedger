"""Validate the proposed JSON format against synthetic examples (development only)."""

import copy
import json
import math
import unittest
from pathlib import Path

try:
    from jsonschema import Draft202012Validator
except ImportError as exc:
    raise SystemExit("Optional verifier dependency missing: install jsonschema (see contract.md).") from exc


HERE = Path(__file__).resolve().parent


def unique_members(pairs):
    result = {}
    for name, value in pairs:
        if name in result:
            raise ValueError(f"Repeated JSON member: {name}")
        result[name] = value
    return result


def finite_float(token):
    value = float(token)
    if not math.isfinite(value):
        raise ValueError(f"Non-finite JSON number: {token}")
    return value


def reject_constant(token):
    raise ValueError(f"Invalid JSON constant: {token}")


def strict_load(raw):
    return json.loads(
        raw.decode("utf-8"),
        object_pairs_hook=unique_members,
        parse_float=finite_float,
        parse_constant=reject_constant,
    )


def read_example(name):
    return strict_load((HERE / name).read_bytes())


class ContractTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        schema = read_example("inventory-summary-v1.schema.json")
        Draft202012Validator.check_schema(schema)
        cls.validator = Draft202012Validator(schema)
        cls.populated = read_example("example-populated.json")

    def test_valid_fixtures_and_round_trip(self):
        empty = read_example("example-empty.json")
        self.validator.validate(empty)
        self.assertEqual(empty["items"], [])
        self.validator.validate(self.populated)
        self.assertEqual(self.populated["items"][0]["spec"], '"示例"\\无糖')
        self.assertLess(self.populated["items"][2]["expiryAtEpochMillis"], 0)
        encoded = json.dumps(self.populated, ensure_ascii=False, allow_nan=False).encode("utf-8")
        self.assertEqual(strict_load(encoded), self.populated)

    def test_reject_unlisted_or_incorrect_item_fields(self):
        cases = [
            ("notes", "example"), ("note", "example"), ("barcode", "example"),
            ("imageUri", "content://example"), ("image_uri", "file://example"), ("id", 15),
            ("quantity", 0), ("quantity", -0.25), ("quantity", True), ("quantity", "1.25"),
            ("name", ""), ("unit", ""), ("categoryPath", ["a", "b", "c", "d"]),
            ("categoryPath", [""]), ("expiryAtEpochMillis", 2**53),
            ("expiryAtEpochMillis", -(2**53)), ("expiryAtEpochMillis", "tomorrow"),
            ("expiryAtEpochMillis", 1.5),
        ]
        for field, value in cases:
            with self.subTest(field=field, value=value):
                candidate = copy.deepcopy(self.populated)
                candidate["items"][0][field] = value
                self.assertFalse(self.validator.is_valid(candidate))

    def test_reject_unlisted_or_incorrect_root_fields(self):
        for field, value in [
            ("version", 2), ("version", True), ("format", "unrelated"),
            ("capturedAtEpochMillis", -1), ("capturedAtEpochMillis", 2**53), ("items", None),
            ("databaseDump", {}),
        ]:
            with self.subTest(field=field, value=value):
                self.assertFalse(self.validator.is_valid(dict(self.populated, **{field: value})))

    def test_reject_missing_fields(self):
        for field in self.populated:
            with self.subTest(level="root", field=field):
                self.assertFalse(self.validator.is_valid({
                    key: value for key, value in self.populated.items() if key != field
                }))
        for field in self.populated["items"][0]:
            with self.subTest(level="item", field=field):
                candidate = copy.deepcopy(self.populated)
                del candidate["items"][0][field]
                self.assertFalse(self.validator.is_valid(candidate))

    def test_reject_malformed_json(self):
        for raw in [
            b'{"quantity":NaN}', b'{"quantity":Infinity}', b'{"quantity":1e999}',
            b'{"version":1,"version":2}', b"\xef\xbb\xbf{}", b'{"a":"unterminated}',
            b'{"name":"\xff"}',
        ]:
            with self.subTest(raw=raw):
                with self.assertRaises(ValueError):
                    strict_load(raw)


if __name__ == "__main__":
    unittest.main()
