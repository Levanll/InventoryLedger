"""Disabled legacy publishing entry point in InventoryLedger Next.

The legacy release script stays only on the legacy main branch. Next publishing
requires a separately reviewed package, signer, descriptor and release gate.
This module intentionally exits even when imported or invoked with --dry-run.
"""

raise SystemExit(
    "InventoryLedger Next: legacy release creation is disabled. "
    "Do not run this script or publish/replace the legacy release."
)
