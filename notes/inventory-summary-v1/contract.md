# Proposed inventory summary file: v1

**Status:** internal design and synthetic examples only. InventoryLedger does not currently create, save, import, or restore these files. This is a portable, export-only view of current positive inventory, not a database backup.

The file is one strict UTF-8 JSON object without a BOM, with unique property names. The root `format` is `cn.levanll.inventory.summary`, and `version` is the integer 1. The checked-in JSON Schema specifies the fields and rejects undeclared properties at both levels. An implementation should not serialize database entities or attach additional metadata to this format.

| Field | Meaning |
| --- | --- |
| `capturedAtEpochMillis` | Time of the inventory snapshot, whole UTC Unix milliseconds. |
| `items` | One entry per undeleted inventory row with quantity greater than zero at that point, regardless of current UI filters. An empty list is valid. Array order is not an identity or a restore instruction. |
| `name`, `spec`, `unit` | Original stored item labels, not translated. `spec` can be empty. Do not add or convert incompatible units. |
| `quantity` | The positive finite numeric quantity in that row’s own unit. No rounding for presentation before serialization. |
| `categoryPath` | Original category names in root-to-leaf order, up to three segments; an empty list means no category. A future mapping should use the resolved parent chain, not flattened labels or translated strings. |
| `expiryAtEpochMillis` | Existing effective expiry instant as whole UTC Unix milliseconds, or `null` when expiry is disabled or unavailable. The snapshot preserves an instant, not a date string; it does not reinterpret the stored date or imply a timezone conversion to the user’s current calendar. |

Timestamps fit the interoperable JSON integer range (±9,007,199,254,740,991). Capture time is nonnegative; expiry supports pre-1970 dates. Invalid data should fail the future export clearly rather than silently omitting affected items or reporting a successful partial result. Encoding must leave the source data unchanged.

This format does not include notes, barcodes, device-local image/content URIs, database IDs, transaction history, categories without positive inventory, zero-stock or deleted items, rules, memos, or settings. Even the allowed text fields can be private; generated files must never be created, uploaded, or shared automatically. In a future UI, clearly state that the system file picker may list cloud providers. Selection of a destination would be explicit and storage integration needs its own device acceptance test.

The current unused export DAO projections are not an implementation of this contract or a recovery archive. A full backup/restore design would preserve all dependent records, preview and validate before writing, and separately prove a consistent read and atomic rollback. Do not call this report a backup or make it available to an importer.

`inventory-summary-v1.schema.json` is Draft 2020-12; `example-empty.json` and `example-populated.json` use only synthetic data. A strict JSON reader must reject duplicate keys and non-finite numeric tokens before schema validation.

## Verify the examples locally

This optional development check needs Python 3.10 or newer and `jsonschema` with Draft 2020-12 support. Use a disposable virtual environment if the dependency is not already available:

```sh
python3 -m venv /tmp/inventory-summary-verify
/tmp/inventory-summary-verify/bin/python -m pip install jsonschema==4.26.0
/tmp/inventory-summary-verify/bin/python notes/inventory-summary-v1/verify.py -v
```

The script resolves the schema and examples beside itself, so it can also be called with an absolute path from another directory. It does not read any app data or change the Android build or CI.

## Internal mapping prototype

`InventorySummaryMapper.kt` is an experimental pure Kotlin projection outside the application build. It accepts already-captured source rows with an already-computed effective expiry, skips deleted and nonpositive stock, and validates included items and their category ancestry before returning a report model. It does not read Room, define expiry arithmetic, encode JSON, save files, or change application behavior. A future adapter still needs a consistent read of item and category rows and Android verification.

Run the standalone synthetic test with Kotlin/JVM 1.9.24 and Java 17+ from the repository root:

```sh
scratch=$(mktemp -d)
kotlinc notes/inventory-summary-v1/InventorySummaryMapper.kt notes/inventory-summary-v1/MapperCheck.kt -jvm-target 17 -include-runtime -d "$scratch/mapper-test.jar"
java -jar "$scratch/mapper-test.jar"
```
