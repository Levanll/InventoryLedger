"""Finite diagnostic-only observations of one pinned generated Room scalar method.
No Java execution or raw generated text emission. Unknown/ambiguous is never acceptance.
"""
import re

MAX_BODY = 1024 * 1024
MAX_TOKENS = 32768
IDENT = re.compile(r"[A-Za-z_$][A-Za-z0-9_$]*\Z")
TOKEN = re.compile(
    r'(?P<ws>[ \t\r\n]+)|(?P<line>//[^\r\n]*)|(?P<block>/\*[\s\S]*?\*/)|'
    r'(?P<string>"(?:[^"\\\r\n]|\\[nrtbf"\'\\0-7])*")|'
    r"(?P<char>'(?:[^'\\\r\n]|\\[nrtbf\"'\\0-7])')|"
    r'(?P<id>[A-Za-z_$][A-Za-z0-9_$]*)|(?P<num>[0-9]+(?:[lLfFdD])?)|'
    r'(?P<symbol>[{}()[\]<>,.;=:+\-*/!?&|%@~^])')
METHOD_LIMIT = 128


class DiagnosticRefused(ValueError):
    pass


def demand(ok, stage):
    if not ok:
        raise DiagnosticRefused(stage)


def lex(source):
    demand(0 < len(source) <= MAX_BODY, "LEXICAL_SIZE")
    # Java pre-lexical Unicode escapes can change token boundaries.
    demand("\\u" not in source and "\x00" not in source, "LEXICAL_UNSUPPORTED_ESCAPE")
    pos, result = 0, []
    while pos < len(source):
        hit = TOKEN.match(source, pos)
        demand(hit is not None, "LEXICAL_UNKNOWN")
        kind = hit.lastgroup
        demand(not source.startswith("/*", pos) or kind == "block", "LEXICAL_UNCLOSED_COMMENT")
        if kind not in ("ws", "line", "block"):
            result.append("<literal>" if kind in ("string", "char") else hit.group())
            demand(len(result) <= MAX_TOKENS, "LEXICAL_TOKEN_BOUND")
        pos = hit.end()
    return result


def count_class(items):
    return "ZERO" if not items else "ONE" if len(items) == 1 else "MULTIPLE"


def yesno(value):
    return "YES" if value else "NO"


def qualified(tokens, at, bound=8):
    if at >= len(tokens) or not IDENT.fullmatch(tokens[at]):
        return [], at
    parts = [tokens[at]]
    end = at + 1
    while end + 1 < len(tokens) and tokens[end] == "." and IDENT.fullmatch(tokens[end + 1]):
        if len(parts) >= bound:
            return [], end
        parts.append(tokens[end + 1])
        end += 2
    return parts, end


def type_class(parts):
    if parts == ["Long"]:
        return "LONG_SIMPLE"
    if parts == ["java", "lang", "Long"]:
        return "LONG_JAVA_LANG"
    if parts == ["long"]:
        return "PRIMITIVE_LONG"
    return "OTHER_OR_UNKNOWN"


def owner_class(parts, name, full):
    return "SIMPLE" if parts == [name] else "QUALIFIED" if parts == full else "OTHER_OR_UNKNOWN"


def closing(tokens, start, left, right, bound=METHOD_LIMIT):
    if start >= len(tokens) or tokens[start] != left:
        return None
    depth = 0
    for i in range(start, min(len(tokens), start + bound)):
        if tokens[i] == left:
            depth += 1
        elif tokens[i] == right:
            depth -= 1
            if depth == 0:
                return i
    return None


def args_of(tokens, start):
    # Call body may contain a Callable with hundreds of tokens. Ignore commas
    # within balanced parentheses, braces and arrays; unknown -> None.
    end = closing(tokens, start, "(", ")", MAX_TOKENS)
    if end is None:
        return None, None
    args, current, stack = [], [], []
    pairs = {")": "(", "}": "{", "]": "["}
    for token in tokens[start + 1:end]:
        if token in ("(", "{", "["):
            stack.append(token)
        elif token in pairs:
            if not stack or stack.pop() != pairs[token]:
                return None, None
        elif token == "," and not stack:
            args.append(current)
            current = []
            continue
        current.append(token)
    if stack:
        return None, None
    if current or args:
        args.append(current)
    return args, end


def callable_candidates(tokens):
    result = []
    for i, token in enumerate(tokens):
        if token != "new":
            continue
        parts, end = qualified(tokens, i + 1)
        if not parts or parts[-1] != "Callable":
            continue
        result.append((i, parts, end))
    return result


