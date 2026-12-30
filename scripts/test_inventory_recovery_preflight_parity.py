"""Independent synthetic v1 oracle cases mirrored by RecoveryPreflightV1Test.

No database or real inventory access; the only input is the checked-in
synthetic contract fixture. This does not implement or authorize restoration.
"""
import copy
import pathlib
import unittest

from inventory_recovery_contract import (
    LONG_MAX, decode_snapshot, encode_snapshot, real_bits, restore_preflight,
)

FIXTURE = pathlib.Path(__file__).resolve().with_name("recovery_contract_fixture_v1.json")
BASE_WARNINGS = {
    "opaque_image_uri": 1,
    "stale_barcode_memo_category": 1,
    "stale_category_rule_category": 1,
    "stale_item_category": 1,
    "stale_last_category": 1,
}


def sample():
    return decode_snapshot(FIXTURE.read_bytes())[0]


def memo(payload, key, value):
    rows = payload["tables"]["form_memo"]
    rows[:] = [row for row in rows if row["key"] != key]
    if value is not None:
        rows.append({"key": key, "value": value, "updated_at": payload["created_at"]})
    rows.sort(key=lambda row: row["key"])
    payload["counts"]["form_memo"] = len(rows)
    return payload


class RecoveryPreflightParityOracleTest(unittest.TestCase):
    def check_report(self, payload, blockers, warnings=BASE_WARNINGS):
        before = copy.deepcopy(payload)
        encoded_before = encode_snapshot(payload)
        report = restore_preflight(payload)
        self.assertEqual(blockers, report["blockers"])
        self.assertEqual(warnings, report["warnings"])
        self.assertEqual(sorted(blockers), list(report["blockers"]))
        self.assertEqual(sorted(warnings), list(report["warnings"]))
        self.assertEqual(payload, before)
        self.assertEqual(encoded_before, encode_snapshot(payload))
        self.assertEqual(payload, decode_snapshot(encoded_before)[0])

    def test_exact_fixture_and_future_bindings(self):
        p = sample()
        self.check_report(p, {})
        p["sequences"]["category"] = "3"
        self.check_report(p, {
            "future_category_binding_item": 1,
            "future_category_binding_category_rule": 1,
            "future_category_binding_barcode_memo": 1,
            "future_category_binding_last_memo": 1,
        })
        p["sequences"]["category"] = "77"
        self.check_report(p, {})

    def test_exhausted_sequences(self):
        names = ("category", "item", "stock_record", "category_rule", "barcode_memo")
        for name in names:
            p = sample()
            p["sequences"][name] = str(LONG_MAX)
            self.check_report(p, {"exhausted_sequence_" + name: 1})
        p = sample()
        for name in names:
            p["sequences"][name] = str(LONG_MAX)
        self.check_report(p, {"exhausted_sequence_" + name: 1 for name in names})

    def test_seed_and_threshold_memos(self):
        for value in (None, "1", "02", "garbage", "3", "2147483648", "+2", " 2", "2 ", "２"):
            self.check_report(memo(sample(), "seed_version", value), {"unsupported_seed_version": 1})
        self.check_report(memo(sample(), "seed_version", "2"), {})
        for value in ("NaN", "+NaN", "Infinity", "-Infinity", "1e999", "0x1.0p1024",
                      "garbage", "-1", " 2 ", "1_000", "1f", "１", "1\u0085", "", "0" * 65):
            self.check_report(memo(sample(), "default_low_threshold", value), {"unsupported_default_threshold": 1})
        for value in ("0", "-0.0", "2.5", "1e-3", "+2", "1.", ".5", "1E+2",
                      "0" * 64, "1e-999", "-1e-999", None):
            self.check_report(memo(sample(), "default_low_threshold", value), {})

    def test_last_category_memo(self):
        for value in ("099", "0", "-1", "+1", " 1", "1 ", "１", "9223372036854775808", ""):
            self.check_report(memo(sample(), "last_category_id", value), {"unsupported_last_category_memo": 1})
        no_last_warning = {k: v for k, v in BASE_WARNINGS.items() if k != "stale_last_category"}
        self.check_report(memo(sample(), "last_category_id", "1"), {}, no_last_warning)
        self.check_report(memo(sample(), "last_category_id", "77"), {})
        self.check_report(memo(sample(), "last_category_id", "78"), {"future_category_binding_last_memo": 1})
        self.check_report(memo(sample(), "last_category_id", None), {}, no_last_warning)

    def test_combined_quarantine_warnings_and_signed_zero(self):
        p = sample()
        tables = p["tables"]
        next(row for row in tables["category"] if row["id"] == "1")["depth"] = 2
        first, second = tables["item"]
        first.update(quantity=real_bits(-1.0), expiry_enabled=True, production_date=None, shelf_life_days=0)
        second.update(quantity=real_bits(-2.0), expiry_enabled=False, production_date=None, shelf_life_days=None)
        tables["stock_record"][0].update(before_qty=real_bits(-1.0), after_qty=real_bits(-2.0))
        tables["stock_record"][1].update(after_qty=real_bits(-1.0))
        both = {
            "category_depth_mismatch": 2,
            "negative_item_quantity": 2,
            "negative_record_balance": 2,
            "incomplete_expiry": 1,
        }
        self.check_report(p, both, {**BASE_WARNINGS, **both})
        p = sample()
        for row in p["tables"]["item"]:
            row.update(quantity=real_bits(-0.0), image_uri="", expiry_enabled=False)
        for row in p["tables"]["stock_record"]:
            row.update(before_qty=real_bits(-0.0), after_qty=real_bits(-0.0))
        self.check_report(p, {}, {**BASE_WARNINGS, "opaque_image_uri": 2})

    def test_empty_payload_still_checks_seed(self):
        p = sample()
        p["created_at"] = "0"
        p["app_version"] = "synthetic"
        for name in p["tables"]:
            p["tables"][name] = []
            p["counts"][name] = 0
        for name in p["sequences"]:
            p["sequences"][name] = "0"
        self.check_report(p, {"unsupported_seed_version": 1}, {})
        self.check_report(memo(p, "seed_version", "2"), {}, {})


if __name__ == "__main__":
    unittest.main(verbosity=2)
