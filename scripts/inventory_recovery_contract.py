"""Offline v1 recovery snapshot contract prototype. No DB, I/O or app integration."""
import hashlib
import json
import math
import re
import struct
from collections import Counter

FORMAT = "inventoryledger.logical-recovery"
FORMAT_VERSION = 1
ROOM_SCHEMA = 4
MAX_BYTES = 8 * 1024 * 1024
MAX_ROWS = 100_000
MAX_TEXT_BYTES = 65_536
MAX_DEPTH = 12
LONG_MIN, LONG_MAX = -(1 << 63), (1 << 63) - 1
INT_MIN, INT_MAX = -(1 << 31), (1 << 31) - 1
TABLES = {
    "category": {"id":"id","name":"text","parent_id":"id?","depth":"int","source":"text",
                 "icon":"text?","sort":"int","created_at":"long"},
    "item": {"id":"id","name":"text","spec":"text","unit":"text","barcode":"text?",
             "category_id":"id?","quantity":"real","low_threshold":"real","image_uri":"text?",
             "note":"text?","expiry_enabled":"bool","production_date":"long?",
             "shelf_life_days":"int?","created_at":"long","updated_at":"long","deleted_at":"long?"},
    "stock_record": {"id":"id","item_id":"id","type":"text","delta":"real","before_qty":"real",
                     "after_qty":"real","batch_id":"text?","reason":"text?","note":"text?",
                     "reverted_by":"id?","created_at":"long"},
    "category_rule": {"id":"id","token":"text","category_id":"id","weight":"real","source":"text",
                      "hit_count":"int","updated_at":"long"},
    "form_memo": {"key":"text","value":"text","updated_at":"long"},
    "barcode_memo": {"id":"id","barcode":"text","name":"text","brand":"text?","spec":"text?",
                     "category_id":"id?","hit_count":"int","source":"text","updated_at":"long"},
}
AUTO = tuple(n for n in TABLES if n != "form_memo")

class InvalidSnapshot(ValueError):
    """Fixed error code without field contents."""

def require(condition, code):
    if not condition:
        raise InvalidSnapshot(code)

def fields(o, keys):
    require(type(o) is dict and set(o) == set(keys), "fields")

def long_value(v):
    require(type(v) is str and len(v) <= 20 and re.fullmatch(r"0|-?[1-9][0-9]*", v), "long")
    n = int(v)
    require(LONG_MIN <= n <= LONG_MAX, "long_range")
    return n

def real_bits(value):
    require(type(value) is float and math.isfinite(value), "real")
    return struct.pack(">d", value).hex()

def real_value(v):
    require(type(v) is str and re.fullmatch(r"[0-9a-f]{16}", v), "real")
    n = struct.unpack(">d", bytes.fromhex(v))[0]
    require(math.isfinite(n), "real_finite")
    return n

def text_value(v):
    require(type(v) is str, "text")
    try:
        n = len(v.encode("utf-8"))
    except UnicodeError:
        raise InvalidSnapshot("utf8") from None
    require(n <= MAX_TEXT_BYTES, "text_limit")

def value(v, kind):
    if kind.endswith("?"):
        if v is None:
            return
        kind = kind[:-1]
    if kind == "id":
        require(long_value(v) > 0, "id")
    elif kind == "long":
        long_value(v)
    elif kind == "int":
        require(type(v) is int and INT_MIN <= v <= INT_MAX, "int")
    elif kind == "real":
        real_value(v)
    elif kind == "text":
        text_value(v)
    elif kind == "bool":
        require(type(v) is bool, "bool")
    else:
        raise AssertionError(kind)

def canonical(p):
    # All SQLite REALs are exact big-endian binary64 hex strings, no JSON floats.
    # Standard JSON minimal escapes, Unicode emitted as UTF-8, keys sorted by
    # Unicode code point, no whitespace, no BOM; integer metadata in decimal.
    try:
        enc = json.JSONEncoder(ensure_ascii=False, sort_keys=True, separators=(",",":"),
                               allow_nan=False)
        buf = bytearray()
        for piece in enc.iterencode(p):
            b = piece.encode("utf-8")
            require(len(buf) + len(b) <= MAX_BYTES, "byte_limit")
            buf.extend(b)
        return bytes(buf)
    except InvalidSnapshot:
        raise
    except (TypeError, ValueError, UnicodeError, RecursionError):
        raise InvalidSnapshot("canonical") from None

def strict_pairs(pairs):
    out = {}
    for k,v in pairs:
        require(k not in out, "duplicate_key")
        out[k] = v
    return out

