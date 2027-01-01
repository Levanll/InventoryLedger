# 更新日志

本项目遵循 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/) 格式，版本号遵循 [语义化版本](https://semver.org/lang/zh-CN/)。

## [1.4.8] - 2027-01-01 / 原包正式版 · Original-package stable

- **商品流水按类型筛选**：在当前已读取的最多 50 条流水中切换全部、入库、出库、调整、未知，按记录本身的类型筛选，保持原记录顺序、字段和本次读取分母。较早记录仍可能存在；无筛选结果不表示完整历史为空。筛选仅在本次打开的流水窗口内有效，重读、新商品或离开后重置；不新增查询、库存修改、历史重算或持久化。
- **Filter item-journal movements**: choose All, Inbound, Outbound, Adjustment or Unknown within the latest up to 50 already-read records, by recorded kind. Row order and recorded fields are retained and the denominator counts only this read. Older records may exist; no filter match is not proof of an empty full history. Selection is transient and resets on reread, a new item or leaving; no new query, stock change, history reconstruction or persistence.
- 验证 / Evidence: [464 JVM / 8 named journal methods](https://github.com/Levanll/InventoryLedger/actions/runs/52949585117), [152/152 isolated Android 14 debug stages](https://github.com/Levanll/InventoryLedger/actions/runs/52951868123) across six display profiles in both languages on the direct journal component/controller/reader route; standard [main CI](https://github.com/Levanll/InventoryLedger/actions/runs/52955597337) passed. The [actual full InventoryScreen integration](https://github.com/Levanll/InventoryLedger/actions/runs/52958714937) passed 40/40 stages in a separate isolated Android 14 debug fixture at a normal 400×800 display profile in both languages, covering actual active and used-up History entry, filters, reread/reset/reopen, typed six-table/schema/sequence/preference preservation and cleanup. 独立未签名验收 / Independent no-upload unsigned witness [464 JVM / 41 named methods](https://github.com/Levanll/InventoryLedger/actions/runs/53115019425) passed; no production MainActivity or signed-candidate journal UI claim. No actual-user data, new backup or restore, or live updater/provider claim.
- 正式发行原包 `cn.levanll.inventory`、versionCode 14、原签名 API24–34 验证通过；唯一 [正式 APK](https://github.com/Levanll/InventoryLedger/releases/download/v1.4.8/InventoryLedger-1.4.8.apk) 匿名完整下载 3,090,827 字节，SHA-256 `94a157334669f25c6d6edff0c85ac800899fcdfab5d64b06a93d99a613025597`。单一 APK 手动覆盖安装，不卸载、清除或自动迁移独立 Next；无独立更新描述文件。 Original package/signature retained, one exact public APK verified anonymously in full; manual in-place installation only, no automatic migration or updater/provider claim.
- **签名覆盖升级实测 / Signed upgrade acceptance:** [Android 14 原包 v1.4.7 → v1.4.8 / actual in-place upgrade](https://github.com/Levanll/InventoryLedger/actions/runs/53119454134)，隔离合成数据同 UID；六表、架构、序列及偏好保留，库存 3 与三条流水保留，实际加 1 至 4 精确新增一条入库记录并重启保留。 Same UID; representative synthetic typed continuity, quantity 3 and three records retained, exactly one actual +1 to 4 and one inbound record preserved after restart. No guarantee for every device or data shape.

## [1.4.7] - 2026-12-31 / 原包正式版 · Original-package stable

- **统计页响应式标题**：根据可用宽度与字体缩放调整标题、语言切换、分类管理及设置入口；窄屏或较大字号时纵向排列，保留现有操作，不改库存数据逻辑、架构／迁移、备份、更新通道或安装权限。
- **Responsive statistics header**: the title, language switch, category management and settings adapt to available width and font scale, stacking on narrow screens or with larger text. Existing actions and inventory logic, schema/migrations, backup policy, update channel and installer permissions are unchanged.
- 正式发行原包名 `cn.levanll.inventory`、versionCode 13、原正式签名已核验（API24–34）；单一正式 APK 已公开并匿名完整下载核对大小和 SHA-256。手动覆盖安装，不卸载、清除或自动迁移独立 Next；无独立更新描述文件，不宣称应用内实际在线更新、下载／系统安装、扫码服务或新备份／恢复能力。 Original package and signer retained; one public APK verified anonymously in full, manual in-place install only; no automatic Next migration or claim of in-app online update, system install, scanner providers or new backup/restore.
- 验证 / Evidence: [independent formal checks](https://github.com/Levanll/InventoryLedger/actions/runs/52916698002), 460 JVM tests, zero skips/errors/failures, 37 named methods; [isolated actual Android 14 debug UI route](https://github.com/Levanll/InventoryLedger/actions/runs/52905581399), one test across five display profiles and two locales, 80/80 stages, cleanup passed. Synthetic debug profile evidence, not a signed-candidate Stats visual route or actual-user data/provider acceptance.
- **签名覆盖升级实测 / Signed upgrade acceptance:** [Android 14 原包 v1.4.6 → v1.4.7 / actual in-place upgrade](https://github.com/Levanll/InventoryLedger/actions/runs/52920269249)，隔离合成数据、同 UID、六表／架构／序列／偏好保留；库存 3 与三条流水保留，升级后实际加 1 至 4，精确新增一条入库记录并重启保留。 Same UID; exact six-table, schema, sequence and preference continuity; quantity 3 and three records retained, one actual +1 to 4 with exactly one new inbound record retained after restart. No real user data or guarantee for all devices/data shapes.

## [1.4.6] - 2026-12-31 / 原包正式版 · Original-package stable

- **临时盘点清单新增仅显示未查看**：统计 → 设置 → 分类盘点工作清单，在手动读取后可切换“仅显示未查看／显示全部”。勾选后隐藏当前范围内已查看商品；已查看数与总数仍按完整所选分类计算。切换分类和成功重新读取时保留本次筛选与仍完全匹配的有效标记；显示全部后可取消勾选。全部已查看与没有保留商品的提示不同。勾选与筛选仍仅在本次前台页面内存，离开、失去前台或读取失败后重置。不修改库存、数据库、设置、联网或保存盘点进度，不证明实物数量正确。
- 正式发行原包名 `cn.levanll.inventory`、versionCode 12，原正式签名已核验；数据库架构／迁移、备份策略、更新通道及安装权限未改。正式 APK 已公开（单一 APK，无独立更新描述文件），请手动覆盖安装，不卸载、清除或自动迁移独立 Next。签名 APK 完整摘要与公开资产元数据相符；不承诺应用内真实线上更新检查、下载、安装及恢复能力。
- **Show unchecked only in the temporary stocktake checklist**: Stats → Settings → Stocktake checklist. After a manual read, switch between Show unchecked only and Show all. Checked rows are hidden within the selected scope while the reviewed count and denominator still use the full selected category. The filter and exactly matching valid marks survive category switches and successful rereads; show all to uncheck. All reviewed is distinct from no retained items. Filter and marks are foreground-page memory only and reset on leaving, foreground loss or read failure. No stock, database, settings or network change, persisted checklist progress or physical-count verification.
- Original-package stable release `cn.levanll.inventory`, versionCode 12, original official signer verified; schema, migrations, backup policy, update channel and installer permissions unchanged. The one signed APK is public, with no separate update descriptor. Install manually over the original app; do not uninstall, clear or automatically migrate separate Next. The verified signed APK's digest matches public asset metadata; no claim of live in-app update checks, download, installation or restore.
- 验证 / Evidence: [independent formal checks](https://github.com/Levanll/InventoryLedger/actions/runs/52901088151), 457 JVM tests, zero skips/errors/failures, 12 named stocktake methods; [actual disposable Android 14 debug route](https://github.com/Levanll/InventoryLedger/actions/runs/52902043732), both locales in normal profile, full LazyColumn data-key membership, filter/marks/category/reread/foreground and re-entry reset, exact logical data/schema/sequences/preferences unchanged except deliberate language change. Synthetic debug fixtures only; this UI evidence is not a signed-candidate stocktake-filter route, narrow-profile, TalkBack, network or actual-user data acceptance. Exact candidate standard CI and independent unsigned witness also passed.
- **签名覆盖升级实测 / Signed upgrade acceptance:** [Android 14 原包 v1.4.5 → v1.4.6 / actual in-place upgrade](https://github.com/Levanll/InventoryLedger/actions/runs/52909907179)，隔离合成数据、同 UID、六表／架构／序列／偏好保留；库存 3 与三条流水保留，升级后实际加 1 至 4，精确新增一条入库记录并重启保留。 Same UID; exact six-table, schema, sequence and preference continuity; quantity 3 and three records retained, one actual +1 to 4 with exactly one new inbound record retained after restart. No real user data or guarantee for all devices/data shapes.

## [1.4.5] - 2026-12-31 / 原包正式版 · Original-package stable

- **临时盘点清单**：从统计页的设置进入，手动读取记录库存（最多 500 条保留商品及 500 类别，含零库存，不含已删除商品）；按全部或具体分类查看，保留商品编号、名称、规格、单位与记录数量。仅在内存中标记已查看，重新读取仅保留完全相同的已观察行标记，离开／失去前台／读取失败后清除。不会修改库存、生成盘点流水、自动校正、保存盘点进度或证明实际货架数量；超过限制不显示部分清单。
- **商品流水中的已记录条码**：主动打开某商品流水后，展示本机该商品当前记录的条码（仍按现有最近 50 条流水查看）。保留前导零、大小写和可显示符号；未记录或不支持显示时明确提示，不改写条码、不判断唯一性或商品实际身份、不新增扫描、复制、分享或联网查询。
- 正式发行原包名 `cn.levanll.inventory`、versionCode 11，原正式签名已核验；架构、迁移、备份策略及更新通道逻辑未改变。正式 APK 已公开，发行仍为单一 APK，无独立更新描述文件；请手动覆盖安装，不卸载、清除或自动迁移独立 Next。公开 APK 已匿名完整下载并核验摘要；应用内真实线上检查、下载、系统安装及新增备份／恢复能力未验收。
- **签名覆盖升级实测**：Android 14（API 34）隔离合成数据，从原包 v1.4.4 → v1.4.5 直接覆盖升级。同 UID、六表、架构／序列、偏好；四次独立较广样本在升级前、首次启动和重启后的完整逻辑数据保留阶段均通过（后续 UI 自动化未完成，本结论只覆盖已通过的保留阶段）。另一次单商品真实 UI 测试，库存 3 与三条历史流水保留，升级后实际加 1 至 4，精确新增一条入库流水并在重启后保留。未使用真实用户数据；不保证所有设备／数据形态，也不证明扫码服务、应用内在线更新成功。
- **Temporary stocktake checklist**: Settings from Stats opens an explicit read of recorded stock (up to 500 retained items and 500 categories, including zero stock and excluding deleted items). View all or one exact category, with item ID, name, specification, unit and recorded quantity. Review marks are memory-only; rereading retains marks only for exactly equal observed rows, and leaving, observed foreground loss or read failure clears state. No stock correction, inventory journal record, saved checklist progress or proof of physical counts; over-limit data is not shown as a partial list.
- **Recorded barcode in the item journal**: opening an item's journal explicitly shows its current locally recorded code alongside the existing recent 50 records. Preserves leading zeros, case and supported punctuation; missing or unsupported display is explicit. No barcode write, uniqueness or physical-identity inference, new scanner, copying, sharing or online lookup.
- Original-package stable release `cn.levanll.inventory`, versionCode 11, verified original official signer; schema, migrations, backup policy and update-channel logic unchanged. One public APK with no independent update descriptor. Install manually over the original app; do not uninstall, clear or automatically migrate separate Next. The public APK was downloaded anonymously and its full digest verified; no accepted in-app live check, download, system-installer flow or new backup/restore claim.
- **Signed in-place upgrade evidence:** original v1.4.4 → v1.4.5 on an isolated Android 14 (API 34) guest; same UID and equality of six tables, schema, sequences and preferences before launch, after first launch and after restart in four independent runs with a broader synthetic fixture (the retention stages passed; later UI automation did not complete, so this is retention evidence only). A separate genuine UI single-item sample retained quantity 3 and three history records; one post-upgrade add changed quantity to 4 with exactly one new inbound record retained after restart. No actual user data was used. No universal compatibility, live scanner-provider or online-update success claim.
- 验证 / Evidence: [formal checks](https://github.com/Levanll/InventoryLedger/actions/runs/52747002651) on the exact merged feature tree: 454 JVM tests / 31 specified methods, zero skips/errors/failures, compile including AndroidTest/R8; [combined Android 14 debug UI](https://github.com/Levanll/InventoryLedger/actions/runs/52748530463) on a disposable owned synthetic guest, both application languages in a normal profile and one combined actual route, exact tested logical data preserved aside from the deliberate language preference change. These formal and debug UI checks are separate from the signed-candidate acceptance below; they do not establish scanner/provider, narrow-profile or TalkBack acceptance.
- [本版原签名覆盖与新增库存验收 / Signed upgrade and stock-operation acceptance](https://github.com/Levanll/InventoryLedger/actions/runs/52893810062) · 四次较广样本数据保留阶段 / Four broader-fixture retention stages: [1](https://github.com/Levanll/InventoryLedger/actions/runs/52801486319), [2](https://github.com/Levanll/InventoryLedger/actions/runs/52803566914), [3](https://github.com/Levanll/InventoryLedger/actions/runs/52807449427), [4](https://github.com/Levanll/InventoryLedger/actions/runs/52810706516) · [正式 Release / Stable release](https://github.com/Levanll/InventoryLedger/releases/tag/v1.4.5)。
- `InventoryLedger-1.4.5.apk`：3,074,443 bytes，SHA-256 `179d7476319f0bf44c947a696c70065dbf60b58698725bae022821303709c38f`。

## [1.4.4] - 2026-12-30 / 原包正式版 · Original-package stable

- 正式发布原包名 `cn.levanll.inventory`（versionCode 10），沿用原正式签名。完善实盘盘点与流水、只读补货和临期筛选、搜索、数量输入与商品流水查看。
- 实际签名 v1.4.0、v1.4.2 覆盖升级验收：Android 14 云端两条独立路径均通过，同 UID、六表及架构/序列、库存及三条流水、受控条码记忆和偏好保留；升级后新增库存与重启通过。另独立通过已允许更新设置的离线覆盖升级、自动检查节流、一次手动检查仅改变检查时间戳和重启。均为代表性合成数据验收，未使用真实用户数据，不覆盖所有数据形态（如零库存／软删除）。
- 本次手动下载安装正式签名 APK。新原包更新检查仅经同意执行，拒绝或未授权不发起检查，既有有效允许在满足通道条件时可自动检查（24 小时节流）或手动检查。发行仅一个 APK，无新版更新通道所需独立描述文件；真实线上 HTTP、未来下载与系统安装未验收。不提供备份、导入、恢复或跨包迁移；请保留原应用和已安装的独立 Next 数据，不要卸载或清除。
- Original-package `cn.levanll.inventory` (versionCode 10), original official signer. Improved physical counts and audit history, read-only restock and expiry filtering, inventory search, quantity entry and item journal review.
- Independent Android 14 cloud signed upgrades from v1.4.0 and v1.4.2 passed same-UID data and preference retention, including six tables/schema/sequences, stock, three history records and controlled barcode memory; subsequent stock increase and restart passed. A separate prior-allowed offline upgrade retained consent and auto-check throttle, one manual check changed only its timestamp, and restart passed. Representative synthetic fixtures, not all data shapes; no real user data.
- Manually install the official signed APK. Checks require consent; absent or denied consent starts no update check, while prior allowed consent can enable automatic (24-hour throttle) or manual checks under channel conditions. One APK, no independent descriptor for the new channel; live HTTP, future download and system installation have not been accepted. No backup, import, restore or cross-package migration. Keep original and any separate Next app data; do not uninstall or clear it.

[正式 Release / Stable release](https://github.com/Levanll/InventoryLedger/releases/tag/v1.4.4) · [双旧版验收 / Upgrade acceptance](https://github.com/Levanll/InventoryLedger/actions/runs/52736200127) · [已允许更新离线验收 / Allowed-consent offline acceptance](https://github.com/Levanll/InventoryLedger/actions/runs/52739661354)

## [Next 1.4.3] - 历史记录，已下架 / Historical, withdrawn

独立 Next 后曾公开发布，已下架；当前正式发行回到原包名，本节保留当时的候选记录，不提供 Next 下载或迁移。

The separate Next build was later publicly released and has been withdrawn. Current stable releases use the original package; this section preserves the historical candidate record only.

> 当时记录：独立 Next 包名 `cn.levanll.inventory.next`，versionCode 9；正式安装包尚须完成签名和发布验收。原包名稳定渠道及手动兼容升级版不变。

### 改进 / Improved

- **临期清单**：增加全部、已过期、紧急临期（剩余不超过 3 个整天）、临期（剩余 4–7 个整天）的数量和筛选；保留原始快照顺序、记录编号，区分清单本身为空与当前筛选无匹配。刷新或重新打开后恢复全部；只查看已录入日期，不判断商品实际安全状况，不改变库存。已完成隔离 Android 14 / API 34 三种合成场景的中英文验证。
- **内部恢复基础**：新增受限的完整逻辑快照文档写入基础，尚未提供可供用户调用的备份导出或恢复入口。不能将其视为可用的备份、恢复或跨包迁移功能。

- **Expiry review:** Adds counts and filters for All, Expired, Urgent (3 or fewer whole days left) and Expiring soon (4–7 whole days left). Preserves snapshot order and record identifiers, distinguishes an empty review from an empty filtered result, and resets to All on refresh or reopen. Uses recorded dates only, not an assessment of actual product safety; does not change stock. Three synthetic Android 14 / API 34 scenarios passed in Chinese and English.
- **Internal recovery foundation:** Adds a bounded logical snapshot document-writing foundation without a user-accessible backup export or restore route. This is not usable backup, restore or cross-package migration.

## [1.4.0] - 2026-11-13

新增应用内更新：发现新版本后可一键下载安装。

### 新增

- **更新检查**：启动时向 GitHub Releases 查询最新版本（语义化版本比较，不是字符串比较）。首次启动会询问是否允许，拒绝则**一次都不发请求**；也可随时在设置里关闭
- **应用内下载安装**：检测到新版本后可直接在应用内下载、校验、唤起系统安装器，不必手动去浏览器
- **安装包校验**：下载完成后比对文件大小与本应用签名，不一致立刻提示重试，而不是让用户走到系统安装器才看到看不懂的报错
- **自动清理**：下载的安装包放在 `cacheDir`，**下次启动时删除 24 小时前的**。不在安装后立刻删 —— 安装是异步的，立刻删会与系统读取抢跑导致「解析包时出现问题」
- **设置面板**：统计页右上角 `⋯` 进入。含检查更新开关、版本号（有新版时显示「(有更新)」）、语言切换

### 变更

- **权限新增** `REQUEST_INSTALL_PACKAGES`：应用内安装 APK 必需，Android 8+ 首次更新时系统会询问一次
- README / 站点 / SECURITY 的「完全离线」表述加限定：联网用于条码查询与检查更新，两者都可关闭、都可失败
- 站点首页副标题「不联网也能用」改为「断网可用」，第 3 张能力卡标题「完全离线」改为「离线优先」

### 说明

更新检查是**唯一**会主动发起的网络请求。它违反不了「不上传库存数据」这条，但确实改变了「除条码查询外不联网」的字面承诺 —— 文档已同步如实描述。

---

## [1.3.1] - 2026-11-10

修掉 1.3.0 发布后审查发现的问题。核心一条：空库存时「已用完」分区不显示。

### 修复

- **空库存时「已用完」分区消失**：主列表的空状态判断只看 `items`，所以把**最后一个**商品减到 0 并选「保留记录」后，界面显示「还没有商品」，分区连同「恢复 / 删除」入口一起消失 —— 这恰恰是 1.3.0 想解决的问题，只是在空库存场景下仍然存在。改为「主列表与已用完都为空」才算空库存
- **条码改名后同会话再扫仍是旧名**：改名走的是 `renameItemAndMemo`，它只写 `barcode_memo` 表、不清内存缓存（原路径 `remember()` 末尾有 `cache.remove`）。本次会话早先扫过该条码时，再扫会命中旧缓存、把旧名称填回表单。新增 `BarcodeLookupService.invalidate()`，改名成功后调用

### 变更

- **站点滚动带副本补 `aria-hidden`**：新增的已用完截图在副本位置漏了标记，屏幕阅读器会把同一张图读两遍
- **`scripts/create_release.py`**：修重跑时 DELETE 返回 204 空 body 导致的崩溃；docstring 里的 `--body-file` 改为实际存在的 `--body`
- **`scripts/uihelp.py`**：临时文件不再写死到已归档的 `test-artifacts/`，改用系统临时目录
- **HANDOFF**：移除写死的 SHA 与过期的文件数（25 → 26）

---

## [1.3.0] - 2026-11-10

归零商品有了真正的去处，中英双语补齐到错误提示与流水备注。

### 新增

- **「已用完」分区**：数量归零且用户选择「保留记录」的商品，收进列表底部一个默认折叠的分区。此前它们会直接从列表消失，用户点了「保留」却看不到任何东西，这个选项形同虚设。现在展开可见，并提供「恢复」与「删除」两个动作
- **从已用完恢复**：点「恢复」把商品加回 1 件并写一条入库流水，历史归属不变

### 修复

- **「保留记录」后列表不刷新**：归零弹窗的「保留记录」只关闭弹窗，没有重新查询。加上归零写入发生在列表刷新之后，那一刻「已用完」还查不到这条，用户看不到任何变化。现在归零后补一次刷新
- **错误提示在英文模式下仍是中文**：`AppException` 原来只携带一条中文消息，约 30 处业务校验在英文界面下都显示中文。改为中英双文案，`message` 按当前语言动态返回
- **流水备注中英混杂**：`stock_record.note` 写入的是硬编码中文（「列表快速加量」「列表快速减量」等），英文模式明细页会显示中文。改为写入稳定的英文键，显示时按语言翻译；历史数据里的中文原文同样能被翻译
- **分类路径二级分类未翻译**：商品只有一级 + 二级分类时，二级名称没有走翻译表，英文模式下显示中文
- **扫码页英文文案残缺**：权限拒绝提示的英文串写成了「未获得相机权限，无法Scan」
- **删除确认弹窗正文未翻译**：第一段是硬编码中文
- **条码冲突弹窗正文未翻译**：「已有商品」「你改为」两行是硬编码中文

### 变更

- **R8 规则包名修正**：`proguard-rules.pro` 里写的是 `com.example.inventory.**`，实际包名是 `cn.levanll.inventory`，四条 keep 规则此前完全无效。修正后 `AppException` / `ErrCode` / `ModelsKt` 确认保留原名
- **所有写操作收进事务**：`renameItemAndMemo`（改名 + 条码记忆）、`saveLastUnit`（表单记忆）、条码命中计数、全量种子写入，此前都在事务外。补上后与「所有写操作走 `withTransaction()`」的约定一致
- **`allowBackup` 改为 `false`**：此前为 `true`，库存数据库会进系统云备份，与「数据只在本机」的产品主张矛盾
- APK 体积 2.61 MB（新增「已用完」分区与双语错误文案后微增 0.01 MB）

### 安全

- **keystore 密码更换**：此前明文写在 `HANDOFF.md` 并推送到公开仓库。已通过 `keytool -storepasswd` 更换，证书指纹未变，已安装用户仍可覆盖安装。文档中不再出现密码

---

## [1.2.0] - 2026-11-10

库存列表支持两级折叠，并新增一个可拖动的滚动指示条。

### 新增

- **两级分类折叠**：一级与二级分类都能折叠，整行可点（不必精确点中箭头）。折叠后显示「已折叠」与商品数，收起也知道里面有多少
- **滚动指示条**：列表右缘常驻一条指示器，滑块长度按可见比例计算，能看出自己在整个列表的位置
- **拖动定位**：指示条可直接拖动，按下变粗到 7dp 并加深，拖到底就是列表底
- **两级视觉区分**：一级用实底 44dp、二级用浅底 38dp 且缩进 26dp，不加缩进到商品行以避免层级混淆
- **商品行跟随二级缩进**：商品卡片按所属二级分类缩进，避免看起来「属于整条一级分类」

### 修复

- **分类 chips 从不显示**：`listRootStats()` 用 `JOIN item ON i.category_id = c.id AND c.depth = 1` 关联，但商品的 `category_id` 指向最末级分类（如「T恤」），永远不等于一级分类 id，查询恒返回空。改用递归 CTE 把商品向上回溯到所属一级分类再聚合
- **列表项 key 不稳定**：key 里带 `updatedAt`，每次加减数量都会让 Compose 认为这是另一个条目，销毁节点重建，造成卡顿。改为只用 `id`
- **侧边条拖动卡顿**：原实现每次拖动事件都 `launch` 协程并实时读 `firstVisibleItemIndex`，形成正反馈抖动。改为拖动起点快照 + 单协程消费 + CONFLATED 通道
- **侧边条拖不到底**：拖动距离与条目索引量纲错配。改为滑块行程映射
- **侧边条上下留白不等**：底部误用了列表的 96dp 内容留白，导致滑块悬在半空。改为上下各 10dp

### 变更

- README 首图改为 1280×420 的 banner，与项目配色一致，中英文各一张
- 新增 `scripts/make-banner.ps1` 生成首图

---

## [1.1.0] - 2026-11-10

界面全面支持英文，并修复一批会影响使用的缺陷。

### 新增

- **中英双语**：库存页与统计页右上角均有 `EN` / `中文` 切换按钮，点击即时生效，不重启应用、不丢失当前页面状态
- **语言持久化**：选择写入 SharedPreferences，冷启动保持上次选择（1.0.0 无此机制，重启即回落中文）
- **分类名英文化**：80 个预置分类全部提供英文名（服装 → Clothing，美妆个护 → Beauty & Care，精华 → Serum）
- **单位英文化**：9 个单位按语言显示（件 → pcs，盒 → box，毫升 → ml），数据库内仍存中文以保证步进算法与历史数据一致
- **日期格式本地化**：月份标签中文用 `2026年11月`、英文用 `Nov 2026`；明细时间中文用 `11月10日 14:30`、英文用 `Nov 10, 14:30`

### 修复

- **语言重启丢失**：语言状态只存在内存，冷启动回落到中文，英文用户每次都要重新切换
- **保质期区块中文残留**：英文模式下预设按钮与到期预测仍显示「7 天」「预计 … 到期」，是漏接的文案
- **统计页中文残留**：`2026年11月`、`全部流水（21 条）`、`入库 6 · 出库 0`、`结存 6` 在英文模式下未翻译
- **过期弹窗分类路径残留**：英文模式下弹窗内的分类路径仍为中文
- **Toast 提示未翻译**：约 20 条操作提示（撤销、删除、改名冲突等）只有中文，英文用户看不到发生了什么
- **冗余依赖**：移除 `com.journeyapps:zxing-android-embedded`（自带 Activity 与旧版 Camera API，与本项目 Compose 全屏扫码页重复，且代码中从未调用）

### 变更

- APK 体积 2.60 MB（移除冗余依赖 `zxing-android-embedded` 后，抵消了新增双语文案带来的增长）
- README 拆分为中文（`README.md`）与英文（`README_EN.md`）两份，各自引用对应语言的界面截图
- 界面截图统一为浅色模式并裁去系统状态栏，中英文各 8 张

---

## [1.0.0] - 2026-11-09

首个发布版本。

### 新增

- **三级分类树**：80 个预置分类（7 一级 + 20 二级 + 53 三级），递归 CTE 路径串排序保证同级商品永远相邻
- **分类管理**：分类可新建、重命名、删除；系统预置与自建分类能力完全平等；删除前检查子分类与商品，需先迁移
- **保质期追踪**：默认关闭，开启后填生产日期与保质期天数，自动计算到期日；列表显示剩余天数徽标，按临期程度分档配色
- **临期排序**：分类分组优先，组内有保质期的商品排在前面，按剩余天数升序，已过期为负数排最前
- **启动过期提醒**：进入应用即弹窗列出全部已过期商品，带分类路径与过期天数
- **扫码入库**：CameraX 预览 + ZXing 解码，不依赖 GMS / ML Kit；支持 EAN-13 / UPC-A / EAN-8 / UPC-E / CODE-128
- **条码商品查询**：三级数据源（本地自学习库 → 已入库商品 → Open Food Facts / go-upc）；查到的信息作为建议卡片，用户点「采用」才写入
- **条码自学习**：用户手填或采用建议后记住条码与商品信息的映射，下次扫码直接带出
- **条码冲突处理**：扫码命中已有商品后改名，弹窗三选项（改为新名称 / 这是另一件商品新建条目 / 沿用原名）
- **数量就地增减**：列表每行内 `−/+` 直接调整，减到 0 弹窗询问是否删除
- **撤销机制**：流水只增不删；撤销写入反向补偿记录，历史行数值永不修改
- **月度统计**：月度库存量与月度消耗两个视角，支持切换月份、下钻到单商品流水、消耗环比
- **深色模式**：跟随系统自动切换

### 技术

- Room 4 个版本迁移链（v1 → v4），幂等种子用 `seed_version` 守卫，升级不覆盖用户改动
- 所有写操作经 `withTransaction()`，任一失败整体回滚
- R8 混淆配置，APK 从 17.67 MB 降至 2.60 MB
- 正式签名（v1 + v2 + v3），RSA 2048，有效期 100 年

### 修复

开发期发现并修复的问题，记录备查：

- **ImageProxy 解析错误**：手工按 `width` 连续读取 Y 平面时忽略了 `rowStride` 对齐补齐，导致图像斜切，ZXing 在错误数据中解出 8 位假码（如 `02224020`）。改用 `ImageProxy.toBitmap()` 由 CameraX 处理跨距
- **排序错误**：早期版本将保质期置于排序首位，导致保质期商品跳出分类分组跑到列表顶部，同分类商品被拆散。改为三级排序键：分类树 → 有保质期优先 → 剩余天数
- **状态覆盖**：`refreshInventory()` 在协程启动前捕获状态快照，异步完成后用旧快照赋值，覆盖了并发写入的 `expiredOnLaunch`，导致过期弹窗不显示。改为赋值时重新读取当前状态
- **ConcurrentHashMap NPE**：负缓存把「查不到」存为 null，`ConcurrentHashMap` 不允许 null value 直接抛 NPE。改用 `NotFound` 哨兵对象
- **分类选择器层级错乱**：`ORDER BY sort` 让二级分类（sort 11,12）插在一级（sort 10,20）之间。改用递归 CTE 生成路径串排序
- **edge-to-edge 遮挡**：`enableEdgeToEdge()` 后未加 `statusBarsPadding()`，标题栏与保存按钮被状态栏遮挡且触摸被拦截。补上 insets 处理后正常
- **浮层图标不可见**：Compose 浮层不继承 Scaffold 的 `LocalContentColor`，Icon 默认 tint 在深色下与背景同色。显式指定 `onSurface`
- **R8 与 Room 冲突**：部分唯一索引（带 `WHERE` 子句）不被 Room schema 校验识别，升级时抛 `IllegalStateException`。改为实体声明普通索引 + 迁移脚本重建

### 已知限制

- 条码查询对国产商品覆盖率约 60-70%，商业条码库需付费 Key
- 不支持多仓库、云同步、系统通知
- 不提供数据导出（换机需重装并重新录入）

---

## 版本说明

- **1.4.x** —— 原包稳定版；v1.4.4 恢复按同意执行的更新检查，本次手动下载安装，独立 Next 已下架
- **1.3.x** —— 「已用完」分区 + 双语补全
- **1.2.x** —— 两级折叠与滚动指示条
- **1.1.x** —— 中英双语
- **1.0.x** —— 首个稳定版本，仅中文