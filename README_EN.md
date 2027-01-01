# Inventory Ledger

**Lightweight offline inventory for Android — barcode scan · expiry tracking · 3-level categories**

> **Original-package stable release: [InventoryLedger v1.4.8](https://github.com/Levanll/InventoryLedger/releases/tag/v1.4.8) (versionCode 14)**, released 2027-01-01 with application ID `cn.levanll.inventory` and the original official signing certificate. Install over the original app; **do not uninstall or clear its data**. If you have the separate Next app (`cn.levanll.inventory.next`), keep it and its data. This edition does not read or automatically migrate its private database and provides no cross-package migration, backup, import or restore.

[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](https://opensource.org/licenses/MIT)
[![Kotlin](https://img.shields.io/badge/Kotlin-1.9.24-7F52FF?style=flat-square&logo=kotlin)](https://kotlinlang.org/)
[![Compose](https://img.shields.io/badge/Compose-BOM%202024.06-4285F4?style=flat-square&logo=jetpackcompose)](https://developer.android.com/jetpack/compose)
[![Room](https://img.shields.io/badge/Room-2.6.1-3DDC84?style=flat-square)](https://developer.android.com/training/data-storage/room)
[![minSdk](https://img.shields.io/badge/minSdk-24-3DDC84?style=flat-square&logo=android)](https://developer.android.com/about/versions/nougat)
[![APK](https://img.shields.io/badge/APK-3.09%20MB-success?style=flat-square)](https://github.com/Levanll/InventoryLedger/releases/tag/v1.4.8)
[![i18n](https://img.shields.io/badge/i18n-%E4%B8%AD%E6%96%87%20%7C%20English-00E5A0?style=flat-square)](#)

[中文](README.md) ｜ **English** ｜ **[Official site](https://levanll.github.io/InventoryLedger/en/)** ｜ [Releases](https://github.com/Levanll/InventoryLedger/releases)

![Inventory Ledger](docs/images/hero-banner-en.png)

---

## The 10-second version

A personal inventory app for Android: add items by scanning a barcode or typing, adjust quantities right in the list, and **expiring items are tracked and sorted by urgency** — with an expired-item summary every time you open the app.

The following core-feature examples and screenshots are from the historical original v1.4.0 and are not exhaustive verification of the v1.4.8 UI. v1.4.5 added a temporary read-only stocktake checklist and viewing the barcode already recorded locally in an item's journal. v1.4.6 added Show unchecked only / Show all to the checklist while preserving the full category denominator and valid review marks. Filter and marks reset on leaving, foreground loss or read failure; they do not modify stock, save checklist progress or verify physical quantities. v1.4.7 improves the statistics header, language switch, category management and settings by adapting to available width and font scale, stacking on narrow screens or with larger text while preserving existing actions and inventory logic. v1.4.8 adds a movement-kind filter in an item's History (All, Inbound, Outbound, Adjustment, Unknown), using the recorded kind within the currently loaded window of up to 50 records. It preserves row order and the loaded denominator and shows matching counts; no match does not rule out older records. Rereading, a new item or leaving resets the selection. No new history query, stock write or persistence.

Manually download this officially signed APK. The restored original-package checker runs only with consent. Missing or denied consent starts no update check; valid existing consent may allow automatic checks under channel conditions (24-hour throttle) or manual checks. v1.4.8 has one APK and no separate descriptor required by the new channel. The public signed APK was anonymously downloaded in full and its digest and size verified; the actual in-app online update check, download and system installer flow have not been accepted. Install manually.

Three things set it apart from other inventory apps: **it understands three category levels** (Beauty & Care → Skincare → Serum, with same-category items always grouped together and never split by expiry), **routine inventory management works offline** (local Room database, no account, no cloud sync — barcode lookup and consent-gated update checks are optional network functions), and **its data is auditable** (records are append-only, undo writes a compensating entry, and monthly movements trace back to the individual transaction).

---

## Why it exists

A notes app can't do categories. A professional WMS is far too heavy.

| Scenario | Notes app | Professional inventory software | This project |
|---|---|---|---|
| "How much milk is left?" | Type a line, rewrite to change | Create SKU, add supplier first | Tap `−/+` in the list |
| Categories down to "Serum" | Not possible | Configure a category tree | 53 level-3 categories built in, fully editable |
| Which bottle expires soon? | Track it yourself | Enable batch management | Enter shelf life once, remaining days always shown |
| Scan to enter | Not possible | Usually needs a paid account | Free, and no Google services required |
| Where is my data | Cloud (someone else's server) | Cloud | Local Room database on device |

---

## Features

| | Feature | What it actually does | Why it matters |
|---|---|---|---|
| 🗂 | **Three category levels** | Level 1 → 2 → 3 (Clothing → Tops → T-Shirts). Categories can be created, renamed, deleted; built-in and user-made behave identically | Two levels run out fast once inventory grows; and without correct tree ordering, items of the same category scatter across the list |
| ⏳ | **Expiry with in-group sorting** | Off by default, enable when needed; enter production date + shelf life and the expiry date is computed. **Same-category items stay together**; within a group, items with expiry sort by remaining days, expired (negative) first | Global expiry-first sorting mixes "T-shirt" with "Milk" — it makes finding things slower, not faster |
| 🔔 | **Expired summary on launch** | Opening the app shows every expired item with its category path and days overdue | Expired things never speak up on their own |
| 📷 | **Barcode scan + product lookup** | Pure-Java ZXing decoding (no GMS / ML Kit). Lookup results appear as a **suggestion card** — nothing is written until you tap "Use" | Third-party product data can be wrong or stale; writing it straight into the form turns someone else's error into your inventory fact |
| 🧠 | **Barcode self-learning** | Once you type or accept a product, the app remembers barcode → name/brand/spec/category; the next scan fills everything in | Public barcode databases are thin outside the US/EU, but anything you entered once you never enter again |
| ↔️ | **Inline quantity stepper** | Tap `− 1 ＋` directly on each row — no detail screen. Reaching zero prompts to delete | The most frequent actions are "used one" and "bought a few"; every extra screen transition is friction |
| 🗃 | **Used-up section** | Items kept at zero collect in a collapsed section at the bottom of the list, where they can be restored or deleted | Used-up things should neither vanish without a trace nor occupy the main list — there needs to be a middle place |
| ↩️ | **Undo eligible stock movements** | Eligible stock records can be undone with a reversing entry and a link on the original record; historical quantities are not rewritten | Reverse a supported mistake and trace each adjustment |
| 📊 | **Monthly stock & usage** | See monthly inbound and outbound record counts, and compare outbound record counts to the previous month | Per-item transactions still show quantities with their units; unlike units are not added together |
| 🌐 | **Chinese / English, switchable** | Both the Inventory and Stats headers carry an `EN` / `中文` toggle. Takes effect immediately, no restart, and the choice is remembered | Labels, category names, units and date formats all follow — not just the page title |
| 📴 | **No account, no cloud** | Inventory records stay in the local Room database; barcode lookup and consent-gated update checks are optional network functions | Routine inventory management does not require uploading stock records |

---

## Quick start

### 1. Download (v1.4.8 original-package stable)

Get [`InventoryLedger-1.4.8.apk`](https://github.com/Levanll/InventoryLedger/releases/download/v1.4.8/InventoryLedger-1.4.8.apk) (3,090,827 bytes) from the [official release](https://github.com/Levanll/InventoryLedger/releases/tag/v1.4.8). Check the package, version and original signer. Install over the original app; do not uninstall or clear data.

APK SHA-256: `94a157334669f25c6d6edff0c85ac800899fcdfab5d64b06a93d99a613025597`

**Signed acceptance for this release:** Actual original-package v1.4.7 → v1.4.8 in-place upgrade passed with the same UID in an isolated Android 14 (API 34) synthetic fixture. The six tables, schema, sequences and preferences matched after installation, first launch and restart. One item retained quantity 3 and three history records; one actual add increased stock to 4 with exactly one new inbound record retained after restart. [Signed upgrade and core-operation acceptance](https://github.com/Levanll/InventoryLedger/actions/runs/53119454134). [464 independent JVM tests (41 named methods, including 8 journal methods)](https://github.com/Levanll/InventoryLedger/actions/runs/53115019425) passed, as did the separate [152 direct journal Android 14 synthetic debug stages](https://github.com/Levanll/InventoryLedger/actions/runs/52951868123) (six display profiles in both languages) and [40 actual InventoryScreen integration stages](https://github.com/Levanll/InventoryLedger/actions/runs/52958714937) (normal display profile in both languages, active and used-up History entry, filtering, reread and reset), with typed fixture data preserved. Historical v1.4.7 statistics [80 stages](https://github.com/Levanll/InventoryLedger/actions/runs/52905581399) and v1.4.6 stocktake [debug route in both languages](https://github.com/Levanll/InventoryLedger/actions/runs/52902043732) were verified separately. No real user data, guarantee for every device or data shape, or proof of signed-candidate journal UI, live scanner providers, in-app online updates or restore.

**Historical acceptance (target v1.4.5):** Actual original-package v1.4.4 → v1.4.5 in-place upgrades passed in an isolated Android 14 (API 34) environment. Same UID; in four independent runs with a broader synthetic fixture, the six tables, schema, sequences and preferences remained equal before launch, after first launch and after restart (the data-retention stages passed; some later UI automation did not complete). A separate item retained quantity 3 and three stock-history records. One actual post-upgrade add increased stock to 4 with exactly one new inbound record retained after restart. [v1.4.5 signed upgrade and stock-operation acceptance](https://github.com/Levanll/InventoryLedger/actions/runs/52893810062). No real user data was used. This is not a guarantee for every device or data shape and does not verify live scanner providers or the in-app online update flow.

**Historical acceptance (target v1.4.4, not direct upgrades to v1.4.8):** Actual signed v1.4.0 and v1.4.2 upgrades passed on cloud Android 14: same UID, six tables/schema/sequences, quantity, three stock-history records, controlled synthetic barcode memory and preferences retained, then a stock increase and restart passed. A separate offline upgrade from prior allowed update consent retained consent and auto-check throttle; one manual check changed only its timestamp and restart passed. These are representative synthetic fixtures, not every data shape (e.g. zero-stock/deleted rows); no real user data was used. [Two-version acceptance](https://github.com/Levanll/InventoryLedger/actions/runs/52736200127) · [Allowed-consent offline acceptance](https://github.com/Levanll/InventoryLedger/actions/runs/52739661354).

> Android will warn about installing from an unknown source. Allow it for your file manager or browser — this is the normal side-loading flow.

### 2. First launch on a fresh install

On a fresh install, the database is created with 80 categories (7 level-1, 20 level-2, 53 level-3) and 83 name-recognition rules. No configuration needed.

### 3. Add something

Tap the `＋` button → type a name → set quantity → save. The category is matched automatically (e.g. "Milk" → Food / Fresh / Dairy); tap "Change" if it's wrong.

Turn on **Track expiry** to enter a production date and shelf life.

### 4. Day to day

Adjust quantities with `−/+` on each row. Reaching zero asks whether to delete the item.

### 5. Physical count, stocktake checklist and statistics

In an item row on the Inventory page, select **Count** to open single-item physical counting. Enter the **absolute counted quantity**, not an increase or decrease, and review recorded stock, the count difference and resulting stock. Only explicit confirmation submits a correction; a successful nonzero difference is recorded as one `ADJUST` movement, not an ordinary IN or OUT. Cancel before confirmation to make no change; an unchanged quantity writes no adjustment, and a zero count retains the item and history. Counting cannot increase expiry-tracked items; use ordinary inbound for a new batch. If a submitted outcome is unconfirmed, check current stock and history before trying again.

Open Stats → Settings → Stocktake checklist, manually read recorded stock and check reviewed items by category. Switch between Show unchecked only and Show all without changing the full category denominator. Checks live only in the current foreground page; they do not verify actual quantities or write stock. Return to the inventory page to adjust quantities. The Statistics header, language switch, category management and Settings adapt to available width and font scale.

### Requirements

| Item | Requirement |
|---|---|
| OS | Android 7.0 (API 24) and above |
| Storage | About 10 MB |
| Permissions | Camera (requested only when scanning, can be denied); Network (barcode lookup and update checks); Install apps (in-app updates only) |
| Network | Optional. Routine inventory management works offline; external barcode lookup and in-app updates need a network; update checks can be turned off |

---

## Screenshots

> Historical v1.4.0 UI examples in light mode, cropped to remove the status bar; not every v1.4.8 screen is represented.

| Inventory list · grouped by category | Expired on launch |
|---|---|
| ![list](docs/images/en/list.png) | ![expired](docs/images/en/expired.png) |
| *Five T-shirts grouped; "Expired 3d" sorts first within the group* | *With category path and days overdue* |

| Category grouping · category beats expiry | Category picker · indentation shows depth |
|---|---|
| ![groups](docs/images/en/list-groups.png) | ![picker](docs/images/en/picker.png) |
| *T-Shirts → Shirts → Dairy, sorted by days left within each group* | *Level 1 flush, level 2 indented 16dp, level 3 by 32dp* |

| Add stock · scan entry and fields | Expiry · computed live |
|---|---|
| ![inbound](docs/images/en/inbound.png) | ![expiry](docs/images/en/expiry.png) |
| *Category auto-detected from the name, editable* | *7/30/90/180/365 day presets* |

| Monthly stats · stock and usage | Category management · full CRUD |
|---|---|
| ![stats](docs/images/en/stats.png) | ![category](docs/images/en/category.png) |
| *Switch months, tap a row for details* | *＋ adds a child, ✕ deletes, three levels max* |

| Used up · zeroed items still have a home |
|---|
| ![used up](docs/images/en/usedup.png) |
| *Items kept at zero collect here and can be restored or deleted at any time* |

---

## Capabilities

**80 preset categories · 83 recognition rules · 6 tables · 3 record types (IN/OUT/ADJUST)**

- **Three-level category tree**: a recursive CTE builds a path string (`00010Clothing/00011Tops/00111T-Shirts`) whose lexical order equals pre-order DFS — avoiding the layer scrambling that `ORDER BY sort` produces
- **Dynamic category chips**: rendered from SQL stats for `quantity > 0` at `depth = 1` only; nothing is hard-coded in the UI
- **Inline quantity adjustment**: writes a `reason='MANUAL'` record, sharing the same accounting as everything else
- **Zeroing never deletes**: at quantity 0 the item leaves the main list but the row is kept; choosing "Keep record" files it under the **Used up** section, where it can be restored or deleted, and history and monthly stats always resolve
- **Expiry computed, not stored**: expiry is derived from `production_date + shelf_life_days` so editing the shelf life can never desynchronise a stored expiry timestamp
- **Three-tier barcode source**: local self-learned cache → existing items → network (Open Food Facts / go-upc), local first
- **Monthly aggregation**: the half-open interval `[month start, next month start)` counts IN and OUT records separately, with per-item quantities. Compensating entries count according to their own type. Undoing an OUT adds IN without erasing the original OUT; undoing an IN adds OUT. Month-over-month comparison counts OUT records, not net consumption or sums across different units.
- **i18n without Activity recreation**: a Compose `mutableStateOf` language holder, persisted in SharedPreferences. Switching re-composes in place, so no screen state is lost

---

## Architecture

```text
┌──────────────────────────────────────────┐
│ MainActivity                             │
│ I18n.init → enableEdgeToEdge → Theme → VM│
└───────────────────┬──────────────────────┘
                    │
        ┌───────────▼────────────┐
        │ MainScreen (2 tabs)    │
        │ Inventory / Stats      │
        └───┬────────────────┬───┘
            │                │
    ┌───────▼──────┐  ┌──────▼───────┐
    │ InventoryScreen│ │ StatsScreen  │
    │ InboundScreen  │ │ CategoryManage│
    │ ScanScreen     │ │ DetailScreen │
    └───────┬──────┘  └──────┬───────┘
            │   StateFlow     │
    ┌───────▼─────────────────▼───────┐
    │ MainViewModel                    │
    │ Single state holder              │
    └───────┬──────────────────────────┘
            │
    ┌───────▼──────────────────────────────────┐
    │ Domain layer                              │
    │ InventoryService  inbound / adjust / undo │
    │ ClassifyService   n-gram matching         │
    │ CategoryService   tree CRUD + migration   │
    │ StatsService      monthly aggregation     │
    │ BarcodeLookup    3-tier lookup            │
    └───────┬──────────────────────────────────┘
            │
    ┌───────▼──────────────────────────────────┐
    │ Room (SQLite): item / stock_record /      │
    │ category / category_rule / barcode_memo / │
    │ form_memo                                 │
    └──────────────────────────────────────────┘
```

Two hard boundaries:

- **Every write goes through `withTransaction()`** — inbound, adjust, undo, category changes. Any failure rolls the whole thing back
- **Undo writes a compensating record** — `stock_record` is append-only. Undo inserts the reverse entry and points the original's `reverted_by` at it. History values are never mutated, which is what makes the audit trail real

---

## Project layout

```text
InventoryLedger/
├── app/src/main/java/cn/levanll/inventory/
│   ├── data/
│   │   ├── entity/          6 tables
│   │   ├── dao/             ItemDao / CategoryDao / RecordDao / BarcodeDao
│   │   └── db/              AppDatabase (4 migrations) + seed data
│   ├── domain/
│   │   ├── Models.kt        entities, error codes, YearMonth, ExpiryStatus
│   │   ├── InventoryService inbound branches / adjust / undo
│   │   ├── ClassifyService  n-gram matching + weight learning
│   │   ├── CategoryService  tree CRUD + item migration
│   │   ├── StatsService     monthly aggregation
│   │   └── BarcodeLookup    3-tier lookup + self-learning
│   ├── i18n/
│   │   ├── I18n.kt          language state, persisted
│   │   ├── CategoryNames.kt zh/en category map
│   │   └── UnitNames.kt     zh/en unit map
│   └── ui/
│       ├── MainViewModel    single source of truth (StateFlow)
│       ├── InventoryScreen  list + expiry badge + expired dialog
│       ├── InboundScreen    scan / expiry / picker / barcode conflict
│       ├── StatsScreen      monthly stats + details
│       ├── CategoryManage   tree maintenance
│       ├── ScanScreen       CameraX + ZXing
│       └── theme/Widgets
├── docs/images/             screenshots (zh/ and en/)
├── scripts/                 icon generator, screenshot helper
├── keystore/                signing (git-ignored)
└── app/proguard-rules.pro   R8 rules
```

Notable spots:

| Path | Why it matters |
|---|---|
| `AppDatabase.kt` | Four-version migration chain plus an idempotent seed guarded by `seed_version` |
| `CategoryDao.listForPick()` | Recursive CTE path string — this is what keeps three-level categories correctly grouped |
| `ItemDao.search()` | Three sort keys: category tree → has-expiry first → remaining days |
| `BarcodeLookupService` | Negative cache uses a `NotFound` sentinel (`ConcurrentHashMap` rejects null values) |
| `ScanScreen.decodeBitmap()` | Uses `ImageProxy.toBitmap()` rather than hand-parsing YUV planes |
| `I18n.kt` | Language as Compose state, persisted — no Activity recreation |

---

## Tech stack

| Area | Choice | Reason |
|---|---|---|
| Language | Kotlin 1.9.24 | Coroutines for transactions and IO |
| UI | Jetpack Compose (BOM 2024.06) | Declarative; state and form stay in sync cheaply |
| Database | Room 2.6.1 (SQLite) | Compile-time SQL validation, recursive CTE, migrations |
| Scanning | ZXing 3.5.3 + CameraX 1.3.4 | **No GMS / ML Kit** — works on HarmonyOS and other devices without Google services |
| Build | AGP 8.5.2 + Gradle 8.9 + KSP | KSP instead of KAPT |
| Minification | R8 (`isMinifyEnabled = true`) | v1.4.8 signed APK: **3,090,827 bytes** |
| Signing | Original official signer; v2/v3 verified | minSdk 24; actual in-place upgrade acceptance on Android 14 |

**Runtime dependencies:** AndroidX, ZXing and the original updater's Apache HttpCore5 5.4.4 plus SLF4J 1.7.36.

---

## Known limitations

| Limitation | Cause | Impact |
|---|---|---|
| Barcode coverage is limited for non-US/EU goods | Open Food Facts skews to Western groceries; go-upc is reverse-engineered HTML that breaks when the site changes | Type it in when lookup fails — **the local self-learning cache remembers it after the first time** |
| No commercial barcode database | Those services require paid API keys | Roughly 60–70% coverage, not 100% |
| Single location only | Designed for personal / household / small-shop use | Split into separate items if you keep stock in multiple places |
| No system notifications | Needs notification permission; the interruption isn't worth it for personal use | Expiry reminders appear when you open the app |
| No cloud sync, no export | Privacy first, plus avoiding backend cost | Switching phones means re-entering data |

---

## Roadmap

### Planned

- [ ] **Better barcode coverage** — add a commercial source as an optional provider (bring your own key)
- [ ] **Home-screen widget** — show the count of expiring items

### Considering

- [ ] Batch edit (multi-select and re-categorise)
- [ ] Image attachments (the `image_uri` column already exists)
- [ ] Manual light/dark override (currently follows the system)

### Explicitly out of scope

- ❌ Accounts, cloud sync, multi-device
- ❌ Supply chain, purchase orders, bookkeeping
- ❌ Ads, analytics, crash reporting
- ❌ Batch/lot tracking (it would double the data-entry cost)

---

## Privacy

| Question | Answer |
|---|---|
| Does it upload my data? | No account, inventory cloud sync or analytics; inventory records remain in the local Room database. User-initiated barcode lookup may use the network on a local miss. Consent-gated original-package update checks request version metadata from GitHub without sending inventory records |
| Does it use the network? | Barcode lookup may send the barcode to `openfoodfacts.org` and `go-upc.com`; approved update checks use the fixed `api.github.com` version endpoint. Providers can see connection metadata such as IP, time and User-Agent; this is not anonymous networking. Missing or denied consent starts no new update check; switching off cannot guarantee that an already-dispatched request is unsent |
| Can I use it fully offline? | Routine inventory management works offline. External barcode lookup and updates require a network; live update success is not promised for this release |
| What permissions? | Camera (scanning), network (lookup and update checks), and install apps (in-app updates only). **No storage, contacts, location or notification permissions** |
| Where is the data? | The original package uses its private database (e.g. `/data/data/cn.levanll.inventory/databases/inventory.db`); separate Next data remains private to that app, not read or migrated here. Ordinary Android cloud backup is not enabled; device-transfer behavior may vary by device and settings and recovery is not guaranteed |
| How do I delete everything? | Uninstalling the relevant app removes its private directory on this device but does not guarantee deletion of copies elsewhere. Do not uninstall or clear data for an in-place upgrade |

---

## Contributing

Issues and pull requests are welcome. Three ground rules:

1. **Avoid unnecessary new runtime dependencies** (do not replace the reviewed updater dependencies without review)
2. **Every write must go through `withTransaction()`** — no bare database writes
3. **Undo must use a compensating record** — never mutate or delete historical rows

### Reporting bugs

Please check [existing issues](https://github.com/Levanll/InventoryLedger/issues) first. Include:

- Device model and Android version
- Steps to reproduce
- `adb logcat -d -b crash` output if it crashed

---

## Credits

- [ZXing](https://github.com/zxing/zxing) — pure-Java barcode decoding, no Google services required
- [CameraX](https://developer.android.com/jetpack/androidx/releases/camera) — camera preview and frame analysis
- [Room](https://developer.android.com/training/data-storage/room) — compile-checked SQLite
- [Open Food Facts](https://world.openfoodfacts.org/) — open product database
- Everyone who reported a problem

---

## License

Released under the **[MIT License](LICENSE)**, Copyright (c) 2026 Levanll.

Free to use, modify, distribute and sell, including in closed-source form. Keep the copyright notice and licence text.

> **About installing.** The MIT licence provides this software "as is", without warranty. The APK is signed by an individual developer and is not published on any app store. Verify the source before installing.

---

**[⬆ Back to top](#inventory-ledger)**
