# 库存盘点 · Inventory Ledger

**轻量本地库存管理 · 扫码识别 · 保质期追踪 · 三级分类 ｜ Lightweight offline inventory for Android**

> **原包名正式版：[库存盘点 v1.4.8](https://github.com/Levanll/InventoryLedger/releases/tag/v1.4.8)（versionCode 14）**，包名 `cn.levanll.inventory`，沿用原正式签名，已于 2027-01-01 发布。请直接覆盖安装，**不要卸载原应用或清除数据**。若已安装独立 Next（`cn.levanll.inventory.next`），请保留该应用及其数据；本版不读取或自动迁移其私有库，不提供跨包迁移、备份、导入或恢复。

[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](https://opensource.org/licenses/MIT)
[![Kotlin](https://img.shields.io/badge/Kotlin-1.9.24-7F52FF?style=flat-square&logo=kotlin)](https://kotlinlang.org/)
[![Compose](https://img.shields.io/badge/Compose-BOM%202024.06-4285F4?style=flat-square&logo=jetpackcompose)](https://developer.android.com/jetpack/compose)
[![Room](https://img.shields.io/badge/Room-2.6.1-3DDC84?style=flat-square)](https://developer.android.com/training/data-storage/room)
[![minSdk](https://img.shields.io/badge/minSdk-24-3DDC84?style=flat-square&logo=android)](https://developer.android.com/about/versions/nougat)
[![APK](https://img.shields.io/badge/APK-3.09%20MB-success?style=flat-square)](https://github.com/Levanll/InventoryLedger/releases/tag/v1.4.8)
[![i18n](https://img.shields.io/badge/i18n-%E4%B8%AD%E6%96%87%20%7C%20English-00E5A0?style=flat-square)](#)

**中文** ｜ [English](README_EN.md) ｜ **[官方网站](https://levanll.github.io/InventoryLedger/)** ｜ [Releases](https://github.com/Levanll/InventoryLedger/releases)

![Inventory Ledger](docs/images/hero-banner-zh.png)

---

## 10 秒看懂

一款 Android 上的个人库存管理工具：扫码或手输入库，直接在主列表加减数量，**保质期商品自动按临期程度排序并显示剩余天数**，进应用先提醒已过期清单。

以下基础功能介绍和截图沿用原版 v1.4.0 示例，不是 v1.4.8 界面逐项验收。v1.4.5 已加入临时只读盘点清单和商品流水中的本机已记录条码；v1.4.6 新增盘点清单“仅显示未查看／显示全部”，保持完整分类分母与仍有效的本次标记。离开、失去前台或读取失败后重置，不修改库存、不保存盘点进度，也不验证实物数量是否正确。v1.4.7 优化统计页标题、语言切换、分类管理、设置入口：根据实际可用宽度与字体缩放调整排列，窄屏／大字时纵向排列，保留既有操作和库存数据逻辑。 v1.4.8 在商品的历史记录中新增类型筛选（全部、入库、出库、调整、未知），仅按当前已读取最多 50 条记录本身的类型筛选，保持记录顺序和本次分母，显示匹配数；无匹配不代表更早没有记录。重读、新商品或离开后重置，不新增历史查询、库存修改或持久化。

本次请手动下载正式签名 APK。新版原包更新检查仅在明确允许后执行；拒绝或未授权不发起检查，既有有效允许在满足通道条件时可自动检查（24 小时节流）或手动检查。v1.4.8 的发行只包含一个 APK，不含新版更新通道所需独立描述文件；公开正式签名 APK 已匿名完整下载并核对摘要和大小，但应用内真实线上更新检查、下载与系统安装尚未验收，请手动安装。

和其它库存 App 的区别只有三点：**它认三级分类**（美妆个护 → 护肤 → 精华，同分类的商品永远挨在一起，不被保质期打断）、**日常库存管理可离线**（Room 本地库，无账号无云同步，条码查询可选，经同意的更新检查可关闭）、**它的数据可解释**（流水只增不删，撤销写补偿记录，月度出入库可追溯到每一条）。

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
| ↩️ | **可撤销库存操作** | 对符合条件的库存流水提供撤销，写入反向补偿记录并标记原流水；历史数量不改写 | 改错了能在支持的范围内退回，还能追溯每次调整 |
| 📊 | **月度库存与消耗** | 按月查看出入库笔数和出库笔数环比，可下钻到单商品流水 | 单品明细保留数量和单位，不把不同单位加总 |
| 🌐 | **中英双语，随时切换** | 库存页与统计页右上角都有 `EN` / `中文` 按钮，点击即时生效，不用重启；选择会记住 | 界面文案、分类名、单位、日期格式全部跟随切换，不是只换标题 |
| 📴 | **零账号零云同步** | 库存记录在本机 Room 数据库；条码查询及经同意的更新检查是可选联网功能 | 日常库存管理无需上传库存记录 |

---

## 快速开始

### 1. 下载安装（v1.4.8 原包正式版）

从 [官方 Release](https://github.com/Levanll/InventoryLedger/releases/tag/v1.4.8) 下载 [`InventoryLedger-1.4.8.apk`](https://github.com/Levanll/InventoryLedger/releases/download/v1.4.8/InventoryLedger-1.4.8.apk)（3,090,827 字节），核对包名、版本与原正式签名，直接覆盖安装，不要先卸载或清除数据。

APK SHA-256：`94a157334669f25c6d6edff0c85ac800899fcdfab5d64b06a93d99a613025597`

**本版签名验收：** 在隔离 Android 14（API 34）合成数据环境，实际原包 v1.4.7 → v1.4.8 同 UID 直接覆盖升级通过。六表、架构／序列及偏好在安装后、首次启动与重启时精确保留；单商品库存 3 与三条流水保留，升级后实际加 1 至 4，精确新增一条入库流水并重启保留。[本版签名覆盖与核心操作验收](https://github.com/Levanll/InventoryLedger/actions/runs/53119454134)。[独立 464 项 JVM 测试（41 项指定方法，含 8 项流水方法）](https://github.com/Levanll/InventoryLedger/actions/runs/53115019425) 通过；独立 [流水组件 Android 14 debug 合成 152 阶段](https://github.com/Levanll/InventoryLedger/actions/runs/52951868123)（中英文六种显示配置）和 [真实 InventoryScreen 整合 40 阶段](https://github.com/Levanll/InventoryLedger/actions/runs/52958714937)（中英文常规显示配置、活跃与已用完商品入口、筛选、重读和重置）通过，类型化测试数据保留。历史 v1.4.7 统计页 [80 阶段](https://github.com/Levanll/InventoryLedger/actions/runs/52905581399)、v1.4.6 盘点筛选 [中英文 debug 路线](https://github.com/Levanll/InventoryLedger/actions/runs/52902043732) 另有验收。未使用真实用户数据，不保证所有设备／数据形态，不验证签名候选流水 UI、实际扫码服务、应用内在线更新或恢复功能。

**历史验收（目标 v1.4.5）：** 在隔离的 Android 14（API 34）环境中，实际原包 v1.4.4 → v1.4.5 直接覆盖升级通过。同 UID、六张表、架构／序列及偏好：四次独立较广合成样本在升级前、首次启动和重启后的数据保留阶段均通过（部分后续 UI 自动化未完成）；另一独立单商品样本的库存 3 与三条历史流水保留，升级后实际加 1 至 4，精确新增一条入库流水并在重启后保留。[v1.4.5 签名覆盖及新增库存验收](https://github.com/Levanll/InventoryLedger/actions/runs/52893810062)。测试未使用真实用户数据，不保证所有设备、数据形态，也未验证本版真实扫码服务或应用内在线更新成功。

**历史验收（目标 v1.4.4，而非直接升级至 v1.4.8）：** 实际签名 v1.4.0 和 v1.4.2 的 Android 14 云端覆盖升级均通过，同 UID、六表及架构/序列、库存量、三条历史流水、受控合成条码记忆和偏好保留，升级后新增库存及重启通过。另验证旧版已允许更新的离线升级、自动检查节流、一次手动检查仅改变检查时间戳及重启。均为代表性合成数据验收，不覆盖所有数据形态（如零库存／软删除），未使用真实用户数据。[双旧版验收](https://github.com/Levanll/InventoryLedger/actions/runs/52736200127) · [已允许更新离线验收](https://github.com/Levanll/InventoryLedger/actions/runs/52739661354)。

> 安装时系统会提示「未知来源」，需要在设置里允许来自此来源的应用。这是侧载 APK 的正常流程。

### 2. 全新安装时打开为空库存

全新安装首次启动自动建库并灌入 80 个分类（7 一级 + 20 二级 + 53 三级）与 83 条名称识别规则。不需要任何配置。

### 3. 入库

点右下角 `＋` → 输入名称 → 选数量 → 保存。名称会自动匹配分类（如「牛奶」→ 食品/生鲜/乳制品），不准确可点「修改」手动选。

需要保质期就打开「启用保质期」开关，填生产日期和保质期天数。

### 4. 日常使用

主列表每行右侧直接 `− 1 ＋` 调整数量。减到 0 会弹窗问是否删除商品。

### 5. 实盘盘点、分类工作清单与统计

在库存列表的商品行，点击 **盘点** 打开单商品实盘盘点。输入实际数出的**绝对数量**（不是增减量），先核对账面数量、盘点差额和确认后数量。只有明确确认才提交调整；成功的差额写为一条 `ADJUST`（实盘调整）流水，不计入普通 IN／OUT。确认前取消不写入；数量相同不产生调整流水，实盘为 0 保留商品及历史。有保质期的商品不支持通过盘点增加数量，新批次请正常入库。如果提交结果未确认，先核对库存和流水，不要直接重试。

在「统计」→「设置」打开「分类盘点工作清单」，手动读取账面库存，按分类逐项勾选已查看，可切换仅显示未查看／显示全部。完整分类分母保持不变；勾选只保留本次前台页面，不核实实物数量或写入库存，需要调整时返回库存页。统计页标题、语言切换、分类管理和设置入口按可用宽度与字体缩放自动排列。

### 系统要求

| 项目 | 要求 |
|---|---|
| 系统 | Android 7.0（API 24）及以上 |
| 存储 | 约 10 MB |
| 权限 | 相机（仅扫码时申请，可拒绝）；网络（条码查询与更新检查）；安装应用（仅更新时） |
| 联网 | 可选。日常库存管理可离线使用；外部条码查询和应用内更新需要联网，更新检查可在设置关闭 |

---

## 界面预览

> 历史 v1.4.0 界面示例（浅色模式，裁去系统状态栏），不代表 v1.4.8 所有界面。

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

**80 个预置分类 · 83 条识别规则 · 6 张表 · 3 种流水类型（IN／OUT／ADJUST）**

- **三级分类树**：递归 CTE 生成路径串排序（`00010服装/00011上装/00111T恤`），字典序天然得到先序 DFS，避免 `ORDER BY sort` 导致层级错乱
- **动态分类条**：只渲染 `quantity > 0` 且 `depth = 1` 的分类，由 SQL 统计驱动，不在界面写死
- **数量就地增减**：列表行内 `−/+`，写入 `reason='MANUAL'` 流水，与出库记录共享同一套统计口径
- **归零不删商品**：数量为 0 后从主列表移出，但数据保留；选「保留记录」的商品收进「已用完」分区，可随时恢复或删除，历史流水与月度统计始终可追溯
- **保质期现算**：到期时间不落库，由 `production_date + shelf_life_days` 实时计算，避免日期改了过期时间不跟着变
- **条码三级数据源**：本地自学习库 → 已入库商品 → 联网（Open Food Facts / go-upc），本地优先
- **月度聚合**：按 `[月初, 下月初)` 半开区间分别统计 IN／OUT 流水笔数和单商品数量；撤销的补偿流水按自身类型计入。撤销出库形成 IN，不抹去原 OUT；撤销入库形成 OUT。环比对比 OUT 笔数，不是净消耗或不同单位数量的合计。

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
| 混淆 | R8（`isMinifyEnabled = true`） | v1.4.8 正式 APK：**3,090,827 字节** |
| 签名 | 原正式签名；v2/v3 已核验 | minSdk 24；实际覆盖升级验收环境为 Android 14 |

**运行时依赖**：AndroidX、ZXing，以及原包更新通道使用的 Apache HttpCore5 5.4.4 与 SLF4J 1.7.36。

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

## 已知限制

| 限制 | 原因 | 影响 |
|---|---|---|
| 条码查询对国产商品覆盖有限 | Open Food Facts 以欧美食品为主；go-upc 是逆向 HTML 解析，站点改版会失效 | 查不到时手填即可，**填过一次后本地自学习库会记住** |
| 未接入商业条码库 | 那类服务（阿里云、UPCitemdb 等）需付费 Key | 覆盖率约 60-70%，非 100% |
| 不支持多仓库 | 设计目标是个人 / 家庭 / 小店主 | 超出一个存放地点时需自行拆分 |
| 不做系统通知 | 需要通知权限，个人场景收益不抵打扰 | 过期提醒只在打开应用时出现 |
| 无云同步 | 隐私优先，且避免后端维护成本 | 换机需重装并重新录入 |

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
| 会上传数据吗？ | 没有账号、库存云同步或埋点；库存记录保存在本机 Room 数据库。用户发起条码查询时本地未命中可能联网；经明确允许的原包更新检查向 GitHub 请求版本信息，不发送库存记录 |
| 会联网吗？ | 条码查询可能向 `openfoodfacts.org` 与 `go-upc.com` 发送条码；经同意的更新检查请求固定 `api.github.com` 版本端点。服务方可收到 IP、时间、User-Agent 等连接信息，并非匿名联网。拒绝或缺少同意不开始新更新检查；关闭后不能保证已发出的请求被撤回 |
| 可以完全离线用吗？ | 日常库存管理可离线使用；外部条码查询与更新需要联网，本次不承诺线上更新成功 |
| 权限有哪些？ | 相机（仅扫码）、网络（条码查询与更新检查）、安装应用（仅应用内更新时）。**没有存储、通讯录、定位、通知权限** |
| 数据在哪？ | 原包库存数据库位于应用私有目录（如 `/data/data/cn.levanll.inventory/databases/inventory.db`），独立 Next 数据保留在其自身私有目录，本版不读取或迁移。应用未启用 Android 常规云备份；系统或厂商的设备转移行为可能因设备与设置不同，不保证可恢复 |
| 怎么彻底删除？ | 卸载相关应用会清除本设备的相应私有目录，不能保证删除其他设备或系统副本。覆盖升级请不要卸载或清除数据 |

---

## 贡献

欢迎 Issue 与 PR。三条约定：

1. **不要引入非必要的新运行时依赖**（已纳入的更新传输依赖不能未经审核替换）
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
