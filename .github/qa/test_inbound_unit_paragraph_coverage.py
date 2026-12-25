"""Direct controls of exact deployed graph+ownership acceptance policy."""
import hashlib
import os
from pathlib import Path
import tempfile
import unittest
from inbound_unit_dependency_diagnostic import Refused, CONFIGS, FAMILIES, parse_graph
from inbound_unit_paragraph_coverage import (
    APP_EXPECTED, TEST_EXPECTED, EXPECTED_OWNERSHIP, require_graph, require_ownership,
    write_graph_receipt, read_graph_receipt,
)


def actual_graph():
    return {(c,f): APP_EXPECTED if c==CONFIGS[0] else TEST_EXPECTED[f]
            for c in CONFIGS for f in FAMILIES}


def raw_graph(graph):
    return "".join(f"QA_COMPOSE_GRAPH={c}:{f}:{graph[(c,f)][0]}:{graph[(c,f)][1]}\n"
                   for c in CONFIGS for f in FAMILIES).encode()


class CoverageTests(unittest.TestCase):
    def refuses(self, stage, fn, *args):
        with self.assertRaises(Refused) as ctx:
            fn(*args)
        self.assertEqual(stage,str(ctx.exception))

    def test_exact_actual_pattern_then_full_ownership(self):
        g=parse_graph(raw_graph(actual_graph()))
        require_graph(g)
        require_ownership(g,dict(EXPECTED_OWNERSHIP),False)

    def test_absent_base_wrong_app_and_missing_keys_refuse(self):
        g=actual_graph()
        for value in (("ABSENT_KNOWN_OWNERS","R1_REFUSE"),("BASE_ONLY_PINNED","R1_REFUSE"),
                      ("VERSION_MISMATCH","R1_REFUSE"),("UNEXPECTED_BRIDGE","R1_PASS")):
            self.refuses("coverage_app_not_pinned",require_graph,{**g,(CONFIGS[0],"foundation"):value})
        missing=dict(g);missing.pop((CONFIGS[1],"ui"))
        self.refuses("coverage_graph_keys",require_graph,missing)

    def test_test_version_unexpected_inconsistent_and_drift_refuse(self):
        g=actual_graph()
        for value in (("VERSION_MISMATCH","R1_REFUSE"),("UNEXPECTED_BRIDGE","R1_PASS"),
                      ("ANDROID_PINNED","R1_REFUSE"),("UNKNOWN","R1_REFUSE")):
            self.refuses("coverage_test_unknown_version_or_route",require_graph,{**g,(CONFIGS[1],"foundation"):value})
        for value in (APP_EXPECTED,("BASE_ONLY_PINNED","R1_REFUSE")):
            self.refuses("coverage_graph_profile_drift",require_graph,{**g,(CONFIGS[1],"foundation"):value})

    def test_provisional_graph_never_accepts_bad_ownership_or_shadow(self):
        g=actual_graph()
        require_graph(g)
        for alias,bad in (("SIMPLE_TEXT_NODE","TEST_ONLY"),("PARAGRAPH","NOT_FOUND"),
                          ("MATERIAL_TEXT","DUPLICATE"),("MAIN_ACTIVITY","TEST_ONLY"),
                          ("PARAGRAPH_UI","APP_ONLY"),("ORIGINAL_UI","NOT_FOUND")):
            self.refuses("coverage_class_side_or_missing",require_ownership,g,{**EXPECTED_OWNERSHIP,alias:bad},False)
        missing=dict(EXPECTED_OWNERSHIP);missing.pop("ROW_COLUMN")
        self.refuses("coverage_ownership_keys",require_ownership,g,missing,False)
        self.refuses("coverage_ownership_keys",require_ownership,g,{**EXPECTED_OWNERSHIP,"EXTRA":"APP_ONLY"},False)
        self.refuses("coverage_compose_cross_apk",require_ownership,g,dict(EXPECTED_OWNERSHIP),True)

    def test_receipt_exact_private_identity_digest_and_no_recreate(self):
        raw=raw_graph(actual_graph())
        sha=hashlib.sha256(raw).hexdigest()
        with tempfile.TemporaryDirectory() as d:
            p=Path(d)/"graph"
            write_graph_receipt(p,raw)
            self.assertEqual(actual_graph(),read_graph_receipt(p,sha))
            with self.assertRaises(FileExistsError):
                write_graph_receipt(p,raw)
            self.refuses("coverage_graph_receipt_digest",read_graph_receipt,p,"0"*64)
            os.chmod(p,0o644)
            self.refuses("coverage_graph_receipt_identity",read_graph_receipt,p,sha)
            os.chmod(p,0o600)
            p.write_bytes(raw[:-1])
            self.refuses("coverage_graph_receipt_digest",read_graph_receipt,p,sha)

    def test_receipt_unknown_graph_cannot_authorize_ownership(self):
        g=actual_graph()
        g[(CONFIGS[1],"foundation")]=("VERSION_MISMATCH","R1_REFUSE")
        raw=raw_graph(g)
        with tempfile.TemporaryDirectory() as d:
            p=Path(d)/"graph"
            write_graph_receipt(p,raw)
            self.refuses("coverage_test_unknown_version_or_route",read_graph_receipt,p,hashlib.sha256(raw).hexdigest())
        self.refuses("coverage_test_unknown_version_or_route",require_ownership,g,dict(EXPECTED_OWNERSHIP),False)


if __name__ == "__main__":
    suite=unittest.defaultTestLoader.loadTestsFromTestCase(CoverageTests)
    if suite.countTestCases()!=6:
        raise SystemExit("QA_PARAGRAPH_COVERAGE_TESTS=wrong_count")
    result=unittest.TextTestRunner(verbosity=2).run(suite)
    if result.testsRun!=6 or not result.wasSuccessful() or result.skipped or result.expectedFailures or result.unexpectedSuccesses:
        raise SystemExit("QA_PARAGRAPH_COVERAGE_TESTS=failed")
    print("QA_PARAGRAPH_COVERAGE_TESTS=6:passed")
