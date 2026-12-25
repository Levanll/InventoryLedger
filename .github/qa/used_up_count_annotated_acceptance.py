"""Strict source-backed annotation-aware acceptance of one Room 2.6.1 scalar Java method.

Official Room 2.6.1 release end 04d99ffb15b386a8708eb883c780d45a3a5cece8:
JavaFunSpec.returns 8d03934d adds NONNULL_ANNOTATION for nonprivate nonnull return;
ClassNames 73662253 resolves androidx.annotation.NonNull. XFunSpec inserts Override,
CallableTypeSpecBuilder fda482f3 then returns nonnull boxed Long and adds Exception.
JavaPoet 1.13.0 MethodSpec67722c77/CodeWriter3b2f1888 preserve ordered annotations.
Actual prior diagnostic observed OVERRIDE_PLUS_OTHER, NOT the exact extra annotation.
This gate demands that expected official pair on a fresh build, not a retroactive R4 pass.
"""
import re
from used_up_count_callable_diagnostic import (
    DiagnosticRefused, lex, qualified, named_calls, callable_candidates,
    bind_callable_to_execute, call_candidates, bind_call_to_callable, diagnose
)
from used_up_count_scalar_return import ScalarReturnRefused, verify_scalar_return

PROTECTED = {
    "Override": "java.lang.Override",
    "NonNull": "androidx.annotation.NonNull",
    "Long": "java.lang.Long",
    "Exception": "java.lang.Exception",
    "Callable": "java.util.concurrent.Callable",
    "Cursor": "android.database.Cursor",
    "CancellationSignal": "android.os.CancellationSignal",
    "DBUtil": "androidx.room.util.DBUtil",
    "CoroutinesRoom": "androidx.room.CoroutinesRoom",
}
EXPLICIT_IMPORTS = ("Callable", "Cursor", "CancellationSignal", "DBUtil", "CoroutinesRoom")
PACKAGE = ["package", "cn", ".", "levanll", ".", "inventory", ".", "data", ".", "dao", ";"]


class AnnotatedScalarRefused(ValueError):
    pass


def require(ok, stage):
    if not ok:
        raise AnnotatedScalarRefused(stage)


def imports_and_names(source):
    try:
        tokens = lex(source)
    except DiagnosticRefused:
        raise AnnotatedScalarRefused("annotated_source_lexical")
    require(tokens[:len(PACKAGE)] == PACKAGE, "annotated_generated_package")
    i = len(PACKAGE)
    imports = {}
    while i < len(tokens) and tokens[i] == "import":
        parts, end = qualified(tokens, i + 1, bound=16)
        require(parts and end < len(tokens) and tokens[end] == ";" and
                parts[0] != "static", "annotated_import_grammar")
        full = ".".join(parts)
        name = parts[-1]
        require(name not in imports, "annotated_import_duplicate_or_conflict")
        imports[name] = full
        if name in PROTECTED:
            require(full == PROTECTED[name], "annotated_import_protected_identity")
        i = end + 1
    require("import" not in tokens[i:], "annotated_import_location")
    for name in EXPLICIT_IMPORTS:
        require(imports.get(name) == PROTECTED[name], "annotated_import_required_identity")
    # No nested declarations/type variables may shadow protected Java names.
    # Generated DAO has no generic class or generic method declarations.
    for i, token in enumerate(tokens):
        if token in ("class", "interface", "enum", "record") and i + 1 < len(tokens):
            name = tokens[i + 1]
            require(name not in PROTECTED, "annotated_generated_shadow")
            if re.fullmatch(r"[A-Za-z_$][A-Za-z0-9_$]*", name) and i + 2 < len(tokens):
                require(tokens[i + 2] != "<", "annotated_generic_declaration")
        if token in ("public", "private", "protected", "static", "final") and i + 1 < len(tokens):
            require(tokens[i + 1] != "<", "annotated_generic_declaration")
    return imports


def verify_annotation_pair(annotations, imports):
    require(len(annotations) == 2, "annotated_exact_pair_count")
    override, nonnull = annotations
    require(override in (["Override"], ["java", "lang", "Override"]),
            "annotated_exact_override_first")
    if override == ["Override"]:
        require(imports.get("Override") in (None, PROTECTED["Override"]),
                "annotated_override_resolution")
    require(nonnull in (["NonNull"], ["androidx", "annotation", "NonNull"]),
            "annotated_exact_nonnull_second")
    if nonnull == ["NonNull"]:
        require(imports.get("NonNull") == PROTECTED["NonNull"], "annotated_nonnull_resolution")


