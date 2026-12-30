"""Synthetic SQLite oracle for the expiry-review Stage A candidate policy.

In-memory fixtures only. This is NOT Android/Room provider evidence and
does not read or modify an application database. Date arithmetic uses Python
integers with explicit signed-64 checks to independently check Kotlin's
checked Math operations and the existing SQLite whole-day rule.
"""
import decimal
import math
import sqlite3
import unittest

DAY = 86_400_000
NOW = 1_760_000_000_000
MIN = -(1 << 63)
MAX = (1 << 63) - 1
CAP = 500
FIELD = 4096
TOTAL = 1024 * 1024

SCHEMA = """
CREATE TABLE item (
 id INTEGER PRIMARY KEY, name TEXT NOT NULL, spec TEXT NOT NULL, unit TEXT NOT NULL,
 quantity REAL NOT NULL, expiry_enabled INTEGER NOT NULL,
 production_date INTEGER, shelf_life_days INTEGER, deleted_at INTEGER
)
"""

# The current business predicate, only compared on valid ordinary values.
LEGACY = """
SELECT id FROM item WHERE deleted_at IS NULL AND quantity > 0
 AND expiry_enabled = 1 AND production_date IS NOT NULL AND shelf_life_days IS NOT NULL
 AND ((production_date + shelf_life_days * 86400000 - ?) / 86400000) <= 7
 ORDER BY id
"""

CANDIDATES = """
SELECT CASE WHEN typeof(id)='integer' THEN id END,
 CASE WHEN typeof(name)='text' AND length(CAST(name AS BLOB)) <= ? THEN CAST(name AS BLOB) END,
 CASE WHEN typeof(spec)='text' AND length(CAST(spec AS BLOB)) <= ? THEN CAST(spec AS BLOB) END,
 CASE WHEN typeof(unit)='text' AND length(CAST(unit AS BLOB)) <= ? THEN CAST(unit AS BLOB) END,
 CASE WHEN typeof(quantity) IN ('integer','real') THEN quantity END,
 CASE WHEN typeof(expiry_enabled)='integer' THEN expiry_enabled END,
 CASE WHEN typeof(production_date)='integer' THEN production_date END,
 CASE WHEN typeof(shelf_life_days)='integer' THEN shelf_life_days END
FROM item
WHERE deleted_at IS NULL
 AND CASE WHEN typeof(expiry_enabled)='integer' AND expiry_enabled=0 THEN 0 ELSE 1 END=1
 AND CASE WHEN typeof(quantity) IN ('integer','real') AND quantity=0 THEN 0 ELSE 1 END=1
ORDER BY id ASC LIMIT ?
"""


def checked_timing(production, shelf, as_of):
    if type(production) is not int or type(shelf) is not int or not 1 <= shelf <= 36500:
        return None
    expiry = production + shelf * DAY
    if not MIN <= expiry <= MAX:
        return None
    elapsed = abs(expiry - as_of)
    if elapsed > MAX:
        return None
    days = elapsed // DAY
    band = ("EXPIRED" if expiry < as_of else "URGENT" if days <= 3
            else "SOON" if days <= 7 else "OUTSIDE_WINDOW")
    return expiry, days, band


def cents(value):
    # These fixture values are ordinary exact decimal cases, not an exhaustive
    # cross-language shortest-REAL-formatting oracle.
    if type(value) not in (int, float) or not math.isfinite(value):
        return None
    scaled = decimal.Decimal(str(value)) * 100
    if scaled != scaled.to_integral_value() or not 0 < scaled <= MAX:
        return None
    return int(scaled)


def observe(db, as_of=NOW):
    changes = db.total_changes
    rows = db.execute(CANDIDATES, (FIELD, FIELD, FIELD, CAP + 1)).fetchall()
    if len(rows) > CAP:
        return "TooManyConfigured", ()
    total = 0
    found = []
    previous = 0
    for ident, name, spec, unit, quantity, enabled, production, shelf in rows:
        if type(ident) is not int or ident <= previous:
            return "Unsupported", ()
        previous = ident
        fields = (name, spec, unit)
        if any(type(value) is not bytes or len(value) > FIELD for value in fields):
            return "Unsupported", ()
        try:
            text = tuple(value.decode("utf-8", errors="strict") for value in fields)
        except UnicodeError:
            return "Unsupported", ()
        # Fixture blank checks use ASCII only; not a Unicode whitespace parity claim.
        if not text[0].strip() or not text[2].strip():
            return "Unsupported", ()
        total += sum(map(len, fields))
        if total > TOTAL:
            return "TooMuchText", ()
        quantity_cents = cents(quantity)
        if quantity_cents is None or type(enabled) is not int or enabled != 1:
            return "Unsupported", ()
        timing = checked_timing(production, shelf, as_of)
        if timing is None:
            return "Unsupported", ()
        expiry, days, band = timing
        if band != "OUTSIDE_WINDOW":
            found.append((ident, expiry, days, band, quantity_cents))
    assert db.total_changes == changes, "oracle read mutated synthetic DB"
    return "Ready", tuple(sorted(found, key=lambda row: (row[1], row[0])))


class ExpiryReviewSqliteOracleTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.execute(SCHEMA)

    def add(self, ident, *, delta=0, quantity=1.25, enabled=1, production=None,
            shelf=1, deleted=None, name="QA", spec="", unit="件"):
        if production is None:
            production = NOW + delta - DAY
        self.db.execute("INSERT INTO item VALUES (?,?,?,?,?,?,?,?,?)",
                        (ident, name, spec, unit, quantity, enabled, production, shelf, deleted))

    def test_valid_membership_order_and_subday_boundary_match_current_sql(self):
        self.add(1, delta=8 * DAY - 1)
        self.add(2, delta=-1)
        self.add(3, delta=0)
        self.add(4, delta=8 * DAY)
        self.add(5, delta=4 * DAY)
        self.add(6, delta=-1)
        self.add(7, delta=-DAY)
        self.add(8, delta=-DAY, enabled=0)
        self.add(9, delta=-DAY, quantity=0)
        self.add(10, delta=-DAY, deleted=1)
        kind, rows = observe(self.db)
        self.assertEqual("Ready", kind)
        self.assertEqual([7, 2, 6, 3, 5, 1], [row[0] for row in rows])
        self.assertEqual([1, 2, 3, 5, 6, 7],
                         [row[0] for row in self.db.execute(LEGACY, (NOW,))])
        self.assertEqual(["EXPIRED", "EXPIRED", "EXPIRED", "URGENT", "SOON", "SOON"],
                         [row[3] for row in rows])
        self.assertEqual([1, 0, 0, 0, 4, 7], [row[2] for row in rows])
        self.assertTrue(all(row[4] == 125 for row in rows))

    def test_exact_disabled_zero_and_deleted_exclusions_do_not_hide_invalid_candidates(self):
        self.add(1, enabled=0, quantity=b"invalid")
        self.add(2, enabled=2, quantity=0, shelf=-1)
        self.add(3, enabled=b"invalid", quantity=b"invalid", deleted=1)
        self.assertEqual(("Ready", ()), observe(self.db))
        self.add(4, enabled=2, delta=20 * DAY)
        self.assertEqual(("Unsupported", ()), observe(self.db))
        self.db.execute("DELETE FROM item WHERE id=4")
        self.add(5, quantity=-1, delta=20 * DAY)
        self.assertEqual(("Unsupported", ()), observe(self.db))

    def test_all_configured_candidates_are_validated_before_any_result(self):
        self.add(1, delta=-1)
        for column, value in (
            ("quantity", 0.001), ("quantity", b"bad"), ("expiry_enabled", "bad"),
            ("production_date", None), ("production_date", b"bad"),
            ("shelf_life_days", None), ("shelf_life_days", 1.5), ("shelf_life_days", 0),
            ("shelf_life_days", 36501), ("name", " "), ("unit", ""), ("spec", b"bad"),
        ):
            with self.subTest(column=column, value=value):
                self.add(2, delta=20 * DAY)
                # column is drawn only from the fixed synthetic list above.
                self.db.execute("UPDATE item SET " + column + "=? WHERE id=2", (value,))
                self.assertEqual(("Unsupported", ()), observe(self.db))
                self.db.execute("DELETE FROM item WHERE id=2")

    def test_configured_cap_counts_all_future_candidates_not_only_visible_needs(self):
        for ident in range(1, CAP + 1):
            self.add(ident, delta=20 * DAY)
        self.assertEqual(("Ready", ()), observe(self.db))
        self.add(CAP + 1, delta=20 * DAY, enabled=0)
        self.add(CAP + 2, delta=20 * DAY, quantity=0)
        self.assertEqual(("Ready", ()), observe(self.db))
        self.add(CAP + 3, delta=20 * DAY)
        self.assertEqual(("TooManyConfigured", ()), observe(self.db))

    def test_bounded_utf8_projection_and_total_before_result(self):
        self.add(1, delta=-1)
        self.add(2, delta=20 * DAY, name="X" * (FIELD + 1))
        self.assertEqual(("Unsupported", ()), observe(self.db))
        self.db.execute("UPDATE item SET name=CAST(X'80' AS TEXT) WHERE id=2")
        self.assertEqual(("Unsupported", ()), observe(self.db))
        self.db.execute("DELETE FROM item WHERE id=2")
        self.db.execute("DELETE FROM item WHERE id=1")
        text = "X" * FIELD
        for ident in range(1, 86):
            self.add(ident, delta=20 * DAY, name=text, spec=text, unit=text)
        self.assertEqual(("Ready", ()), observe(self.db))
        self.add(86, delta=20 * DAY, name=text, spec=text, unit=text)
        self.assertEqual(("TooMuchText", ()), observe(self.db))

    def test_checked_date_arithmetic_rejects_overflow_instead_of_sql_real_conversion(self):
        self.add(1, production=MAX - DAY + 1)
        self.assertEqual(("Unsupported", ()), observe(self.db))
        self.db.execute("UPDATE item SET production_date=? WHERE id=1", (MAX - DAY,))
        self.assertEqual(("Unsupported", ()), observe(self.db, -1))
        self.db.execute("UPDATE item SET production_date=? WHERE id=1", (MIN,))
        self.assertEqual(("Unsupported", ()), observe(self.db, MAX))
        self.assertEqual((MIN + DAY, 1, "URGENT"), checked_timing(MIN, 1, MIN))
        self.assertEqual((MAX, 0, "URGENT"), checked_timing(MAX - DAY, 1, MAX))


if __name__ == "__main__":
    unittest.main(verbosity=2)
