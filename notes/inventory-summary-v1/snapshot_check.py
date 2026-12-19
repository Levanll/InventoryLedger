"""Synthetic SQLite checks for two proposed source projections. Never opens an app DB."""

import math
import sqlite3
import tempfile
import unittest
from contextlib import closing
from pathlib import Path

BASE = Path(__file__).resolve().parent
STOCK = (BASE / "stock-source.sql").read_text(encoding="utf-8")
CATEGORIES = (BASE / "category-source.sql").read_text(encoding="utf-8")
UPPER = 9_007_199_254_740_991
DAY_MS = 86_400_000


def read_rows(db, after_first_select=lambda: None):
    if db.in_transaction:
        raise ValueError("The caller must not supply an active transaction")
    db.execute("PRAGMA query_only = ON")
    db.execute("BEGIN")
    try:
        rows = db.execute(STOCK).fetchall()
        after_first_select()
        categories = db.execute(CATEGORIES).fetchall()
        for _, _, _, quantity, _, expiry in rows:
            if not math.isfinite(quantity) or quantity <= 0:
                raise ValueError("Invalid quantity")
            # SQLite converts overflowing integer arithmetic to REAL. Do not truncate it.
            if expiry is not None and (type(expiry) is not int or abs(expiry) > UPPER):
                raise ValueError("Invalid expiry instant")
        return rows, categories
    finally:
        db.rollback()  # Read-only; release the SQLite snapshot even on failure.


def create_fixture(db):
    db.executescript("""
        CREATE TABLE item(
            id INTEGER PRIMARY KEY, name TEXT NOT NULL, spec TEXT NOT NULL,
            unit TEXT NOT NULL, quantity REAL NOT NULL, category_id INTEGER,
            expiry_enabled INTEGER NOT NULL, production_date INTEGER,
            shelf_life_days INTEGER, deleted_at INTEGER,
            note TEXT, barcode TEXT, image_uri TEXT
        );
        CREATE TABLE category(
            id INTEGER PRIMARY KEY, name TEXT NOT NULL, parent_id INTEGER, icon TEXT
        );
        INSERT INTO category VALUES (5, 'Synthetic root', NULL, 'not in projection');
        INSERT INTO category VALUES (6, 'Synthetic leaf', 5, NULL);
        INSERT INTO item VALUES
            (1, 'Milk', '', 'L', 1.25, 6, 1, 0, 2, NULL, 'private', 'hidden', 'secret'),
            (2, 'Milk', '', 'L', 1.25, 6, 1, 0, 2, NULL, NULL, NULL, NULL),
            (3, 'Missing production date', '', 'each', 2, NULL, 1, NULL, 2, NULL, NULL, NULL, NULL),
            (4, 'Disabled', '', 'each', 2, NULL, 0, 0, 2, NULL, NULL, NULL, NULL),
            (5, 'Missing shelf life', '', 'each', 2, NULL, 1, 0, NULL, NULL, NULL, NULL, NULL),
            (6, 'Old', '', 'each', 1, NULL, 1, -172800000, 1, NULL, NULL, NULL, NULL),
            (7, 'Zero', '', 'each', 0, NULL, 0, NULL, NULL, NULL, NULL, NULL, NULL),
            (8, 'Negative', '', 'each', -1, NULL, 0, NULL, NULL, NULL, NULL, NULL, NULL),
            (9, 'Deleted', '', 'each', 5, NULL, 0, NULL, NULL, 12, NULL, NULL, NULL);
    """)


class SnapshotCheck(unittest.TestCase):
    def test_allowlist_positive_rows_and_effective_expiry(self):
        with closing(sqlite3.connect(":memory:")) as db:
            create_fixture(db)
            self.assertEqual(
                [c[0] for c in db.execute(STOCK).description],
                ["name", "spec", "unit", "quantity", "categoryId", "expiryAtEpochMillis"],
            )
            self.assertEqual(
                [c[0] for c in db.execute(CATEGORIES).description], ["id", "name", "parentId"]
            )
            self.assertEqual(
                read_rows(db),
                ([
                    ("Milk", "", "L", 1.25, 6, 2 * DAY_MS),
                    ("Milk", "", "L", 1.25, 6, 2 * DAY_MS),
                    ("Missing production date", "", "each", 2.0, None, None),
                    ("Disabled", "", "each", 2.0, None, None),
                    ("Missing shelf life", "", "each", 2.0, None, None),
                    ("Old", "", "each", 1.0, None, -DAY_MS),
                ], [(5, "Synthetic root", None), (6, "Synthetic leaf", 5)]),
            )
            self.assertEqual(db.execute("SELECT count(*) FROM item").fetchone()[0], 9)
            with self.assertRaisesRegex(sqlite3.OperationalError, "readonly"):
                db.execute("DELETE FROM item")

    def test_same_snapshot_after_concurrent_commit(self):
        with tempfile.TemporaryDirectory(prefix="inventory-summary-synthetic-") as scratch:
            path = Path(scratch) / "synthetic.sqlite"
            with closing(sqlite3.connect(path)) as writer, closing(sqlite3.connect(path)) as reader:
                self.assertEqual(writer.execute("PRAGMA journal_mode = WAL").fetchone()[0], "wal")
                create_fixture(writer)

                def commit_new_quantity_and_category():
                    with writer:
                        writer.execute("UPDATE item SET quantity = 3.5 WHERE id = 1")
                        writer.execute("UPDATE category SET name = 'Renamed' WHERE id = 6")

                stock, category = read_rows(reader, commit_new_quantity_and_category)
                self.assertEqual((stock[0][3], category[1][1]), (1.25, "Synthetic leaf"))
                stock, category = read_rows(reader)
                self.assertEqual((stock[0][3], category[1][1]), (3.5, "Renamed"))
                self.assertFalse(reader.in_transaction)

    def test_reject_invalid_numeric_values_and_finish_read_transaction(self):
        for set_clause, params, message in [
            ("quantity = ?", (float("inf"),), "Invalid quantity"),
            ("production_date = ?", (UPPER - 2 * DAY_MS + 1,), "Invalid expiry instant"),
            ("production_date = ?", (-(2**63),), "Invalid expiry instant"),
            ("production_date = ?", (2**63 - 1,), "Invalid expiry instant"),
        ]:
            with self.subTest(set_clause=set_clause, params=params):
                with closing(sqlite3.connect(":memory:")) as db:
                    create_fixture(db)
                    db.execute(f"UPDATE item SET {set_clause} WHERE id = 1", params)
                    db.commit()
                    with self.assertRaisesRegex(ValueError, message):
                        read_rows(db)
                    self.assertFalse(db.in_transaction)
        with closing(sqlite3.connect(":memory:")) as db:
            create_fixture(db)
            db.execute("UPDATE item SET production_date = ? WHERE id = 1", (UPPER - 2 * DAY_MS,))
            db.commit()
            self.assertEqual(read_rows(db)[0][0][-1], UPPER)

    def test_does_not_end_callers_transaction(self):
        with closing(sqlite3.connect(":memory:")) as db:
            create_fixture(db)
            db.execute("BEGIN")
            with self.assertRaisesRegex(ValueError, "active transaction"):
                read_rows(db)
            self.assertTrue(db.in_transaction)


if __name__ == "__main__":
    unittest.main()