def callable_observation(tokens, items, bound):
    if len(items) != 1 or bound is None:
        return {"NEW_COUNT": count_class(items), "NEW_OWNER": "UNKNOWN",
                "NEW_GENERIC": "UNKNOWN", "NEW_CONSTRUCTION": "UNKNOWN"}
    _, parts, end = items[0]
    owner = owner_class(parts, "Callable", ["java", "util", "concurrent", "Callable"])
    generic_end = closing(tokens, end, "<", ">")
    generic = "OTHER_OR_UNKNOWN"
    construction = "OTHER_OR_UNKNOWN"
    if generic_end is not None:
        generic_parts, p = qualified(tokens, end + 1)
        if p == generic_end:
            generic = type_class(generic_parts)
            if generic == "PRIMITIVE_LONG":
                generic = "PRIMITIVE_LONG_INVALID_GENERIC"
        if tokens[generic_end + 1:generic_end + 4] == ["(", ")", "{"]:
            construction = "EMPTY_CTOR_OPEN"
    return {"NEW_COUNT": "ONE", "NEW_OWNER": owner,
            "NEW_GENERIC": generic, "NEW_CONSTRUCTION": construction}


def depth_at(tokens, start, end):
    if not 0 <= start <= end <= len(tokens):
        return None
    depth = 0
    for token in tokens[start:end]:
        if token == "{":
            depth += 1
        elif token == "}":
            depth -= 1
            if depth < 0:
                return None
    return depth


def argument_ranges(tokens, start):
    end = closing(tokens, start, "(", ")", MAX_TOKENS)
    if end is None:
        return None, None
    ranges, stack = [], []
    begin = start + 1
    pairs = {")": "(", "}": "{", "]": "["}
    for i in range(begin, end):
        token = tokens[i]
        if token in ("(", "{", "["):
            stack.append(token)
        elif token in pairs:
            if not stack or stack.pop() != pairs[token]:
                return None, None
        elif token == "," and not stack:
            ranges.append((begin, i))
            begin = i + 1
    if stack:
        return None, None
    if begin < end or ranges:
        ranges.append((begin, end))
    return ranges, end


def bind_callable_to_execute(tokens, execute_calls, candidates):
    if len(execute_calls) != 1 or len(candidates) != 1:
        return None, "UNKNOWN"
    start, args, close = execute_calls[0]
    if (args is None or close is None or len(args) != 5 or start == 0 or
            tokens[start - 1] != "return" or depth_at(tokens, 0, start) != 0):
        return None, "UNKNOWN"
    _, open_at = qualified(tokens, start)
    ranges, actual_close = argument_ranges(tokens, open_at)
    if ranges is None or len(ranges) != 5 or actual_close != close:
        return None, "UNKNOWN"
    begin, end = ranges[3]
    new_at, _, generic_at = candidates[0]
    if new_at != begin:
        return None, "NO"
    generic_end = closing(tokens, generic_at, "<", ">")
    if generic_end is None or tokens[generic_end + 1:generic_end + 4] != ["(", ")", "{"]:
        return None, "UNKNOWN"
    anon_open = generic_end + 3
    anon_close = closing(tokens, anon_open, "{", "}", MAX_TOKENS)
    if anon_close is None:
        return None, "UNKNOWN"
    if anon_close + 1 != end:
        return None, "NO"
    return (anon_open, anon_close), "YES"


def parse_header(header):
    # Parse only contiguous annotation/modifier/type tokens. A method call
    # expression or control condition necessarily has unsupported punctuation
    # or an absent type and cannot become a declaration.
    i, annotations, modifiers = 0, [], []
    while i < len(header) and header[i] == "@":
        parts, end = qualified(header, i + 1)
        if not parts or end == i + 1 or (end < len(header) and header[end] == "("):
            return None
        annotations.append(parts)
        i = end
    while i < len(header) and header[i] in ("public", "protected", "private", "final",
                                             "static", "abstract", "synchronized", "native",
                                             "strictfp", "default"):
        modifiers.append(header[i])
        i += 1
    ret, end = qualified(header, i)
    if not ret or end != len(header) or any(x in ("if", "else", "while", "for",
            "return", "switch", "case", "new", "throw", "try", "catch", "finally",
            "do", "break", "continue", "instanceof") for x in ret):
        return None
    return annotations, modifiers, ret