def bad_number(_):
    raise InvalidSnapshot("json_number")

def json_integer(s):
    require(len(s) <= 20, "json_int_limit")
    return int(s)

def lexical_depth(raw):
    # Bound nesting before json.loads; quote/escape scanner, not a parser.
    depth = 0
    in_quote = escaped = False
    for c in raw:
        if in_quote:
            if escaped:
                escaped = False
            elif c == 92:
                escaped = True
            elif c == 34:
                in_quote = False
        elif c == 34:
            in_quote = True
        elif c in (91,123):
            depth += 1
            require(depth <= MAX_DEPTH, "depth_limit")
        elif c in (93,125):
            depth -= 1
            require(depth >= 0, "json_shape")

def check_cycles(edges, code):
    # Iterative, O(n), avoids recursion or adversarial long chains.
    done = set()
    for node in edges:
        seen = set()
        cur = node
        while cur in edges and cur not in done:
            require(cur not in seen, code)
            seen.add(cur)
            cur = edges[cur]
        done.update(seen)

def validate_payload(p):
    fields(p, {"format","format_version","room_schema","created_at","app_version",
               "counts","sequences","tables"})
    require(p["format"] == FORMAT and type(p["format"]) is str, "format")
    require(type(p["format_version"]) is int and p["format_version"] == FORMAT_VERSION, "version")
    require(type(p["room_schema"]) is int and p["room_schema"] == ROOM_SCHEMA, "schema")
    long_value(p["created_at"])
    text_value(p["app_version"])
    require(bool(p["app_version"].strip()), "app_version")
    fields(p["tables"], TABLES)
    fields(p["counts"], TABLES)
    fields(p["sequences"], AUTO)
    total = 0
    by = {}
    for name, schema in TABLES.items():
        rows = p["tables"][name]
        require(type(rows) is list, "rows")
        total += len(rows)
        require(total <= MAX_ROWS, "rows_limit")
        count = p["counts"][name]
        require(type(count) is int and count == len(rows), "row_count")
        index = {}
        key = "key" if name == "form_memo" else "id"
        prev = None
        for row in rows:
            fields(row, schema)
            for col, kind in schema.items():
                value(row[col], kind)
            k = row[key]
            order = k if key == "key" else long_value(k)
            require(k not in index, "duplicate_primary")
            require(prev is None or prev < order, "row_order")
            index[k] = row
            prev = order
        by[name] = index
        if name in AUTO:
            high = long_value(p["sequences"][name])
            require(high >= max((long_value(x) for x in index), default=0), "sequence")
    categories, items, records = by["category"], by["item"], by["stock_record"]
    warnings = Counter()
    category_edges = {}
    unique_cat = set()
    for k,row in categories.items():
        parent = row["parent_id"]
        # Actual SQLite unique index allows duplicate names when parent_id IS NULL.
        if parent is not None:
            require(parent in categories, "missing_category_parent")
            category_edges[k] = parent
            u = (parent, row["name"])
            require(u not in unique_cat, "unique_category")
            unique_cat.add(u)
        else:
            if row["depth"] != 1:
                warnings["category_depth_mismatch"] += 1
        require(1 <= row["depth"] <= 3, "category_depth")
        if parent is not None and row["depth"] != categories[parent]["depth"] + 1:
            warnings["category_depth_mismatch"] += 1
    check_cycles(category_edges, "category_cycle")
    # Enforce the actual supported tree depth, even if stored depth is inconsistent.
    for k in categories:
        cur, depth = k, 1
        while cur in category_edges:
            cur = category_edges[cur]
            depth += 1
            require(depth <= 3, "category_tree_depth")
    for name,col in (("category_rule","token"),("barcode_memo","barcode")):
        seen = set()
        for row in by[name].values():
            require(row[col] not in seen, "unique_" + name)
            seen.add(row[col])
    # Legacy category deletes can leave stale advisory references. Keep them;
    # expose only counts by source, never IDs, names or notes.
    for name in ("item","category_rule","barcode_memo"):
        for row in by[name].values():
            ref = row["category_id"]
            if ref is not None and ref not in categories:
                warnings["stale_" + name + "_category"] += 1
    memo = by["form_memo"].get("last_category_id")
    if memo is not None and memo["value"] not in categories:
        warnings["stale_last_category"] += 1
    rev_edges = {}
    for k,row in records.items():
        require(row["item_id"] in items, "missing_record_item")
        require(row["type"] in ("IN","OUT","ADJUST"), "record_type")
        ref = row["reverted_by"]
        if ref is not None:
            require(ref in records and records[ref]["item_id"] == row["item_id"], "bad_revert_link")
            rev_edges[k] = ref
        # Never infer validity from delta sums; InventoryService rounds quantity.
        if real_value(row["before_qty"]) < 0 or real_value(row["after_qty"]) < 0:
            warnings["negative_record_balance"] += 1
    check_cycles(rev_edges, "revert_cycle")
    for row in items.values():
        if row["image_uri"] is not None:
            warnings["opaque_image_uri"] += 1
        if real_value(row["quantity"]) < 0:
            warnings["negative_item_quantity"] += 1
        if row["expiry_enabled"] and (row["production_date"] is None
               or row["shelf_life_days"] is None or row["shelf_life_days"] <= 0):
            warnings["incomplete_expiry"] += 1
    return dict(sorted(warnings.items()))

