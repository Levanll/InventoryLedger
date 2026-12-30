# InventoryLedger Next development / 库存盘点 Next 开发（历史记录 / Historical）

> **Superseded 2026-12-30 / 已被原包正式发行策略替代。** The separate Next releases were withdrawn; the current public stable line is the original package [v1.4.4](https://github.com/Levanll/InventoryLedger/releases/tag/v1.4.4). The instructions below are retained as historical development evidence, not the current release workflow or permission to revive Next. Forward-integrate only the original-package candidate and reviewed changes into existing main. Keep any existing Next installation and its data; no uninstall, erase, or automatic cross-package migration.
>
> 独立 Next 公开版本已下架，当前正式线为原包名 v1.4.4。以下保留当时的开发规范作为历史证据，不是恢复 Next 发行的操作依据。后续主线仅前向整合原包候选和经审核改动；保留独立 Next 已安装应用及其数据，禁止卸载、清除或自动跨包迁移。

## Historical development policy / 当时的开发规范

**Only on the independent `next` development line. Never merge Next into legacy
`main`.** The public legacy edition remains `cn.levanll.inventory`; Next is
`cn.levanll.inventory.next` (Kotlin namespace stays `cn.levanll.inventory`).
It installs beside the legacy app with independent private data and settings.
Do not uninstall, overwrite, read or automatically migrate legacy app data.
Next is not yet a released APK or migration mechanism.

## Development and checks

- Branch from the current verified `next`, target pull requests to `next`, and
  review exact changes and tests before merging there. Protect legacy main.
- The ordinary Next checks compile debug Kotlin and run JVM tests, not device
  tests or signed release builds. Verify relevant behavior separately on a fresh
  disposable emulator with synthetic data only. No user database or real device
  is needed for ordinary checks. A green debug build is not a released APK.
- The initial Next package was validated with dual-package synthetic coexistence
  checks on API 34 and API 24, and a separate API 34 Next-only UI/Room regression
  suite. Later product revisions require their own relevant verification.

## Release boundary

- The old public website, `main`, and its latest APK stay on the legacy channel.
  The Next copies of `scripts/create_release.py` and
  `scripts/update_releases.py` are intentionally disabled, including imports
  and dry-run calls. Do not restore, retarget or execute the legacy publishing
  path, or use legacy device/seed scripts with Next or user data.
- Next's updater is intentionally unavailable until a separately reviewed
  independent channel and trusted signer pin are configured. Do not simply
  enable its availability flag; the descriptor and download verification must
  be reviewed as a whole. No legacy latest fallback.
- Future Next publishing requires exact Next package ID, a strictly newer
  versionCode, verified stable Next signer (not the ephemeral debug signer),
  exact immutable source and APK digest/size, and a distinct Next tag/asset
  connected to the strict Next descriptor. It must preserve the old latest
  release before and after publishing (not make Next the legacy latest). No
  signing key access or actual release is performed by ordinary checks.
- Backup/export/import/restore or old data migration must be separately
  designed, reviewed and tested before being promised. Do not delete,
  overwrite or silently transfer legacy data.

---

**仅用于独立的 Next 开发分支 `next`，不得合并至旧版 `main`。**
旧版包名为 `cn.levanll.inventory`，Next 包名为
`cn.levanll.inventory.next`（Kotlin 命名空间保持不变）。两版独立安装，
各自使用私有数据及设置。不卸载、不覆盖、不读取、不自动迁移旧版数据。
Next 尚未正式发布，也不是旧版数据迁移工具。

- 从核验通过的 `next` 开新分支，PR 仅指向 `next`，独立审核精确变更
  与测试后合并；保留旧版主分支。
- 常规 CI 仅编译调试 Kotlin 与运行 JVM 测试，不代表设备或正式签名验证。
  需要实际行为验证时，使用全新一次性模拟器及合成数据，不接触用户数据库。
  初始 Next 通过 API 34/API 24 双包合成共存验证及独立 API 34 界面/Room 回归，
  后续变更仍需对应验证。
- 旧版官方网站、主分支和 latest APK 保持独立。Next 中两份旧发布脚本
  已禁用，包括导入及 dry-run。不得恢复、改绑或执行旧发布路径，
  也不得使用旧设备/演示脚本操作 Next 或用户数据。
- Next 更新渠道未配置前保持不可用，不仅是修改可用标记；
  必须独立审核描述文件、可信签名固定值和下载验证，不请求旧版 latest。
- 未来 Next 发布须核验独立包名、严格递增的 versionCode、稳定签名、
  精确代码版本、APK 摘要和大小，以及独立 tag/资源与严格描述文件；
  发布前后保留旧版 latest 不变。常规 CI 不接触签名密钥、不执行发布。
- 备份、导出、导入、恢复或旧版迁移需独立设计、审核及验证，
  不得承诺尚未实现的功能，不删除、覆盖或静默转移旧版数据。