def call_candidates(tokens):
    items = []
    for i, token in enumerate(tokens):
        if token != "call" or i == 0 or tokens[i - 1] == ".":
            continue
        end = closing(tokens, i + 1, "(", ")")
        if end is None:
            continue
        tail = end + 1
        while tail < min(len(tokens), end + METHOD_LIMIT) and tokens[tail] not in ("{", ";", "}"):
            tail += 1
        if tail >= len(tokens) or tail >= end + METHOD_LIMIT or tokens[tail] != "{":
            continue
        # Only exact plausible declaration headers, never a call expression.
        start = i - 1
        while start >= max(0, i - METHOD_LIMIT) and tokens[start] not in ("{", "}", ";", "="):
            start -= 1
        if start < i - METHOD_LIMIT:
            continue
        header = parse_header(tokens[start + 1:i])
        if header is None:
            continue
        thrown = tokens[end + 1:tail]
        # Distinguish a declaration's optional throws from expressions such as
        # if (call()) { ... }; only a comma-delimited qualified type list fits.
        if thrown:
            if thrown[0] != "throws" or len(thrown) == 1:
                continue
            j = 1
            while j < len(thrown):
                parts, stop = qualified(thrown, j)
                if not parts:
                    break
                j = stop
                if j == len(thrown):
                    break
                if thrown[j] != "," or j + 1 == len(thrown):
                    break
                j += 1
            if j != len(thrown):
                continue
        close = closing(tokens, tail, "{", "}", MAX_TOKENS)
        if close is None:
            continue
        items.append((start + 1, tail, close, header, tokens[i + 2:end], thrown))
    return items


def bind_call_to_callable(tokens, candidates, bound):
    if len(candidates) != 1 or bound is None:
        return None, "UNKNOWN"
    start, opening, close, *_ = candidates[0]
    anon_open, anon_close = bound
    if not anon_open < start <= opening < close < anon_close:
        return None, "NO"
    if depth_at(tokens, anon_open + 1, start) != 0:
        return None, "NO"
    return (opening, close), "YES"


def call_observation(items, bound):
    keys = ("CALL_RETURN", "CALL_VISIBILITY", "CALL_MODIFIER", "CALL_ANNOTATION",
            "CALL_THROWS", "CALL_PARAMETERS")
    if len(items) != 1 or bound is None:
        return {"CALL_COUNT": count_class(items), **dict.fromkeys(keys, "UNKNOWN")}
    _, _, _, (annotations, modifiers, ret), params, throws = items[0]
    return_type = type_class(ret)
    visibility = "PUBLIC" if modifiers.count("public") == 1 and not any(
        x in modifiers for x in ("protected", "private")) else "OTHER_OR_UNKNOWN"
    modifier = ("FINAL" if modifiers == ["public", "final"] else
                "NO_FINAL" if modifiers == ["public"] else "OTHER_OR_UNKNOWN")
    if not annotations:
        anno = "ABSENT"
    elif annotations == [["Override"]]:
        anno = "OVERRIDE_SIMPLE"
    elif annotations == [["java", "lang", "Override"]]:
        anno = "OVERRIDE_JAVA_LANG"
    elif ["Override"] in annotations or ["java", "lang", "Override"] in annotations:
        anno = "OVERRIDE_PLUS_OTHER"
    else:
        anno = "OTHER_OR_UNKNOWN"
    thrown = ("ABSENT" if not throws else "EXCEPTION_SIMPLE" if throws == ["throws", "Exception"]
              else "EXCEPTION_JAVA_LANG" if throws == ["throws", "java", ".", "lang", ".", "Exception"]
              else "OTHER_OR_UNKNOWN")
    return {"CALL_COUNT": "ONE", "CALL_RETURN": return_type,
            "CALL_VISIBILITY": visibility, "CALL_MODIFIER": modifier,
            "CALL_ANNOTATION": anno, "CALL_THROWS": thrown,
            "CALL_PARAMETERS": "EMPTY" if not params else "OTHER_OR_UNKNOWN"}


def named_calls(tokens, method, allowed_owners):
    result = []
    for i, token in enumerate(tokens):
        if token != method or i + 1 >= len(tokens) or tokens[i + 1] != "(":
            continue
        at = i - 1
        while at >= 1 and tokens[at] == "." and IDENT.fullmatch(tokens[at - 1]):
            at -= 2
        # qualified() expects start of owner, so advance past preceding token.
        start = at + 1
        parts, end = qualified(tokens, start)
        if end != i + 1 or parts[:-1] not in allowed_owners:
            continue
        a, close = args_of(tokens, i + 1)
        result.append((start, a, close))
    return result


