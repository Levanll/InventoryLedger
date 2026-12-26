# 库存盘点兼容版 1.4.2 / InventoryLedger compatibility 1.4.2

发布候选；必须通过实际旧版正式 APK 的覆盖升级验收后才发布。

- 包名保持 `cn.levanll.inventory`，versionCode 8；仅使用原版正式签名正常覆盖安装，不迁移数据库，不支持先卸载再安装。
- 保留已合并的 Next 1.4.1 功能：实盘盘点及流水、本地只读补货和临期检查、搜索与分类层级筛选、库存流水和已删除商品只读查看。恢复合约检查仅为检查，非恢复功能。
- 当前应用内更新关闭，仅手动安装可信正式签名包。请勿卸载旧版或清除数据。独立 Next 包 `cn.levanll.inventory.next` 和其库存保持不变，本版不会将数据迁移到 Next。
- Android 7.0（API 24）以上。不提供备份、导出或恢复；换机不能假定库存数据保留。

---

Release candidate; publication requires actual in-place upgrade acceptance from the original signed public APK.

- The original package `cn.levanll.inventory` is retained, versionCode 8. Install over the original app using the original trusted signer; no database migration. Do not uninstall the old app first.
- Includes merged Next 1.4.1 features: physical count and audit history, read-only restock and expiry, search and hierarchy filtering, item journal and read-only removed-item review. Recovery contract review is inspection only, not restore.
- In-app updates are disabled; manually install only a verified officially signed APK. Do not clear app data. The separate Next package `cn.levanll.inventory.next` and its inventory remain unchanged; there is no transfer into Next.
- Android 7.0 (API 24) or newer. Backup, export and restore are not supported; do not assume data survives a device change.