def restore_preflight(p):
    """Conservative offline quarantine report, NOT permission to restore.
    Preserve accepted payload byte-for-byte; never normalize an anomaly.
    A future implementation must still verify actual Room and its migrations.
    """
    warnings = validate_payload(p)
    blocked = Counter()
    tables = p["tables"]
    category_ids = {row["id"] for row in tables["category"]}
    high = long_value(p["sequences"]["category"])
    for name in ("item", "category_rule", "barcode_memo"):
        for row in tables[name]:
            ref = row["category_id"]
            if ref is not None and ref not in category_ids and long_value(ref) > high:
                blocked["future_category_binding_" + name] += 1
    memos = {row["key"]:row["value"] for row in tables["form_memo"]}
    last = memos.get("last_category_id")
    if last is not None:
        try:
            n = long_value(last)
            require(n > 0, "id")
        except InvalidSnapshot:
            blocked["unsupported_last_category_memo"] += 1
        else:
            if last not in category_ids and n > high:
                blocked["future_category_binding_last_memo"] += 1
    for name in AUTO:
        if long_value(p["sequences"][name]) == LONG_MAX:
            blocked["exhausted_sequence_" + name] += 1
    # SeedData.ensureSeeded skips writes only with the expected seed version.
    # Refuse noncanonical or unknown values rather than guess Kotlin parsing.
    if memos.get("seed_version") != "2":
        blocked["unsupported_seed_version"] += 1
    threshold = memos.get("default_low_threshold")
    if threshold is not None:
        # Kotlin parses Java-style doubles, including NaN/Infinity and
        # hexadecimal forms. Only allow a small finite decimal subset here;
        # quarantine anything else, even if the app currently falls back to 0.
        ok = len(threshold) <= 64 and re.fullmatch(
            r"[+-]?(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)(?:[eE][+-]?[0-9]+)?", threshold)
        if not ok:
            blocked["unsupported_default_threshold"] += 1
        else:
            n = float(threshold)
            if not math.isfinite(n) or n < 0:
                blocked["unsupported_default_threshold"] += 1
    for key in ("category_depth_mismatch","negative_record_balance",
                "negative_item_quantity","incomplete_expiry"):
        if key in warnings:
            blocked[key] += warnings[key]
    return {"blocked_by_contract": bool(blocked),
            "blockers": dict(sorted(blocked.items())), "warnings": warnings}

def encode_snapshot(p):
    validate_payload(p)
    digest = hashlib.sha256(canonical(p)).hexdigest()
    raw = canonical({"payload":p,"sha256":digest})
    require(len(raw) <= MAX_BYTES, "byte_limit")
    return raw

def decode_snapshot(raw):
    require(type(raw) is bytes and 0 < len(raw) <= MAX_BYTES, "byte_limit")
    lexical_depth(raw)
    try:
        envelope = json.loads(raw.decode("utf-8"), object_pairs_hook=strict_pairs,
                              parse_float=bad_number, parse_constant=bad_number,
                              parse_int=json_integer)
    except InvalidSnapshot:
        raise
    except (UnicodeError, ValueError, RecursionError):
        raise InvalidSnapshot("json") from None
    fields(envelope, {"payload","sha256"})
    digest = envelope["sha256"]
    require(type(digest) is str and re.fullmatch(r"[0-9a-f]{64}", digest), "digest_shape")
    warnings = validate_payload(envelope["payload"])
    require(hashlib.sha256(canonical(envelope["payload"])).hexdigest() == digest, "digest")
    return envelope["payload"], warnings