def declaration_before(tokens, start, type_simple, type_full):
    # Exact assignment directly preceding a recognized call.
    if start < 3 or tokens[start - 1] != "=" or not IDENT.fullmatch(tokens[start - 2]):
        return "OTHER_OR_UNKNOWN", None
    name = tokens[start - 2]
    end = start - 2
    begin = end - 1
    while begin >= 2 and tokens[begin - 1] == "." and IDENT.fullmatch(tokens[begin - 2]):
        begin -= 2
    parts, p = qualified(tokens, begin)
    if p != end:
        return "OTHER_OR_UNKNOWN", None
    return owner_class(parts, type_simple, type_full), name


def execute_observation(tokens):
    signals = named_calls(tokens, "createCancellationSignal",
                          [["DBUtil"], ["androidx", "room", "util", "DBUtil"]])
    executes = named_calls(tokens, "execute",
                           [["CoroutinesRoom"], ["androidx", "room", "CoroutinesRoom"]])
    out = {"SIGNAL_COUNT": count_class(signals), "SIGNAL_TYPE": "UNKNOWN",
           "EXECUTE_COUNT": count_class(executes), "EXECUTE_SAME_SIGNAL": "UNKNOWN",
           "EXECUTE_NONTRANSACTION": "UNKNOWN", "FINAL_CONTINUATION": "UNKNOWN"}
    signal = None
    if len(signals) == 1:
        start, args, close = signals[0]
        typ, signal = declaration_before(tokens, start, "CancellationSignal",
                                         ["android", "os", "CancellationSignal"])
        out["SIGNAL_TYPE"] = typ if args == [] and close is not None else "OTHER_OR_UNKNOWN"
        if out["SIGNAL_TYPE"] not in ("SIMPLE", "QUALIFIED"):
            signal = None
    if len(executes) == 1:
        start, args, close = executes[0]
        if args is not None and close is not None and len(args) == 5:
            out["EXECUTE_NONTRANSACTION"] = yesno(args[0] == ["__db"] and args[1] == ["false"])
            out["EXECUTE_SAME_SIGNAL"] = "UNKNOWN" if signal is None else yesno(args[2] == [signal])
            out["FINAL_CONTINUATION"] = yesno(
                args[-1] == ["$completion"] and tokens.count("$completion") == 1 and
                tokens[close + 1:] == [";", "}"] and start > 0 and tokens[start - 1] == "return")
        else:
            out["FINAL_CONTINUATION"] = "NO"
    return out


def cursor_observation(tokens, statement, cursors, call_bound):
    out = {"CURSOR_COUNT": count_class(cursors), "CURSOR_TYPE": "UNKNOWN",
           "CURSOR_ACQUIRED_STATEMENT": "UNKNOWN", "CURSOR_FALSE_NULL": "UNKNOWN",
           "CURSOR_GETLONG0_COUNT": "UNKNOWN", "CURSOR_OTHER_GETTER": "UNKNOWN",
           "CURSOR_MOVE_FIRST": "UNKNOWN"}
    if len(cursors) != 1 or call_bound is None:
        out["CURSOR_IN_CALL"] = "UNKNOWN"
        return out
    start, args, close = cursors[0]
    call_open, call_close = call_bound
    if close is None:
        out["CURSOR_IN_CALL"] = "UNKNOWN"
        return out
    if not call_open < start <= close < call_close or depth_at(tokens, call_open + 1, start) != 0:
        out["CURSOR_IN_CALL"] = "NO"
        return out
    out["CURSOR_IN_CALL"] = "YES"
    typ, name = declaration_before(tokens, start, "Cursor", ["android", "database", "Cursor"])
    out["CURSOR_TYPE"] = typ
    if args is not None and close is not None:
        out["CURSOR_ACQUIRED_STATEMENT"] = yesno(len(args) == 4 and args[:2] == [["__db"], [statement]])
        out["CURSOR_FALSE_NULL"] = yesno(len(args) == 4 and args[2:] == [["false"], ["null"]])
    if name is None or typ not in ("SIMPLE", "QUALIFIED"):
        return out
    getlong0, other, first = [], [], []
    getters = {"getInt", "getShort", "getFloat", "getDouble", "getString", "getBlob", "getLong"}
    for i in range(call_open + 1, call_close - 3):
        if tokens[i:i + 2] != [name, "."] or tokens[i + 3] != "(":
            continue
        method = tokens[i + 2]
        a, read_close = args_of(tokens, i + 3)
        if read_close is None or read_close >= call_close:
            continue
        if method == "getLong" and a == [["0"]]:
            getlong0.append(i)
        elif method in getters:
            other.append(i)
        elif method == "moveToFirst" and a == []:
            first.append(i)
    out["CURSOR_GETLONG0_COUNT"] = count_class(getlong0)
    out["CURSOR_OTHER_GETTER"] = yesno(bool(other))
    out["CURSOR_MOVE_FIRST"] = yesno(bool(first))
    return out