def verify(sourced_java, signature, method_body, statement, emit=lambda _: None):
    require(0 < len(sourced_java) <= 1024 * 1024 and
            sourced_java.count(signature + "{" + method_body) == 1,
            "annotated_exact_method_source")
    imports = imports_and_names(sourced_java)
    original_events = []
    try:
        verify_scalar_return(signature, method_body, original_events.append)
    except ScalarReturnRefused as refused:
        require(str(refused) == "scalar_exact_long_callable" and original_events == [
            "QA_USED_UP_COUNT_RETURN_CONTINUATION=FINAL_LONG_DOLLAR_COMPLETION"],
            "annotated_original_refusal_boundary")
    else:
        # The exact nonnull annotation pair cannot satisfy R4's adjacency.
        # An unexpected old pass is a different shape, not automatic approval.
        raise AnnotatedScalarRefused("annotated_original_unexpected_pass")
    emit("QA_USED_UP_COUNT_ANNOTATED_ORIGINAL_R4=REFUSED_SCALAR_EXACT_LONG_CALLABLE")
    try:
        tokens = lex(method_body)
        executes = named_calls(tokens, "execute",
            [["CoroutinesRoom"], ["androidx", "room", "CoroutinesRoom"]])
        candidates = callable_candidates(tokens)
        anon, anon_status = bind_callable_to_execute(tokens, executes, candidates)
        calls = call_candidates(tokens)
        call, call_status = bind_call_to_callable(tokens, calls, anon)
        observations = diagnose(signature, method_body, statement)
    except DiagnosticRefused:
        raise AnnotatedScalarRefused("annotated_method_lexical")
    require(anon_status == "YES" and anon is not None and len(candidates) == 1 and
            call_status == "YES" and call is not None and len(calls) == 1,
            "annotated_exact_linked_callable_call")
    _, _, _, (annotations, modifiers, ret), params, thrown = calls[0]
    verify_annotation_pair(annotations, imports)
    require(modifiers == ["public"] and ret == ["Long"] and params == [] and
            thrown == ["throws", "Exception"], "annotated_exact_call_signature")
    expected = {
        "NEW_COUNT": "ONE", "NEW_OWNER": "SIMPLE", "NEW_GENERIC": "LONG_SIMPLE",
        "NEW_CONSTRUCTION": "EMPTY_CTOR_OPEN", "CALLABLE_ARG4_BOUND": "YES",
        "CALL_COUNT": "ONE", "CALL_DECL_IN_CALLABLE": "YES",
        "CALL_RETURN": "LONG_SIMPLE", "CALL_VISIBILITY": "PUBLIC",
        "CALL_MODIFIER": "NO_FINAL", "CALL_PARAMETERS": "EMPTY",
        "CALL_THROWS": "EXCEPTION_SIMPLE", "CALL_ANNOTATION": "OVERRIDE_PLUS_OTHER",
        "ORIGINAL_NEW_CALLABLE": "YES", "ORIGINAL_CALL_METHOD": "NO",
    }
    require(all(observations.get(k) == v for k, v in expected.items()),
            "annotated_exact_callable_observations")
    emit("QA_USED_UP_COUNT_ANNOTATED_CALLABLE=EXACT_OVERRIDE_THEN_ANDROIDX_NONNULL:LONG:LINKED_ARG4")
    expected = {
        "SIGNAL_COUNT": "ONE", "SIGNAL_TYPE": "SIMPLE", "ORIGINAL_SIGNAL": "YES",
        "EXECUTE_COUNT": "ONE", "EXECUTE_SAME_SIGNAL": "YES",
        "EXECUTE_NONTRANSACTION": "YES", "FINAL_CONTINUATION": "YES",
        "ORIGINAL_EXECUTE": "NO", "ORIGINAL_FINAL_CONTINUATION": "YES",
    }
    require(all(observations.get(k) == v for k, v in expected.items()),
            "annotated_exact_execute_signal_continuation")
    emit("QA_USED_UP_COUNT_ANNOTATED_EXECUTE=NONTRANSACTION:LINKED_ARG4:SAME_SIGNAL:FINAL_DOLLAR_COMPLETION")
    expected = {
        "CURSOR_COUNT": "ONE", "CURSOR_IN_CALL": "YES", "CURSOR_TYPE": "SIMPLE",
        "CURSOR_ACQUIRED_STATEMENT": "YES", "CURSOR_FALSE_NULL": "YES",
        "CURSOR_GETLONG0_COUNT": "ONE", "CURSOR_OTHER_GETTER": "NO", "CURSOR_MOVE_FIRST": "YES",
        "ORIGINAL_CURSOR": "YES", "ORIGINAL_GETLONG": "YES",
    }
    require(all(observations.get(k) == v for k, v in expected.items()),
            "annotated_exact_linked_cursor_long")
    emit("QA_USED_UP_COUNT_ANNOTATED_CURSOR=LINKED_CALL:ACQUIRED_STATEMENT:GETLONG0:MOVE_FIRST")
