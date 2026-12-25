"""Strict acceptance policy over the exact prior diagnostic parser.

Graph is provisional until exact same-build APK ownership and receipt pass.
No change to renderer, fixture, dependency versions, or original R1 result.
"""
import hashlib
import os
from pathlib import Path
import re
import stat
import struct
import sys
import zipfile
from inbound_unit_dependency_diagnostic import (
    Refused, require, bounded_child, parse_graph, private_apk_scan, CONFIGS, FAMILIES,
    RENDERERS, TEST_CLASSES,
)

APP_EXPECTED = ("ANDROID_PINNED", "R1_PASS")
TEST_EXPECTED = {
    "foundation": ("ABSENT_KNOWN_OWNERS", "R1_REFUSE"),
    "foundation-layout": ("ABSENT_KNOWN_OWNERS", "R1_REFUSE"),
    "ui": APP_EXPECTED,
    "ui-text": APP_EXPECTED,
    "material3": ("ABSENT_KNOWN_OWNERS", "R1_REFUSE"),
}
ALLOWED_TEST = {APP_EXPECTED, ("BASE_ONLY_PINNED", "R1_REFUSE"),
                ("ABSENT_KNOWN_OWNERS", "R1_REFUSE")}
EXPECTED_OWNERSHIP = {**{key: "APP_ONLY" for key in RENDERERS},
                      "MAIN_ACTIVITY": "APP_ONLY",
                      **{key: "TEST_ONLY" for key in TEST_CLASSES}}
GRAPH_MAX = 4096


def require_graph(result):
    keys = {(c, f) for c in CONFIGS for f in FAMILIES}
    require(set(result) == keys, "coverage_graph_keys")
    require(all(result[(CONFIGS[0], f)] == APP_EXPECTED for f in FAMILIES), "coverage_app_not_pinned")
    require(all(result[(CONFIGS[1], f)] in ALLOWED_TEST for f in FAMILIES), "coverage_test_unknown_version_or_route")
    require(all(result[(CONFIGS[1], f)] == TEST_EXPECTED[f] for f in FAMILIES), "coverage_graph_profile_drift")


def require_ownership(graph, result, overlap):
    # Missing/base-only known test owners are never enough by themselves.
    require_graph(graph)
    require(set(result) == set(EXPECTED_OWNERSHIP), "coverage_ownership_keys")
    require(result == EXPECTED_OWNERSHIP, "coverage_class_side_or_missing")
    require(overlap is False, "coverage_compose_cross_apk")


def write_graph_receipt(path, raw):
    require(0 < len(raw) <= GRAPH_MAX, "coverage_graph_receipt_bound")
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
    with os.fdopen(fd, "wb") as f:
        require(f.write(raw) == len(raw), "coverage_graph_receipt_write")


def read_graph_receipt(path, expected_sha):
    require(re.fullmatch(r"[a-f0-9]{64}", expected_sha) is not None, "coverage_graph_receipt_digest")
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW)
    with os.fdopen(fd, "rb") as f:
        st = os.fstat(f.fileno())
        require(stat.S_ISREG(st.st_mode) and stat.S_IMODE(st.st_mode) == 0o600
                and st.st_uid == os.getuid() and 0 < st.st_size <= GRAPH_MAX, "coverage_graph_receipt_identity")
        raw = f.read(GRAPH_MAX + 1)
        require(len(raw) == st.st_size and len(raw) <= GRAPH_MAX, "coverage_graph_receipt_bound")
    require(hashlib.sha256(raw).hexdigest() == expected_sha, "coverage_graph_receipt_digest")
    graph = parse_graph(raw)
    require_graph(graph)
    return graph


def main(argv):
    try:
        if len(argv) == 3 and argv[0] == "graph":
            init = Path(argv[1])
            require(init.is_file() and not init.is_symlink(), "coverage_init_file")
            raw = bounded_child(["gradle", "--offline", "--no-daemon", "--quiet", "-I", str(init.resolve()),
                                 ":app:qaObserveComposeResolution"], cwd="next", timeout=300, stdout_cap=65536)
            graph = parse_graph(raw)
            # Report only validated fixed enums; preserve original R1 states.
            for (config, family), (state, r1) in graph.items():
                print(f"QA_COMPOSE_GRAPH={config}:{family}:{state}:{r1}", flush=True)
            require_graph(graph)
            write_graph_receipt(argv[2], raw)
            print("QA_PARAGRAPH_GRAPH=PROVISIONAL_NOT_INSTALL_PERMISSION", flush=True)
        elif len(argv) == 6 and argv[0] == "apk":
            graph = read_graph_receipt(argv[4], argv[5])
            result, overlap = private_apk_scan(argv[1], argv[2], argv[3])
            for alias, finding in result.items():
                print(f"QA_RENDERER_CLASS_OWNERSHIP={alias}:{finding}", flush=True)
            print("QA_COMPOSE_CROSS_APK=" + ("DUPLICATE" if overlap else "DISJOINT"), flush=True)
            require_ownership(graph, result, overlap)
            # Actual same pre-metadata APK receipt checked BEFORE and AFTER
            # this tool by the workflow, before any install flag is emitted.
            print("QA_PARAGRAPH_OWNERSHIP=PASS_PENDING_APK_RECEIPT", flush=True)
        else:
            raise Refused("coverage_cli")
    except Refused as e:
        print("QA_PARAGRAPH_COVERAGE_REFUSED=" + str(e), file=sys.stderr, flush=True)
        return 1
    except (OSError, ValueError, RuntimeError, zipfile.BadZipFile, struct.error):
        print("QA_PARAGRAPH_COVERAGE_REFUSED=local_input_or_tool", file=sys.stderr, flush=True)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