def diagnose(signature, body, statement):
    demand(0 < len(signature) <= 8192 and IDENT.fullmatch(statement) is not None,
           "DIAGNOSTIC_IDENTITY_BOUND")
    tokens = lex(body)
    result = {}
    executes = named_calls(tokens, "execute",
                           [["CoroutinesRoom"], ["androidx", "room", "CoroutinesRoom"]])
    callables = callable_candidates(tokens)
    callable_bound, callable_status = bind_callable_to_execute(tokens, executes, callables)
    calls = call_candidates(tokens)
    call_bound, call_status = bind_call_to_callable(tokens, calls, callable_bound)
    cursors = named_calls(tokens, "query",
                          [["DBUtil"], ["androidx", "room", "util", "DBUtil"]])
    result["CALLABLE_ARG4_BOUND"] = callable_status
    result["CALL_DECL_IN_CALLABLE"] = call_status
    result.update(callable_observation(tokens, callables, callable_bound))
    result.update(call_observation(calls, call_bound))
    result.update(execute_observation(tokens))
    result.update(cursor_observation(tokens, statement, cursors, call_bound))
    # Original R4 exact individual regex predicates are observations only.
    result["ORIGINAL_NEW_CALLABLE"] = yesno(
        len(re.findall(r"\bnew\s+Callable\s*<\s*Long\s*>\s*\(\s*\)\s*\{", body)) == 1 and
        len(re.findall(r"\bnew\s+Callable\s*<", body)) == 1)
    result["ORIGINAL_CALL_METHOD"] = yesno(len(re.findall(
        r"@Override\s+public\s+Long\s+call\s*\(\s*\)\s*throws\s+Exception\s*\{", body)) == 1)
    signal = re.findall(
        r"\bfinal\s+CancellationSignal\s+([A-Za-z_][A-Za-z0-9_]*)\s*=\s*"
        r"DBUtil\.createCancellationSignal\(\s*\)\s*;", body)
    result["ORIGINAL_SIGNAL"] = yesno(len(signal) == 1)
    result["ORIGINAL_EXECUTE"] = "UNKNOWN" if len(signal) != 1 else yesno(
        len(re.findall(r"\breturn\s+CoroutinesRoom\.execute\(\s*__db\s*,\s*false\s*,\s*" +
                       re.escape(signal[0]) + r"\s*,\s*new\s+Callable\s*<\s*Long\s*>\s*\(\s*\)\s*\{\s*"
                       r"@Override\s+public\s+Long\s+call\s*\(\s*\)\s*throws\s+Exception\s*\{", body)) == 1 and
        len(re.findall(r"\bCoroutinesRoom\.execute\(", body)) == 1)
    result["ORIGINAL_FINAL_CONTINUATION"] = yesno(body.count("$completion") == 1 and len(re.findall(
        r"\}\s*,\s*\$completion\s*\)\s*;\s*\}\s*$", body)) == 1)
    cursor = re.findall(r"\bCursor\s+(\w+)\s*=\s*DBUtil\.query\(\s*__db\s*,\s*" +
                        re.escape(statement) + r"\s*,", body)
    result["ORIGINAL_CURSOR"] = yesno(len(cursor) == 1)
    result["ORIGINAL_GETLONG"] = "UNKNOWN" if len(cursor) != 1 else yesno(
        len(re.findall(r"\b" + re.escape(cursor[0]) + r"\.getLong\(\s*0\s*\)", body)) == 1 and
        re.search(r"\b" + re.escape(cursor[0]) + r"\.get(?:Int|Short|Float|Double|String|Blob)\(", body) is None)
    return result


