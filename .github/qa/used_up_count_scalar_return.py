"""Strict generated Java scalar suspend Long proof for pinned Room 2.6.1.

Official release end 04d99ffb15b386a8708eb883c780d45a3a5cece8:
KspSyntheticContinuationParameterElement b3a95b50 (literal $completion),
MethodSpecHelper in JavaPoetExt 59bd02fe (final JVM-name parameters),
KspMethodType 04bd525c (boxed suspend return type),
CoroutineResultBinder 4838434e (same continuation as last execute arg),
CallableTypeSpecBuilder in xpoet_ext fda482f3 (generic callable/call method).
No R3 generated Java was retained; this parser does not claim the raw old spelling.
"""
import re


class ScalarReturnRefused(ValueError):
    pass


def require(ok, stage):
    if not ok:
        raise ScalarReturnRefused(stage)


def verify_scalar_return(signature, body, emit=lambda _: None):
    require(0 < len(signature) <= 8192 and 0 < len(body) <= 1024 * 1024,
            "scalar_method_bound")
    # Signature is the unique named method's text before the opening brace.
    # No collision with $completion exists in the pinned Kotlin declaration.
    continuation = re.findall(
        r"\bfinal\s+Continuation\s*<\s*\?\s+super\s+Long\s*>\s+\$completion\s*\)\s*$",
        signature)
    require(len(continuation) == 1 and signature.count("$completion") == 1 and
            len(re.findall(r"\bContinuation\s*<", signature)) == 1,
            "scalar_exact_long_continuation")
    emit("QA_USED_UP_COUNT_RETURN_CONTINUATION=FINAL_LONG_DOLLAR_COMPLETION")

    # The pinned Room Java writer constructs one Callable<Long> anonymous class.
    callables = re.findall(r"\bnew\s+Callable\s*<\s*Long\s*>\s*\(\s*\)\s*\{", body)
    call_methods = re.findall(
        r"@Override\s+public\s+Long\s+call\s*\(\s*\)\s*throws\s+Exception\s*\{", body)
    require(len(callables) == 1 and len(call_methods) == 1 and
            len(re.findall(r"\bnew\s+Callable\s*<", body)) == 1,
            "scalar_exact_long_callable")
    emit("QA_USED_UP_COUNT_RETURN_CALLABLE=LONG_CALL_THROWS_EXCEPTION")

    # CoroutineResultBinder creates its cancellation signal once, then passes
    # the same value to the non-transactional CoroutinesRoom.execute.
    signal = re.findall(
        r"\bfinal\s+CancellationSignal\s+([A-Za-z_][A-Za-z0-9_]*)\s*=\s*"
        r"DBUtil\.createCancellationSignal\(\s*\)\s*;", body)
    require(len(signal) == 1, "scalar_exact_cancellation_signal")
    execute = re.findall(
        r"\breturn\s+CoroutinesRoom\.execute\(\s*__db\s*,\s*false\s*,\s*" +
        re.escape(signal[0]) +
        r"\s*,\s*new\s+Callable\s*<\s*Long\s*>\s*\(\s*\)\s*\{\s*"
        r"@Override\s+public\s+Long\s+call\s*\(\s*\)\s*throws\s+Exception\s*\{",
        body)
    require(len(execute) == 1 and len(re.findall(r"\bCoroutinesRoom\.execute\(", body)) == 1,
            "scalar_exact_nontransaction_execute")
    emit("QA_USED_UP_COUNT_RETURN_EXECUTE=NONTRANSACTION_SAME_SIGNAL")

    # Same literal synthetic parameter as the last execute arg, no later
    # operation after its return. Reject another reference/argument/spelling.
    require(body.count("$completion") == 1 and
            len(re.findall(r"\}\s*,\s*\$completion\s*\)\s*;\s*\}\s*$", body)) == 1,
            "scalar_exact_final_continuation_argument")
    emit("QA_USED_UP_COUNT_RETURN_FINAL_ARG=SAME_DOLLAR_COMPLETION")
