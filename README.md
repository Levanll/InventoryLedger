# 库存盘点 · Inventory Ledger

**轻量本地库存管理 · 扫码识别 · 保质期追踪 · 三级分类 ｜ Lightweight offline inventory for Android**

> **开发主线：InventoryLedger Next 1.4.3（versionCode 9，已发布的 Next 预发行版）**。新功能通过独立包名 `cn.levanll.inventory.next` 提供，与旧版 `cn.levanll.inventory` 并行安装，使用独立私有数据库和设置；不会覆盖、读取或自动迁移旧版数据。请保留旧版及其数据。已验收的安装包以 [Releases](https://github.com/Levanll/InventoryLedger/releases) 中实际发布的独立 Next 标签为准（当前已发布的 [Next v1.4.3](https://github.com/Levanll/InventoryLedger/releases/tag/next-v1.4.3) 不含后续开发功能）。Next 仅支持手动安装正式签名 APK，应用内更新渠道仍未配置，不会请求旧版更新；已安装 Next 的用户请勿卸载或清除数据。原包名用户可另行查看已发布的 [v1.4.2 兼容升级版](https://github.com/Levanll/InventoryLedger/releases/tag/legacy-v1.4.2)，下方旧版 v1.4.0 稳定下载渠道不变。当前没有跨包数据迁移或恢复数据的功能。

[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](https://opensource.org/licenses/MIT)
[![Kotlin](https://img.shields.io/badge/Kotlin-1.9.24-7F52FF?style=flat-square&logo=kotlin)](https://kotlinlang.org/)
[![Compose](https://img.shields.io/badge/Compose-BOM%202024.06-4285F4?style=flat-square&logo=jetpackcompose)](https://developer.android.com/jetpack/compose)
[![Room](https://img.shields.io/badge/Room-2.6.1-3DDC84?style=flat-square)](https://developer.android.com/training/data-storage/room)
[![minSdk](https://img.shields.io/badge/minSdk-24-3DDC84?style=flat-square&logo=android)](https://developer.android.com/about/versions/nougat)
[![APK](https://img.shields.io/badge/APK-2.61%20MB-success?style=flat-square)](https://github.com/Levanll/InventoryLedger/releases/latest)
[![i18n](https://img.shields.io/badge/i18n-%E4%B8%AD%E6%96%87%20%7C%20English-00E5A0?style=flat-square)](#)

**中文** ｜ [English](README_EN.md) ｜ **[官方网站](https://levanll.github.io/InventoryLedger/)** ｜ [Releases](https://github.com/Levanll/InventoryLedger/releases)

![Inventory Ledger](docs/images/hero-banner-zh.png)

---

## 10 秒看懂

一款 Android 上的个人库存管理工具：扫码或手输入库，直接在主列表加减数量，**保质期商品自动按临期程度排序并显示剩余天数**，进应用先提醒已过期清单。

以下功能介绍、截图和应用内更新说明以旧版 v1.4.0 为背景；Next 目前仅支持手动安装正式签名 APK，其应用内更新不可用。

和其它库存 App 的区别只有三点：**它认三级分类**（美妆个护 → 护肤 → 精华，同分类的商品永远挨在一起，不被保质期打断）、**它可离线使用**（Room 本地库，无账号无库存云同步；条码商品查询和检查更新可能联网，开发主线手动导出所选文件提供方也可能联网）、**它的数据可解释**（流水只增不删，撤销写补偿记录，月度出入库可追溯到每一条）。

---

## 核心卖点

| | 卖点 | 具体是什么 | 为什么重要 |
|---|---|---|---|
| 🗂 | **三级分类，树形排序** | 一级 → 二级 → 三级（服装 → 上装 → T恤）。分类可自建、改名、删除，系统预置与自建能力完全平等 | 库存一多，二级分类不够用；而三级分类若无正确排序，同级商品会被打散在列表各处 |
| ⏳ | **保质期与临期排序** | 默认关闭，需要时开启；填生产日期 + 保质期天数，自动算到期日。列表内**同分类的商品聚在一起**，组内保质期商品按剩余天数升序，已过期为负数排最前 | 全局临期置顶会把「T恤」和「牛奶」混在一起，找东西时反而更慢 |
| 🔔 | **过期清单主动提醒** | 进入应用即弹窗列出全部已过期商品，带分类路径与过期天数 | 过期的东西不会自己喊你，只能靠系统提示 |
| 📷 | **扫码 + 商品信息查询** | ZXing 纯 Java 解码（不依赖 GMS/ML Kit）。查到商品信息作为**建议卡片**展示，用户点「采用」才写入 | 第三方商品库数据可能错、可能过时，直接写进表单等于把错误变成用户的事实 |
| 🧠 | **条码自学习** | 用户手填或采用建议后，记住「条码 → 名称/品牌/规格/分类」；下次扫同一商品直接带出 | 公开条码库对国产商品覆盖差，但用户自己填过一次的，就永远不用再填 |
| ↔️ | **数量就地增减** | 列表每行右侧直接 `− 1 ＋`，不必进入详情页；减到 0 弹窗询问是否删除 | 最高频的动作是「用掉一个」和「补了几个」，多一次跳转就是多一次摩擦 |
| 🗃 | **已用完分区** | 归零时选「保留记录」的商品收进列表底部一个默认折叠的分区，展开可「恢复」或「删除」 | 用完的东西不该消失得无影无踪，也不该占着主列表；两者之间需要一个折中的位置 |
| ↩️ | **一切可撤销** | 流水只增不删；撤销写入反向补偿记录，历史行数值永不修改。可一键撤销 | 改错了要能退回去，且要能查得到「谁在什么时候改了什么」 |
| 📊 | **月度库存与消耗** | 按月查看出入库笔数和出库笔数环比，可下钻到单商品流水 | 单品明细保留数量和单位，不把不同单位加总 |
| 🌐 | **中英双语，随时切换** | 库存页与统计页右上角都有 `EN` / `中文` 按钮，点击即时生效，不用重启；选择会记住 | 界面文案、分类名、单位、日期格式全部跟随切换，不是只换标题 |
| 📴 | **零账号零云同步** | 库存记录保存在本机 Room 数据库；手动条码查询及所选文件提供方可能联网 | 家庭与小店库存不需要上传到任何服务器 |

---

## 快速开始

### 1. 下载安装（旧版 v1.4.0）

到 [Releases](https://github.com/Levanll/InventoryLedger/releases/latest) 下载旧版 `InventoryLedger-1.4.0.apk`。Next 使用顶部独立发布链接，不能通过旧版渠道更新。

> 安装时系统会提示「未知来源」，需要在设置里允许来自此来源的应用。这是侧载 APK 的正常流程。

### 2. 打开就是空库存

首次启动自动建库并灌入 80 个分类（7 一级 + 20 二级 + 53 三级）与 83 条名称识别规则。不需要任何配置。

### 3. 入库

点右下角 `＋` → 输入名称 → 选数量 → 保存。名称会自动匹配分类（如「牛奶」→ 食品/生鲜/乳制品），不准确可点「修改」手动选。

需要保质期就打开「启用保质期」开关，填生产日期和保质期天数。

### 4. 日常使用

主列表每行右侧直接 `− 1 ＋` 调整数量。减到 0 会弹窗问是否删除商品。

### 系统要求

| 项目 | 要求 |
|---|---|
| 系统 | Android 7.0（API 24）及以上 |
| 存储 | 约 10 MB |
| 权限 | 相机（仅扫码时申请，可拒绝）；网络（条码查询与更新检查）；安装应用（仅更新时） |
| 联网 | 可选。不联网时除条码查询与更新检查外所有功能可用；检查更新可在设置里关闭 |

---

## 界面预览

> 全部截图为浅色模式、已裁去系统状态栏，中英文各一套。

| 库存列表 · 分类分组 + 组内临期优先 | 已过期提醒 · 打开即弹窗 |
|---|---|
| ![列表](docs/images/zh/list.png) | ![过期](docs/images/zh/expired.png) |
| *5 件 T恤聚在一起，组内「已过期 3 天」排最前* | *带三级分类路径与过期天数* |

| 跨分类分组 · 分类优先于临期 | 三级分类选择器 · 缩进表达层级 |
|---|---|
| ![分组](docs/images/zh/list-groups.png) | ![选择器](docs/images/zh/picker.png) |
| *T恤 → 衬衫 → 乳制品，同组内按剩余天数升序* | *一级不缩进，二级缩 16dp，三级缩 32dp* |

| 入库单 · 扫码入口与基础字段 | 保质期设置 · 实时算到期 |
|---|---|
| ![入库](docs/images/zh/inbound.png) | ![保质期](docs/images/zh/expiry.png) |
| *名称自动识别分类，可手动改* | *快捷预设 7/30/90/180/365 天* |

| 月度统计 · 库存量与消耗 | 分类管理 · 可增删改 |
|---|---|
| ![统计](docs/images/zh/stats.png) | ![分类](docs/images/zh/category.png) |
| *可按月切换，点行进明细* | *右侧 ＋ 建子类，✕ 删除，限三级* |

| 已用完 · 归零后仍有去处 |
|---|
| ![已用完](docs/images/zh/usedup.png) |
| *归零时选「保留记录」的商品收在这里，可随时恢复或删除* |

---

## 能力一览

**80 个预置分类 · 83 条识别规则 · 6 张表 · 2 种流水类型**

- **三级分类树**：递归 CTE 生成路径串排序（`00010服装/00011上装/00111T恤`），字典序天然得到先序 DFS，避免 `ORDER BY sort` 导致层级错乱
- **动态分类条**：只渲染 `quantity > 0` 且 `depth = 1` 的分类，由 SQL 统计驱动，不在界面写死
- **数量就地增减**：列表行内 `−/+`，写入 `reason='MANUAL'` 流水，与出库记录共享同一套统计口径
- **归零不删商品**：数量为 0 后从主列表移出，但数据保留；选「保留记录」的商品收进「已用完」分区，可随时恢复或删除，历史流水与月度统计始终可追溯
- **保质期现算**：到期时间不落库，由 `production_date + shelf_life_days` 实时计算，避免日期改了过期时间不跟着变
- **条码三级数据源**：本地自学习库 → 已入库商品 → 联网（Open Food Facts / go-upc），本地优先
- **月度聚合**：按 `[月初, 下月初)` 半开区间统计，撤销记录计入（撤销出库 = 消耗被抵消）

---

## 为什么需要它

手机自带的备忘录建不了分类，专业 WMS 又太重。

| 场景 | 备忘录 | 专业库存软件 | 本项目 |
|---|---|---|---|
| 记「牛奶还有几盒」 | 手写一行，改要重写 | 需要先建 SKU、录供应商 | 列表直接 `−/+` |
| 分类到「精华」这一层 | 做不到 | 需要配置类目树 | 预置 53 个三级分类，可增删改 |
| 知道哪瓶要过期了 | 靠自己算 | 需要启用批次管理 | 填一次保质期，列表永远显示剩余天数 |
| 扫码录入 | 做不到 | 通常要付费账号 | 免费，且不依赖 Google 服务 |
| 数据在哪 | 云端（别人的服务器） | 云端 | 本机 Room 数据库 |

---

## 架构概览

```text
┌──────────────────────────────────────────┐
│ MainActivity                             │
│ enableEdgeToEdge → InventoryTheme → VM   │
└───────────────────┬──────────────────────┘
                    │
        ┌───────────▼────────────┐
        │ MainScreen（2 Tab）     │
        │ 库存 / 统计 + 入库浮层   │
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
    │ 唯一状态持有者，所有写操作走协程   │
    └───────┬──────────────────────────┘
            │
    ┌───────▼──────────────────────────────────┐
    │ 领域层                                    │
    │ InventoryService  入库三分支/加减/撤销     │
    │ ClassifyService   n-gram 切词 + 规则学习   │
    │ CategoryService   分类增删改 + 迁移        │
    │ StatsService      月度聚合 + 环比          │
    │ BarcodeLookup    三级数据源 + 负缓存      │
    └───────┬──────────────────────────────────┘
            │
    ┌───────▼──────────────────────────────────┐
    │ Room（SQLite）                            │
    │ item / stock_record / category / rule /   │
    │ barcode_memo / form_memo                  │
    └──────────────────────────────────────────┘
```

两条硬边界：

- **所有写操作经 `withTransaction()`**：入库、加减、撤销、分类变更全部在事务内，任一失败整体回滚
- **撤销只写补偿记录**：`stock_record` 是只增表，撤销时插入一条反向记录，并把原记录 `reverted_by` 指向它。历史行数值永不修改，保证可审计

---

## 项目结构

```text
InventoryLedger/
├── app/src/main/java/cn/levanll/inventory/
│   ├── data/
│   │   ├── entity/          6 张表实体
│   │   ├── dao/             ItemDao / CategoryDao / RecordDao / BarcodeDao
│   │   └── db/              AppDatabase（4 个版本迁移）+ 三级分类种子
│   ├── domain/
│   │   ├── Models.kt        实体、错误码、YearMonth、ExpiryStatus
│   │   ├── InventoryService 入库三分支 / 数量调整 / 撤销
│   │   ├── ClassifyService  n-gram 识别 + 权重学习
│   │   ├── CategoryService  分类增删改 + 商品迁移
│   │   ├── StatsService     月度库存与消耗聚合
│   │   └── BarcodeLookup    三级数据源查询 + 自学习
│   ├── i18n/
│   │   ├── I18n.kt          语言状态 + 持久化
│   │   ├── CategoryNames.kt 分类名中英对照
│   │   └── UnitNames.kt     单位中英对照
│   └── ui/
│       ├── MainViewModel    单一状态源（StateFlow）
│       ├── InventoryScreen  列表 + 保质期徽标 + 过期弹窗
│       ├── InboundScreen    扫码/保质期/三级分类/条码冲突
│       ├── StatsScreen      月度统计 + 明细分页
│       ├── CategoryManage   分类树维护
│       ├── ScanScreen       CameraX + ZXing
│       └── theme/Widgets    主题与通用组件
├── docs/images/             界面截图（zh/ 与 en/ 各一套）
├── scripts/                 图标生成器、截图辅助
├── keystore/                签名文件（.gitignore 排除）
└── app/proguard-rules.pro   R8 混淆规则
```

几个值得注意的位置：

| 路径 | 说明 |
|---|---|
| `AppDatabase.kt` | 4 个版本的迁移链 + 幂等种子（用 `seed_version` 守卫，升级不覆盖用户改动） |
| `CategoryDao.listForPick()` | 递归 CTE 生成路径串排序，这是三级分类正确成组的关键 |
| `ItemDao.search()` | 三级排序键：分类树 → 有保质期优先 → 剩余天数升序 |
| `BarcodeLookupService` | 负缓存用 `NotFound` 哨兵（`ConcurrentHashMap` 不允许 null value） |
| `ScanScreen.decodeBitmap()` | 用 `ImageProxy.toBitmap()` 而非手工解析 YUV 平面 |
| `I18n.kt` | 语言用 Compose 状态承载并持久化，切换不重建 Activity |

---

## 技术栈

| 维度 | 选择 | 理由 |
|---|---|---|
| 语言 | Kotlin 1.9.24 | 官方推荐，协程简化异步与事务 |
| UI | Jetpack Compose（BOM 2024.06） | 声明式，列表与表单状态同步成本低 |
| 数据库 | Room 2.6.1（SQLite） | 编译期校验 SQL，支持递归 CTE 与迁移 |
| 扫码 | ZXing 3.5.3 + CameraX 1.3.4 | **不依赖 GMS / ML Kit**，HarmonyOS 等无 Google 服务的设备也能用 |
| 构建 | AGP 8.5.2 + Gradle 8.9 + KSP | KSP 替代 KAPT，编译更快 |
| 混淆 | R8（`isMinifyEnabled = true`） | APK 从 17.67 MB 降至 **2.61 MB** |
| 签名 | v1 + v2 + v3，RSA 2048 | 兼容 Android 7.0 到 14 |

**运行时零额外依赖**：除 AndroidX 与 ZXing 外无第三方库。

---

## 文档导航

| 文档 | 面向谁 | 内容 |
|---|---|---|
| [设计方案](docs/设计方案.md) | 开发者 / 评审 | 数据模型、事务纪律、分类机制、边界取舍 |
| [页面规格](docs/页面规格.md) | UI / 开发 | 线框、控件规格、状态矩阵、交互细节 |
| [CHANGELOG.md](CHANGELOG.md) | 所有人 | 版本变更记录 |
| [SECURITY.md](SECURITY.md) | 安全研究者 | 漏洞报告渠道 |
| [LICENSE](LICENSE) | 所有人 | MIT |

---

### Next 逻辑恢复文档（开发功能，尚未包含在 v1.4.3）

设置 → 本地检查与恢复文档 → 保存恢复文档。先手动选择文件位置，返回本页再次确认，才会读取并保存当前完整六表逻辑数据（含出入库流水、备注、保留的零库存及已删除记录、分类、规则、条码及表单备忘、编号序列），并回读校验。文件未加密、未脱敏，文字可能含私密或类似凭据的信息，所选提供方可能上传云端；不含实际图片、应用设置或独立凭据存储。上限 8 MiB、10 万行、每个文字字段 64 KiB；失败或取消可能留下空文件或未完成文件。仅用于保存、尚不支持导入、恢复、旧版迁移；请勿因导出而卸载或清除原有数据。实际发布以独立签名 APK 的验收为准。

## 已知限制

| 限制 | 原因 | 影响 |
|---|---|---|
| 条码查询对国产商品覆盖有限 | Open Food Facts 以欧美食品为主；go-upc 是逆向 HTML 解析，站点改版会失效 | 查不到时手填即可，**填过一次后本地自学习库会记住** |
| 未接入商业条码库 | 那类服务（阿里云、UPCitemdb 等）需付费 Key | 覆盖率约 60-70%，非 100% |
| 不支持多仓库 | 设计目标是个人 / 家庭 / 小店主 | 超出一个存放地点时需自行拆分 |
| 不做系统通知 | 需要通知权限，个人场景收益不抵打扰 | 过期提醒只在打开应用时出现 |
| 无库存云同步、尚不支持导入与恢复 | 隐私优先；开发主线可手动保存逻辑恢复文档 | 换机当前仍需重新录入，不应依赖导出文件进行恢复 |

---

## 后续规划

### 已在路上

- [ ] **条码识别增强** —— 接入支持国产条的商业库作为可选数据源（需用户自备 Key）
- [ ] **Widget** —— 桌面小组件显示临期商品数量

### 考虑中

- [ ] 批量编辑（多选改分类）
- [ ] 图片附件（拍商品照片留档，当前字段已预留）
- [ ] 深浅色主题手动切换（当前跟随系统）

### 明确不做

- ❌ 账号体系、云同步、多设备
- ❌ 供应链、采购单、财务记账
- ❌ 广告、统计埋点、崩溃上报
- ❌ 效期批次管理（需要批次维度，会让录入成本翻倍）

---

## 隐私速览

| 问题 | 答案 |
|---|---|
| 会上传数据吗？ | 没有账号、库存云同步或埋点；库存记录保存在本机 Room 数据库。用户主动保存恢复文档时，所选文件提供方可能上传云端。用户发起条码查询时，本地未命中可能联网查询；详见下一行。旧版 v1.4.0 启动时若开启了检查更新，会向 GitHub 请求版本信息，不发送库存记录 |
| 会联网吗？ | 用户发起条码查询时，本地未命中可能向 `openfoodfacts.org` 与 `go-upc.com` 发送条码；服务提供方同时会收到常规连接信息（例如 IP 地址和 User-Agent），不代表匿名联网。旧版 v1.4.0 另有可关闭的启动更新检查，向 `api.github.com` 请求版本信息 |
| 可以完全离线用吗？ | 库存核心功能可离线使用。条码联网查询、旧版 v1.4.0 检查更新及依赖网络的所选文件提供方可能不可用 |
| 权限有哪些？ | 相机（仅扫码）、网络（条码查询与更新检查）、安装应用（仅应用内更新时）。**没有存储、通讯录、定位、通知权限** |
| 数据在哪？ | 公开旧版的私有数据库是 `/data/data/cn.levanll.inventory/databases/inventory.db`；开发主线 Next 使用 `cn.levanll.inventory.next` 的独立应用私有目录，不读取旧版数据库 |
| 怎么彻底删除？ | 卸载应用即可，系统会一并清除私有目录 |

---

## 贡献

欢迎 Issue 与 PR。三条约定：

1. **不引入新的第三方运行时依赖**（AndroidX + ZXing 已经够用）
2. **所有写操作必须经 `withTransaction()`**，不允许裸写数据库
3. **撤销必须走补偿记录**，不允许修改或删除历史流水行

### 缺陷报告

提交前请先看[已有 Issues](https://github.com/Levanll/InventoryLedger/issues)。报告里附上：

- 设备型号与 Android 版本
- 复现步骤
- `adb logcat -d -b crash` 的输出（如果有崩溃）

---

## 致谢

- [ZXing](https://github.com/zxing/zxing) —— 纯 Java 条码解码，无需 Google 服务
- [CameraX](https://developer.android.com/jetpack/androidx/releases/camera) —— 相机预览与帧分析
- [Room](https://developer.android.com/training/data-storage/room) —— 编译期校验的 SQLite 封装
- [Open Food Facts](https://world.openfoodfacts.org/) —— 开放商品数据库
- 所有报告过问题的用户

---

## 许可证

本项目基于 **[MIT License](LICENSE)** 发布，Copyright (c) 2026 Levanll。

你可以自由使用、修改、分发、商用，包括闭源分发；保留版权声明与许可证文本即可。

> **关于下载安装。** MIT 许可证按「现状」提供软件，不附带任何担保。APK 为个人开发者签名，未上架任何应用商店。安装前请确认来源可信。

---

**[⬆ 回到顶部](#库存盘点--inventory-ledger)**
