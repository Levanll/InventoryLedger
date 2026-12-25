"""Closed Room 2.6.1 Java category-list bind grammar for the three pinned ItemDao reads.

Source: AndroidX official release commit 04d99ffb15b386a8708eb883c780d45a3a5cece8.
QueryWriter bfc08174..., CollectionQueryParameterAdapter ee84b919...,
PrimitiveColumnTypeAdapter d1fe631b..., TypeAdapterStore 614b818a...,
KspType 8c0aeb16..., BoxedPrimitiveColumnTypeAdapter (explicit null branch).
The production Kotlin list element is non-null Long. If the Java adapter
uses a boxed loop, the only admitted alternate is its exact documented null
guard; that branch is not a claim that Kotlin inputs are nullable.
No generated code execution or raw generated text output.
"""
import re

METHODS = ("search", "listUsedUp", "countUsedUp")
IDENT = r"[A-Za-z_$][A-Za-z0-9_$]*"


class CategoryBindRefused(ValueError):
    pass


def require(ok, stage):
    if not ok:
        raise CategoryBindRefused(stage)


def category_bind_shape(body, statement, slot, dynamic_count, method):
    require(method in METHODS and 0 < len(body) <= 1024 * 1024,
            "category_method_bound")
    require(all(re.fullmatch(IDENT, v) is not None
                for v in (statement, slot, dynamic_count)) and
            len({statement, slot, dynamic_count}) == 3,
            "category_identifiers")
    stmt, index, size = map(re.escape, (statement, slot, dynamic_count))
    start = 6 if method == "countUsedUp" else 7
    flags = re.compile(
        r"\b" + index + r"\s*=\s*" + str(start - 1) +
        r"\s*;\s*" + stmt + r"\.bindLong\(\s*" + index +
        r"\s*,\s*filterCat\s*\)\s*;")
    matches = list(flags.finditer(body))
    require(len(matches) == 1, "category_flag_slot")
    tail = body[matches[0].end():]
    opening = re.match(
        r"\s*" + index + r"\s*=\s*" + str(start) +
        r"\s*;\s*for\s*\(\s*(long|Long)\s+(" + IDENT +
        r")\s*:\s*categoryIds\s*\)\s*\{\s*", tail)
    require(opening is not None, "category_loop_open")
    kind, item = opening.groups()
    require(item not in {statement, slot, dynamic_count, "categoryIds",
                         "filterCat", "escapedKeyword", "barcodeKeyword", "now",
                         "limit", "offset"}, "category_item_identifier")
    item = re.escape(item)
    bind = stmt + r"\.bindLong\(\s*" + index + r"\s*,\s*" + item + r"\s*\)\s*;"
    increment = r"\s*" + index + r"\s*\+\+\s*;\s*\}"
    if kind == "long":
        content = bind + increment
        shape = "PRIMITIVE_LONG"
    else:
        # Official BoxedPrimitiveColumnTypeAdapter emits exactly this guard;
        # no fallback to nullable containers, arbitrary casts, or extra work.
        content = (r"if\s*\(\s*" + item + r"\s*==\s*null\s*\)\s*\{\s*" +
                   stmt + r"\.bindNull\(\s*" + index +
                   r"\s*\)\s*;\s*\}\s*else\s*\{\s*" + bind +
                   r"\s*\}" + increment)
        shape = "BOXED_LONG_EXACT_NULL_GUARD"
    closing = re.match(content, tail[opening.end():])
    require(closing is not None, "category_loop_body")
    require(len(re.findall(r"\bfor\s*\([^;{}]*:\s*categoryIds\s*\)", body)) == 1,
            "category_loop_unique")
    remainder = tail[opening.end() + closing.end():]
    if method == "search":
        # Existing bounded-search parameters follow the dynamic placeholders.
        for fixed, param in ((7, "limit"), (8, "offset")):
            next_bind = re.match(
                r"\s*" + index + r"\s*=\s*" + str(fixed) + r"\s*\+\s*" +
                size + r"\s*;\s*" + stmt + r"\.bindLong\(\s*" + index +
                r"\s*,\s*" + param + r"\s*\)\s*;", remainder)
            require(next_bind is not None, "category_search_trailing_bound")
            remainder = remainder[next_bind.end():]
    # No unused/moved category slot or additional statement binding after this
    # exact sequence. Room may still create its cancellation signal, query,
    # read and release the acquired statement in the subsequent callable.
    require(re.search(r"\b" + index + r"\b|\bcategoryIds\b", remainder) is None and
            re.search(r"\b" + stmt + r"\s*\.\s*bind[A-Za-z]+\s*\(", remainder) is None,
            "category_unexpected_trailing_bind")
    return shape


def require_same_category_shapes(shapes):
    require(set(shapes) == set(METHODS), "category_method_set")
    require(all(x in ("PRIMITIVE_LONG", "BOXED_LONG_EXACT_NULL_GUARD")
                for x in shapes.values()) and len(set(shapes.values())) == 1,
            "category_shape_mismatch")
    return shapes["countUsedUp"]