ENUMS = {
    "ZERO", "ONE", "MULTIPLE", "UNKNOWN", "OTHER_OR_UNKNOWN", "SIMPLE", "QUALIFIED",
    "YES", "NO", "LONG_SIMPLE", "LONG_JAVA_LANG", "PRIMITIVE_LONG",
    "PRIMITIVE_LONG_INVALID_GENERIC", "EMPTY_CTOR_OPEN", "PUBLIC", "FINAL", "NO_FINAL",
    "ABSENT", "OVERRIDE_SIMPLE", "OVERRIDE_JAVA_LANG", "OVERRIDE_PLUS_OTHER",
    "EXCEPTION_SIMPLE", "EXCEPTION_JAVA_LANG", "EMPTY"
}
KEYS = {
    "NEW_COUNT", "NEW_OWNER", "NEW_GENERIC", "NEW_CONSTRUCTION", "CALL_COUNT", "CALL_RETURN",
    "CALL_VISIBILITY", "CALL_MODIFIER", "CALL_ANNOTATION", "CALL_THROWS", "CALL_PARAMETERS",
    "SIGNAL_COUNT", "SIGNAL_TYPE", "EXECUTE_COUNT", "EXECUTE_SAME_SIGNAL", "EXECUTE_NONTRANSACTION",
    "FINAL_CONTINUATION", "CURSOR_COUNT", "CURSOR_TYPE", "CURSOR_ACQUIRED_STATEMENT",
    "CURSOR_FALSE_NULL", "CURSOR_GETLONG0_COUNT", "CURSOR_OTHER_GETTER", "CURSOR_MOVE_FIRST",
    "ORIGINAL_NEW_CALLABLE", "ORIGINAL_CALL_METHOD", "ORIGINAL_SIGNAL", "ORIGINAL_EXECUTE",
    "ORIGINAL_FINAL_CONTINUATION", "ORIGINAL_CURSOR", "ORIGINAL_GETLONG",
    "CALLABLE_ARG4_BOUND", "CALL_DECL_IN_CALLABLE", "CURSOR_IN_CALL"
}


def fixed_lines(result):
    counts = {"ZERO", "ONE", "MULTIPLE", "UNKNOWN"}
    binary = {"YES", "NO", "UNKNOWN"}
    domains = {
        **{k: counts for k in KEYS if k.endswith("_COUNT")},
        **{k: binary for k in KEYS if k.startswith("ORIGINAL_")},
        **{k: binary for k in ("EXECUTE_SAME_SIGNAL", "EXECUTE_NONTRANSACTION",
                               "FINAL_CONTINUATION", "CURSOR_ACQUIRED_STATEMENT",
                               "CURSOR_FALSE_NULL", "CURSOR_OTHER_GETTER", "CURSOR_MOVE_FIRST",
                               "CALLABLE_ARG4_BOUND", "CALL_DECL_IN_CALLABLE", "CURSOR_IN_CALL")},
        **{k: {"SIMPLE", "QUALIFIED", "OTHER_OR_UNKNOWN", "UNKNOWN"}
           for k in ("NEW_OWNER", "SIGNAL_TYPE", "CURSOR_TYPE")},
        "NEW_GENERIC": {"LONG_SIMPLE", "LONG_JAVA_LANG", "PRIMITIVE_LONG_INVALID_GENERIC",
                        "OTHER_OR_UNKNOWN", "UNKNOWN"},
        "NEW_CONSTRUCTION": {"EMPTY_CTOR_OPEN", "OTHER_OR_UNKNOWN", "UNKNOWN"},
        "CALL_RETURN": {"LONG_SIMPLE", "LONG_JAVA_LANG", "PRIMITIVE_LONG", "OTHER_OR_UNKNOWN", "UNKNOWN"},
        "CALL_VISIBILITY": {"PUBLIC", "OTHER_OR_UNKNOWN", "UNKNOWN"},
        "CALL_MODIFIER": {"FINAL", "NO_FINAL", "OTHER_OR_UNKNOWN", "UNKNOWN"},
        "CALL_ANNOTATION": {"ABSENT", "OVERRIDE_SIMPLE", "OVERRIDE_JAVA_LANG",
                            "OVERRIDE_PLUS_OTHER", "OTHER_OR_UNKNOWN", "UNKNOWN"},
        "CALL_THROWS": {"EXCEPTION_SIMPLE", "EXCEPTION_JAVA_LANG", "ABSENT",
                        "OTHER_OR_UNKNOWN", "UNKNOWN"},
        "CALL_PARAMETERS": {"EMPTY", "OTHER_OR_UNKNOWN", "UNKNOWN"},
    }
    demand(set(result) == KEYS == set(domains) and
           all(x in ENUMS and x in domains[k] for k, x in result.items()),
           "DIAGNOSTIC_OUTPUT_ENUM")
    return ["QA_USED_UP_COUNT_DIAG_" + key + "=" + result[key] for key in sorted(KEYS)]
