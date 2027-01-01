# HANDOFF — 项目交接

> **当前交接（2027-01-01）：原包正式版 v1.4.8 已公开并核验。** 下方候选与旧版交接不是当前外部操作授权。

- 当前 [正式 Release v1.4.8](https://github.com/Levanll/InventoryLedger/releases/tag/v1.4.8)，release 506299466，2027-01-01 09:37:03 UTC 公开，唯一 APK 资产 982822983，`InventoryLedger-1.4.8.apk`，3,090,827 字节，SHA-256 `94a157334669f25c6d6edff0c85ac800899fcdfab5d64b06a93d99a613025597`。原包名 `cn.levanll.inventory`、versionCode 14、minSdk24/target34、非 debug、原正式签名 API24–34 独立核验；tag 直接指向冻结源码 `8b00d922195b6fee65ffdda16cd2c72eac1e2bdc`／树 `696b191fcc1631091ae25c8b12f05ee0da37736a`；公开 APK 匿名完整下载 HTTP 200、大小／摘要精确匹配。
- #136 商品流水类型筛选产品源已合并至 `522a8d986cd2fad460cf2fafe5605abcbd4bb0ed` / 树 `339828c1ffaa33bd293fa8bce222d626de661125`。仅筛选当前已读取最多 50 条的记录类型（全部、入库、出库、调整、未知），保留原记录、顺序及本次分母；无匹配不等于完整历史为空，可能有更早记录。选择仅在当前窗口内存，重读、新商品、离开后重置；不改变查询、库存、数据库、架构／迁移、备份、更新通道或权限。
- 现有实际证据：[独立产品 JVM 464 项、8 项指定流水方法](https://github.com/Levanll/InventoryLedger/actions/runs/52949585117)（job 163935624394，全部 12 步），[直接流水组件／控制器／读取器 Android 14 debug 验收](https://github.com/Levanll/InventoryLedger/actions/runs/52951868123)（job 163943241673，全部 12 步、六种显示配置×中英文、152/152、实际隔离合成六表／结构／序列／偏好不变，清理通过）；[产品合并 CI](https://github.com/Levanll/InventoryLedger/actions/runs/52955597337)（job 163955682770）通过。另 [真实 InventoryScreen 入口整合验收](https://github.com/Levanll/InventoryLedger/actions/runs/52958714937)（job 163965994336，全部 12 步、40/40 阶段、DONE、原显示配置恢复及清理通过）：隔离 Android 14 debug 正常 400×800 显示配置，中英文实际活跃／已用完商品入口、筛选、重读重置及再次打开；合成数据六表／结构／序列／偏好保留。此为真实页面及 MainViewModel 的 debug 测试，不等于生产 MainActivity 启动或正式签名候选验收。
- 元数据 [实际 main CI](https://github.com/Levanll/InventoryLedger/actions/runs/53114115453)（job 164474374721，全部 13 步）、[独立不上传未签名构建](https://github.com/Levanll/InventoryLedger/actions/runs/53115019425)（job 164477214627，全部 14 步、464 JVM、41 项指定方法、8 项流水方法）实际通过。所有者本地原 DSH 流程仅构建和签名，独立验签及对应本地未签名输入的 414 个 ZIP 项完全一致；本地签名进程返回 0 但输出形态关卡 HOLD 保留原记录，随后独立验证实际签名产物成功，未重复签名，不宣称跨次构建 APK 字节可复现。
- [实际原签名 v1.4.7 → v1.4.8 覆盖及核心操作](https://github.com/Levanll/InventoryLedger/actions/runs/53119454134)（job 164491201430，全部 10 步及清理通过）：隔离 Android 14 合成单商品，相同 UID，六表、架构／序列、偏好在覆盖安装后、首次启动及重启保持；库存 3、三条流水保留，实际加 1 至 4，精确新增一条入库流水并重启保留。未使用真实用户数据，不保证所有设备或数据形态，不等于签名候选流水 UI、实际线上扫码、应用内更新或恢复验收。
- 公开发行仍为单一 APK，无独立更新描述文件；直接手动覆盖安装，不卸载、不清除原包或自动迁移独立 Next。Stage A 恢复文件保存及响应式库存行候选均未纳入本版。双语 README 和官网仅在本次源变更同步，实际 Pages 构建、部署和线上内容须另行确认；本文不是在线部署回执。

> **历史交接快照（2026-12-31）：当时原包正式版 v1.4.7 已发布。** 以下保留历史回执，已由上方 v1.4.8 当前交接覆盖。

- 当前 [正式 Release v1.4.7](https://github.com/Levanll/InventoryLedger/releases/tag/v1.4.7)，release 505020061，07:09:10 UTC 公开，唯一 APK 资产 976508318，`InventoryLedger-1.4.7.apk`，3,074,443 字节，SHA-256 `e1006595f14145b9312b849575386a3965b72cd7bfe254bb0810a7646465173c`。原包名 `cn.levanll.inventory`、versionCode 13、minSdk24/target34、非 debug；原正式签名 API24–34 核验，实际本地签名前后 414 个 APK ZIP 项内容一致。tag 直接指向冻结源码 `b99b03d6729c59636435e85e4587a7d5d8f76895`／树 `5ed3026061d31e20674392654a9c6257a332778b`；正式 APK 匿名完整下载 HTTP 200、大小／摘要精确匹配。
- 统计页响应式标题根据可用宽度和字体缩放调整标题、语言切换、分类管理、设置入口；窄屏／大字时纵向排列，既有操作和库存数据逻辑不改。[实际 Android 14 debug 视觉路线](https://github.com/Levanll/InventoryLedger/actions/runs/52905581399)（job 163790465963）一个测试、五种显示配置×中英文、80/80 阶段终结和清理通过；独立于签名覆盖验收，使用合成数据，不是实际用户数据／设备或签名候选 Stats 视觉验收。
- 精确 [main CI](https://github.com/Levanll/InventoryLedger/actions/runs/52915816659)（job 163823946224，全部 13 步）、[独立不上传未签名构建](https://github.com/Levanll/InventoryLedger/actions/runs/52916698002)（job 163826822752，全部 14 步）实际通过，460 JVM、37 项指定方法、零跳过／错误／失败，原包 code13；本地原正式签名以本地未签名输入独立核验，不能声称跨次构建 APK 字节可复现。
- [真实原签名 v1.4.6 → v1.4.7 覆盖及核心库存操作](https://github.com/Levanll/InventoryLedger/actions/runs/52920269249)（job 163838411625，全部 10 步，07:06:56 UTC 终结及清理通过）：隔离 Android 14 合成单商品，同 UID、六表、架构／序列、偏好在覆盖安装后、首次启动及重启保持；库存 3、三条流水保留，实际加 1 至 4，精确新增一条入库流水并重启保留。没有真实用户数据或所有设备／数据形态保证，不是实际线上扫码、应用内更新、下载／系统安装或备份恢复验收。
- 公开发行仍为单一 APK，无独立更新描述文件；直接手动覆盖安装，不卸载、不清除原包或自动迁移独立 Next。Stage A 恢复文件保存及恢复写入不在本次范围；历史旧签名、更新、部署命令不是当前授权。不要保存、读取、发送或暴露签名凭据。官网与 README 本次仅发布指针更新，Pages 实际构建、部署及双语最新下载链接须另行确认；本文不是在线部署回执。

> **历史交接快照（2026-12-31）：当时原包正式版 v1.4.6 已发布。** 以下保留当时历史回执，已由上方更新交接覆盖。

- 当前 [正式 Release v1.4.6](https://github.com/Levanll/InventoryLedger/releases/tag/v1.4.6)，release 504955473，05:44:18 UTC 公开，唯一 APK 资产 976178872，`InventoryLedger-1.4.6.apk`，3,074,443 字节，SHA-256 `3ae466c54ae077b6d32b4582fe65c5df71d67e2bb709eed149ea7d5297cfff2e`。原包名 `cn.levanll.inventory`、versionCode 12、minSdk24/target34、非 debug；原正式签名 API24–34 核验，实际本地签名前后 414 个 APK ZIP 项内容一致。tag 直接指向冻结源码 `7d63876f92a7101acd83f03fd2bda142d09cbeb9`／树 `4af4b0427abed140bbf57f7a10d35d642af7312d`；公开资产元数据与实际已核验签名 APK 大小和摘要相符。
- 原包分类盘点清单仅增加未查看／全部筛选，完整分类分母和有效本次标记、成功重读保留；离开／失去前台／读取失败重置，不改库存、数据库、设置、网络或持久数据，不证明实际实物数量。精确独立 JVM 457 项、12 项指定方法，零跳过／错误／失败，[Android 14 中英文 debug 临时筛选真实路线](https://github.com/Levanll/InventoryLedger/actions/runs/52902043732)（job 163778890159）通过，仅常规配置的合成数据，独立于签名覆盖验收。
- 精确候选 [main CI](https://github.com/Levanll/InventoryLedger/actions/runs/52906015929)（job 163791882132，全部 13 步）、[独立不上传未签名构建](https://github.com/Levanll/InventoryLedger/actions/runs/52906838258)（job 163794561231，全部 14 步）实际通过，原包 code12；本地原正式签名以本地未签名输入独立核验，不能声称跨次构建 APK 字节可复现。
- [真实原签名 v1.4.5 → v1.4.6 覆盖及核心库存操作](https://github.com/Levanll/InventoryLedger/actions/runs/52909907179)（job 163804580996，全部 10 步，05:42:44 UTC 终结及清理通过）：隔离 Android 14 合成单商品，同 UID、六表、架构／序列、偏好在覆盖安装后、首次启动及重启保持；库存 3、三条流水保留，实际加 1 至 4，精确新增一条入库流水并重启保留。没有真实用户数据或所有设备／数据形态保证，不是实际线上扫码、应用内更新、下载／系统安装或备份恢复验收。
- 公开发行仍为单一 APK，无独立更新描述文件；直接手动覆盖安装，不卸载、不清除原包或自动迁移独立 Next。Stage A 恢复文件保存、恢复写入、Stats 其他候选不在本次范围；历史旧签名、更新、部署命令不是当前授权。不要保存、读取、发送或暴露签名凭据。官网与 README 本次仅发布指针更新，Pages 实际构建、部署及双语最新下载链接须另行确认；本文不是在线部署回执。

> **历史交接快照（2026-12-31，写入时 v1.4.5 为正式版，v1.4.6 尚为候选，现已发布）：** 下方 v1.4.4／v1.4.5 候选及 v1.4.0 交接均为历史记录，不是当前构建、签名、覆盖升级或部署的操作授权。

- 当前 [正式 Release v1.4.5](https://github.com/Levanll/InventoryLedger/releases/tag/v1.4.5)，release 503954985，唯一 APK 资产 971797873，`InventoryLedger-1.4.5.apk`，3,074,443 字节，SHA-256 `179d7476319f0bf44c947a696c70065dbf60b58698725bae022821303709c38f`。原包名 `cn.levanll.inventory`，versionCode 11，minSdk24/target34，原正式签名已核验；tag 指向实际冻结签名源码 `8153929efd2e41968a1b9a2e0b8bdda5ca3915b6`。公开资产已经匿名完整下载核验；不得重写历史 tag 或资产。
- v1.4.5 [真实签名覆盖与核心库存操作](https://github.com/Levanll/InventoryLedger/actions/runs/52893810062) 已在 Android 14 隔离合成数据验收，同 UID，库存 3 与三条历史流水保留，升级后实际加 1 至 4，精确新增一条入库流水并重启保留。四次独立较广样本的完整数据保留阶段均通过（后续 UI 自动化未完成，不扩展为完整操作验收）。没有真实用户数据、所有设备／数据形态、应用内线上检查、下载和系统安装成功或新增备份／恢复能力的承诺。
- 主线先整合原包分类盘点筛选 PR #128，实际提交 `b2a06eee27bc765c6a357eed041d83bff2d62780`、树 `45fdd427523a83bd759979112055c971d194c2ff`。新增仅显示未查看／显示全部，完整分类分母、检查标记和有效重读保留；离开／失去前台／读取失败重置，不修改库存、数据库、设置、网络及持久数据。独立 [457 JVM 测试及12项指定方法（零跳过／失败／错误）](https://github.com/Levanll/InventoryLedger/actions/runs/52901088151) 与 [Android 14 实际中英文临时筛选路线](https://github.com/Levanll/InventoryLedger/actions/runs/52902043732) 已通过；后者使用隔离 debug 合成数据、常规配置及全列表 Key 映射，所有测试逻辑数据／六表／架构／序列／偏好一致（仅有意切换语言例外），没有原签名候选或真实用户数据证明。该产品基线的 [实际 main CI](https://github.com/Levanll/InventoryLedger/actions/runs/52903926831)（job 163785059405，首次运行）于 04:53:19 UTC 通过，全 13 步，实际源码与上述提交一致，编译/JVM/R8/组装 4 分 29 秒，未签名 APK 3,068,995 字节、SHA-256 `f5f34d03a61dbb8069600cb82ed802445ab14cacd835c9d014900bea2c09fd97`，无上传产物。此构建仍为 1.4.5/code 11 产品源码基线，不是 v1.4.6 候选、签名或发布回执。
- **历史候选（写入时尚未发布，现已正式发布）**：v1.4.6 / code 12 仅升级候选版本及标准 CI 相应元数据，继续要求 `cn.levanll.inventory` 与原正式签名。数据库架构及迁移、备份策略、更新同意/通道、权限与安装行为不改。须先完成候选正式 PR/main CI、独立未签名构建/验签、真实公开 v1.4.5 → v1.4.6 同 UID 覆盖与 typed 数据/核心操作/重启验收，才能发布。当前公开 Release、README/网站下载指向仍保持 v1.4.5；单一 APK 手动安装，无独立描述文件。不得卸载、清除或自动迁移独立 Next。任何 Stage A 恢复文件保存与后续恢复写入、Stats 其他候选均不在本次 v1.4.6 范围。
- 签名仅使用已核验原正式签名的所有者本地控制流程，未签名候选工程验收前不需要用户电脑；不要保存、读取、发送或暴露签名凭据。历史旧签名命令、旧发布脚本、旧版本更新与部署步骤不能作为当前操作依据。详见 [发布策略（历史 v1.4.4 及向前整合记录）](docs/original_package_release_policy.md)。

> **历史交接快照（2026-12-30）：当时原包正式版 v1.4.4 已发布。** 以下 v1.4.4 发布及 v1.4.5 候选记录保留原当时信息，已被上方当前交接覆盖。

- [正式 Release](https://github.com/Levanll/InventoryLedger/releases/tag/v1.4.4) release 502544966，唯一 APK 资产 971127028，`InventoryLedger-1.4.4.apk`，3,041,675 字节，SHA-256 `9070c2a68d0bd6a5dbad2e17e17362b2b2ccaaa421604a59d3fe725e877e0c98`。原包名 `cn.levanll.inventory`，versionCode 10，minSdk24/target34，原正式签名；tag `v1.4.4` 指向实际签名冻结源码 `212d9b82cb778cbda02ed96c84a349e1dd82689c`。保留 tag、历史正式版本及签名资产，不回写历史。
- [双旧版实际签名覆盖升级](https://github.com/Levanll/InventoryLedger/actions/runs/52736200127) 与 [已允许更新离线实际验收](https://github.com/Levanll/InventoryLedger/actions/runs/52739661354) 均为 Android 14 云端一次性合成数据。前者两条真实旧 APK（v1.4.0、v1.4.2）验收同 UID、六表/架构/序列、库存与流水、偏好保留，后续 +1 与重启；后者真实旧 v1.4.0 允许更新，自动节流、一次显式离线手动检查时间戳唯一变化及重启。未使用真实用户数据，不保证所有数据形态。
- 原包更新检查已接入实际同意门禁、既有允许的条件自动检查（24 小时节流）及手动检查；本次发行仅一 APK、无独立描述文件，真实线上 HTTP、未来下载及系统安装未验收。不要误用下文旧版更新流程、旧发布脚本或旧签名命令作为当前操作依据。详见 [发布策略](docs/original_package_release_policy.md)。本次手动覆盖安装。
- Next 已下架，不再公开发行；保留任何已有独立安装及其数据，不得卸载、清除或静默迁移。勿使用真实库存数据做测试或向外部工具发送签名材料。
- 前向整合：发布时 main 为冻结候选的祖先。将已验收原包源码与当前文档通过独立审核的前向 PR 整合至既有 main，另行恢复正常 PR/main CI；不强推、不改 tag、不重发 APK。Pages 历史配置是 main /docs，整合后必须核对实际构建和中英文线上链接/内容，本文不是网站已部署的回执。

- **历史候选（此记录写入时尚未发布，现已正式发布）**：主线在独立正式及合成 API34 验收后整合 PR #125，基线 `f2ec30c4dad0fb5bf4c078f5a32b424c26eb7119`，树 `cf7f6852a1ec2237a1e42e29dbc43d82ff42bc92`；候选版本 1.4.5 / code 11，仍要求原包名与原正式签名。临时盘点清单及只读当前记录条码，不新增自动盘点修正、持久化标记、扫描、联网查询、备份或恢复。功能基线的独立 [454 JVM 测试／31 项指定方法（零跳过／错误／失败）及 AndroidTest 编译](https://github.com/Levanll/InventoryLedger/actions/runs/52747002651) 与 [合成 API34 组合路线](https://github.com/Levanll/InventoryLedger/actions/runs/52748530463) 已成功；后者仅常规配置中英文原包 debug 云端模拟器实际路线（有意切换语言偏好，其余测试数据保留），不是签名候选或真实库存验收。上述功能基线的 [实际 main CI](https://github.com/Levanll/InventoryLedger/actions/runs/52749603960)（任务 163262955358、首次运行）于 12:31:11 UTC 成功，全 13 步，实际 checkout 与基线一致，编译/JVM/R8/组装 4 分 44 秒，仅未签名 APK 3,068,995 字节、SHA-256 `6be55bca9d030416aa355887e9e4bad9781c9624289c356fa9b69481c3be8ff1`、无上传产物；[实际 Pages](https://github.com/Levanll/InventoryLedger/actions/runs/52749601593) 同一基线于 12:26:46 UTC 成功，仍指向旧 v1.4.4 正式签名资产。这只是 v1.4.4 功能源码基线接受记录，不是 v1.4.5 构建、签名或发布回执。元数据候选仍须新正式 CI、独立未签名构建/原正式签名核验、从当前 v1.4.4 与适用旧版本实际同 UID 覆盖升级、保留六表/架构/序列/偏好及真实路线复核后才可发布；旧 tag/资产不改写。当前正式 Release、README/网站下载指向及单 APK 手动安装策略仍保持 v1.4.4；不上传描述文件、不承诺线上检查/下载/安装，不使用真实用户数据。

> **历史交接快照：2026-11-13，对应 v1.4.0。** 下面保留其当时的记录与操作历史，以当前发布策略为准。

---

## 一、项目是什么

**Inventory Ledger（库存盘点）** — Android 原生库存管理 App。

- 仓库：https://github.com/Levanll/InventoryLedger （公开，MIT）
- 包名：`cn.levanll.inventory`
- 语言：Kotlin + Jetpack Compose，全离线，无账号无云同步
- 目标用户：个人 / 家庭 / 小店的库存记录

**它和同类应用的三点定位差异**（不要做成普通库存 App）：

1. **三级分类**（服装 → 上装 → T恤），且列表必须按分类分组
2. **保质期**可选开启，列表内按剩余天数排序
3. **中英双语**，运行时切换

> 这三条是「产品定位」层面的差异，与 README 卖点表（11 项，含扫码、自学习、
> 撤销、统计等能力）和站点首屏卡片（4 张，含「已用完」）不是一个口径。
> 改动时不要互相套数字 —— 定位讲的是「为什么做这个 App」，卖点讲的是「有什么功能」。

---

## 二、当前状态

| 项 | 值 |
|---|---|
| 版本 | **v1.4.0**（versionCode 6） |
| Release | GitHub 上 `v1.4.0` / `v1.3.1` / `v1.3.0` / `v1.2.0` / `v1.1.0` / `v1.0.0` 六个，都有 APK，**全部为中英对照** |
| APK 体积 | 2.63 MB（R8 混淆后，versionCode 6） |
| 分支 | `main`，工作区干净 |
| 最近提交 | 见 `git log --oneline -1`。v1.4.0 的 tag 指向 `d401c69`，其后还有 `f4118f5`（修正站点版本号漏改）。**不要在这里写死 SHA**，每提交一次就过期 |
| 产品站点 | https://levanll.github.io/InventoryLedger/ ，源为 `main` 的 `/docs`，状态 `built` |
| 站点语言 | `/` 中文，`/en/` 英文 |
| 提交身份 | `InventoryLedger Bot <125116742+Levanll@users.noreply.github.com>` |

### 仓库 About 配置（已设置）

| 字段 | 值 |
|---|---|
| Description | 中文在前、`｜` 分隔、英文在后，与 LanPulse 同构 |
| Website | `https://levanll.github.io/InventoryLedger/` |
| Topics | 16 个：android, kotlin, jetpack-compose, material-design, room, ksp, barcode-scanner, zxing, camerax, inventory-management, expiry-tracking, offline-first, i18n, bilingual, harmonyos, apk |

### 已验证可用（真机实测）

在 **HONOR BKQ-AN00 / Android 17 (SDK 37)** 上验证：

- 启动、入库、列表加减、归零删除
- 保质期设置与临期徽标
- 启动过期弹窗
- 三级分类树与分类管理
- 月度统计与明细下钻
- 中英切换 + 语言持久化（重启后保持）
- 从 v1.0.0 覆盖升级，数据完整保留
- **两级分类折叠**：一级与二级均可独立折叠，商品行跟随二级缩进
- **滚动指示条**：可拖动、按下变粗、能拖到底
- **「已用完」分区**（v1.3.0）：归零保留后出现在列表底部，展开可恢复 / 删除
- **空库存边界**（v1.3.1）：主列表为空但已用完有内容时，分区仍正常显示（这条 1.3.0 有缺陷，1.3.1 修复）
- **覆盖升级链**：v1.0.0→v1.2.0、v1.2.0→v1.3.0、v1.3.0→v1.3.1、v1.3.1→v1.4.0 均实测通过
- **应用内更新**（v1.4.0，模拟器 x86_64 API 34）：首次询问同意 → 检测到新版 → 下载 → 签名校验 → 系统安装器 → 升级成功（v1.3.0 → v1.3.1）；24 小时清理双向验证通过

在 **HUAWEI HBN-AL80 / HarmonyOS 4.2（Android 12 底座，无 GMS）** 上验证过扫码能读出 `6972046811374`。**这条是关键**：证明不依赖 Google 服务。

### 未验证 / 已知风险

- **扫码功能在荣耀 Android 17 上未实测**（只验证了页面能打开，没在真机前扫过条码）。下一步若要动扫码代码，先在两台设备都测一遍
- 分类名英文映射覆盖 80 个预置分类，**用户自建分类不翻译**（有意为之，见「设计决策」）
- 条码查询对国产 69 码覆盖约 60–70%
- **v1.3.1 的条码缓存失效修复未真机验证**：需实体条码 + 扫码 + 触发改名冲突 + 重扫，设备上没有可扫的实物。正确性依据是代码路径核对（`remember()` 末尾原本有 `cache.remove`，重构后被绕过，现已显式补上）
- 站点未在移动端真机验证（仅桌面 Chrome 1280 / 2560 宽）
- **v1.4.0 的应用内更新只在模拟器上验证**，未在真机跑过。真机差异主要在：厂商对「安装未知应用」的额外拦截、后台进程被杀的时机、移动网络下的下载中断
- **v1.4.0 的更新检查依赖 GitHub API**，国内网络下可能不稳。设计上是静默失败，但真实可用率未测

---

## 三、环境（这台机器上的实际路径）

**所有工具必须装在 F: 盘，不能用 C:。**

| 用途 | 路径 |
|---|---|
| Android SDK | `F:\android-dev\sdk` |
| Gradle 发行版 | `F:\android-dev\gradle-dist\gradle-8.9` |
| GRADLE_USER_HOME | `F:\android-dev\gradle-home` |
| JDK | `C:\Program Files\Java\jdk-17` |
| Python | `D:\python\python.exe` |
| 项目根 | `D:\Documents\deepseek-harness\default-workspace\inventory-android` |
| 归档目录 | `F:\deepseek-harness\_archive\` |

### 构建命令

```powershell
$env:JAVA_HOME = "C:\Program Files\Java\jdk-17"
$env:ANDROID_HOME = "F:\android-dev\sdk"
$env:GRADLE_USER_HOME = "F:\android-dev\gradle-home"
cd "D:\Documents\deepseek-harness\default-workspace\inventory-android"
& "F:\android-dev\gradle-dist\gradle-8.9\bin\gradle.bat" assembleRelease --no-daemon --console=plain
```

**踩过的坑：**
- `gradle.properties` 若带 BOM，`org.gradle.jvmargs` 会失效，堆内存停在 512MB 导致 GC 抖动构建失败。写文件必须用 `New-Object System.Text.UTF8Encoding($false)`（无 BOM）
- 改完版本号后 `assembleRelease` **不会重建 debug APK**，要单独 `assembleDebug`。曾因此误判「版本号没生效」

### 签名（极其重要）

```
keystore/  release.jks  +  keystore.properties
别名：inventory
密码：见 keystore.properties 的 storePassword / keyPassword（两者相同）
```

`keystore/` **已在 .gitignore 排除**，只存在于本地。

**密码不写进任何文档或提交。** 曾把明文密码写在 HANDOFF 里并推送到公开仓库，
2026-11-10 已通过 `keytool -storepasswd` 更换密码（证书指纹不变，已安装用户仍可覆盖升级）。
以后需要交接密码时，走私下渠道，不要落到仓库里。

**这个文件和密码丢了，已安装用户就永远收不到更新**（Android 只允许同签名覆盖安装）。任何情况下不要重新生成 keystore。

证书指纹（改密码不会变，可用来验证 keystore 是否被替换）：

```
SHA-256: 8A:15:BE:DB:28:F4:B4:5F:EC:81:51:A8:A0:17:C2:A4:AE:91:FE:E4:2B:04:D1:5B:2D:3C:4A:82:26:25:1F:BD
DN:      CN=Levanll, OU=Personal, O=Levanll, L=Unknown, ST=Unknown, C=CN
有效期至 2126-10-16，RSA 2048，SHA256withRSA
```

### 测试设备

```powershell
$adb = "F:\android-dev\sdk\platform-tools\adb.exe"
& $adb devices
# 当前: AS6V026716000310  HONOR BKQ-AN00 / Android 17，1256×2760 @560dpi
# 另一台: FMR0223830034932  HUAWEI ALN-AL00 / Android 12，1260×2720 @520dpi
# （两台都曾接入；同时接多台时 uihelp.py 需设环境变量 ADB_SERIAL 指定）
```

**截图裁切不要写死像素**：不同机型状态栏高度不同（1256 宽约 119px，1260 宽约 130px）。
`uihelp.py` 已改为按当前设备分辨率推算，不要再手写 `0~119px` 这类固定值。

### 辅助脚本

| 脚本 | 用途 |
|---|---|
| `scripts/make_icon.py` | 生成应用图标。纯 Python 写 PNG，**不依赖 Pillow**。改几何/配色后重跑即可 |
| `scripts/make-banner.ps1` | 生成 README 与站点共用的首图（1280×420） |
| `scripts/uihelp.py` | 按文字定位元素并点击（`tap "知道了"` / `find "EN"` / `texts` / `shot 目录 文件名`）。**避免靠记忆坐标点击**。设备序列号自动探测，多台时用 `ADB_SERIAL` 指定 |
| `scripts/shoot.py` | 抓图并裁掉状态栏/导航栏 |
| `scripts/seed_demo.py` | 灌演示数据用于站点截图。设备无 sqlite3，走「base64 拉库 → 本地改 → dd 推回」，需先装 debug 包 |
| `scripts/create_release.py` | 创建 GitHub Release 并上传 APK。中英对照描述，UTF-8 字节发送 |
| `scripts/update_releases.py` | 批量更新既有 Release 的描述文案 |

---

## 四、架构（务必先看这段再改代码）

```
MainActivity
  └─ I18n.init → InventoryTheme → MainScreen
       ├─ InventoryScreen（库存 Tab）
       ├─ StatsScreen（统计 Tab）+ CategoryManageScreen 覆盖
       └─ InboundScreen 全屏浮层 + ScanScreen 全覆盖
              ↓ StateFlow
         MainViewModel（单一状态源）
              ↓
         领域层：InventoryService / ClassifyService / CategoryService
                 StatsService / BarcodeLookupService
              ↓
         Room（6 张表，version = 4）
```

### 两条硬边界（改代码时不许破坏）

1. **所有写操作必须走 `db.withTransaction {}`**
   入库、加减、撤销、分类变更、条码记忆，全部包在事务里。任一失败整体回滚。

2. **`stock_record` 只增不删，撤销写补偿记录**
   撤销不是 UPDATE 或 DELETE 历史行，而是：插入一条 `reason='REVERT'` 的反向记录，再把原记录的 `reverted_by` 指向新记录 id。
   这保证历史可追溯，且月度统计天然正确（撤销出库 = 消耗被抵消）。

### 三级分类排序（最容易改错的地方）

**不能用 `ORDER BY sort`**。`sort` 值 10/11/12/20/21 会让二级分类插在一级之间，层级错乱。

正确做法是递归 CTE 生成路径串再排序：

```sql
WITH RECURSIVE tree(id, name, path) AS (
    SELECT id, name, printf('%05d', sort) || '/' || name
    FROM category WHERE parent_id IS NULL
    UNION ALL
    SELECT c.id, c.name, tree.path || '/' || printf('%05d', c.sort) || '/' || c.name
    FROM category c JOIN tree ON c.parent_id = tree.id
)
SELECT * FROM tree ORDER BY path ASC
```

路径串 `00010服装/00011上装/00111T恤` 的字典序 == 先序 DFS。`printf('%05d')` 的零填充是关键，否则 `sort=100` 会排在 `sort=20` 前。

见 `CategoryDao.listForPick()` / `listAllWithUsage()`。

### 库存列表排序（三级键，顺序不能错）

```sql
ORDER BY
  c1.sort, c2.sort, c3.sort, category_id,   -- 1. 分类分组
  has_expiry ASC,                            -- 2. 组内有保质期优先
  expiry_at ASC,                             -- 3. 按到期时间升序
  updated_at DESC
```

**分类必须是第一键**。早期版本把保质期放首位，结果一件快过期的牛奶跑到列表最顶端，把 T恤分组拆散。用户找东西更慢。

见 `ItemDao.search()`。

### 保质期不落库

只存 `production_date` + `shelf_life_days`，到期时间由 SQL 现算。
若落库，改保质期时必须同步改到期日，两处不一致会产生难查的 bug。

---

## 五、国际化（v1.1.0 新增，占比很大）

### 为什么不用系统资源方案

没用 `values-en/strings.xml` + `stringResource()`，因为：
1. 运行时切换要 AppCompat 的 `setApplicationLocales`，本项目基于 `ComponentActivity`
2. 原生方案切换要 recreate，会丢页面状态
3. Compose 的 `mutableStateOf` 天然可观察，切了就重组

### 用法

```kotlin
I18n.s("库存", "Inventory")          // 中文在前，英文在后
CategoryNames.of("服装")             // 分类名 → Clothing
CategoryNames.ofPath("服装 / 上装")   // 路径整体翻译
UnitNames.of("件")                   // 单位 → pcs
```

### 四条重要约定

| 属于 | 处理 |
|---|---|
| 界面文案 | 翻译 |
| 80 个预置分类名 | 翻译（`CategoryNames.MAP`） |
| 单位 | **显示时翻译，数据库仍存中文** |
| 用户数据（商品名/规格/备注/自建分类名） | **不翻译** |

**单位为什么存中文**：`Constants.stepOfUnit()` 按中文判定步进（"克"/"毫升" 走 10，其余走 1）。改成英文存库会让这个判定和历史数据全部失配。

**用户数据为什么不翻译**：机器翻译会把 "Milk" 变成"牛奶"，用户按英文搜反而搜不到。保持原样是唯一正确的选择。

**第四类容易漏：落库的备注文案**（`stock_record.note`）既不是纯界面文案、也不该翻成用户语言后存死。
约定是存稳定的英文键，显示时经 `RecordNotes.of()` 翻译，详见第十二·五节。

### 日期也要本地化

只换 pattern 不换 Locale 不够 —— `MMM` 在中文 Locale 下仍输出"11月"。

```kotlin
val pattern = if (I18n.lang == Lang.ZH) "M月d日 HH:mm" else "MMM d, HH:mm"
val locale = if (I18n.lang == Lang.ZH) Locale.getDefault() else Locale.ENGLISH
```

见 `StatsScreen.fmtDateTime()`、`YearMonth.label()`。

### 语言必须持久化

第一版没存盘，冷启动回落到中文，英文用户每次都要重切。现在写 SharedPreferences（`i18n` / `lang`），在 `MainActivity.onCreate` 里于 `setContent` **之前**调 `I18n.init(this)`，否则首帧会闪一下中文。

---

## 六、数据库

`version = 4`，6 张表：

| 表 | 职责 |
|---|---|
| `item` | 商品（含 `expiry_enabled` / `production_date` / `shelf_life_days` / `deleted_at`） |
| `stock_record` | 流水，只增不删（`reverted_by` 指向补偿记录） |
| `category` | 分类树（`parent_id` 自关联 + 冗余 `depth` 1/2/3） |
| `category_rule` | 名称→分类规则（`token` 唯一，`source` = system / learned） |
| `barcode_memo` | 条码自学习（`barcode` 唯一） |
| `form_memo` | 表单记忆 key-value |

### 迁移链

- v1：初版，含盘点表 `count_session` / `count_line`
- v2：移除盘点表；`ux_item_barcode` 部分唯一索引改普通索引
- v3：加 `depth` + 三个保质期字段
- v4：加 `barcode_memo`

**改 schema 时注意：**
- `DROP INDEX IF EXISTS` 要放在建表前，否则 Room schema 校验会因未知索引失败
- 加字段必须升级 `version` 并写迁移，不能只改实体
- 种子用 `SeedData.SEED_VERSION` 守卫，只补缺失项，不覆盖用户改动

---

## 七、扫码

用 **ZXing core + CameraX 自建预览**，不依赖 GMS / ML Kit（HarmonyOS 设备没有 Google 服务）。

### 一个致命 bug 的记录（别再犯）

早期手工解析 `ImageProxy` 的 Y 平面，按 `width` 连续读取，忽略了 `rowStride`（每行按 16/32 对齐补齐，通常大于 width）。图像被斜切成垃圾数据，ZXing 在垃圾里凑出**能通过 EAN-8 校验的假码**（真实 `6972046811374` 被读成 `02224020`）。

这种错误比直接失败更危险 —— 它不报错，用户以为扫对了。

**现在用 `ImageProxy.toBitmap()`**，由 CameraX 处理全部平面与跨距。同时在 `ImageAnalysis` 上开启 `.setOutputImageRotationEnabled(true)`。

只启用 EAN_13 / UPC_A / EAN_8 / UPC_E / CODE_128。**放开 QR / DataMatrix 会显著提高误识别率**，入库场景没收益。

解码节流 80ms（约 12 次/秒）。

---

## 八、条码商品查询

三级数据源，**本地优先于联网**：

1. `barcode_memo` 本地自学习（用户亲手确认过，最可靠）
2. `item.barcode` 已入库商品
3. 联网：Open Food Facts（JSON）→ go-upc（HTML 抓取）

### 几条纪律

- **只返回建议，绝不自动写入表单**。第三方数据可能错、可能过时，直接写等于把别人的错误变成用户的库存事实
- **负缓存用 `NotFound` 哨兵对象**。`ConcurrentHashMap` 不允许 null value，存 null 会直接 NPE
- **go-upc 返回的中文可能是乱码**（UTF-8 字节被按 latin-1 解释），需要 `ISO-8859-1 → UTF-8` 往返修复
- 任何网络异常静默返回 null，离线时应用必须照常可用

### 已知覆盖情况

- `6972046811374`（用户的一件商品）**在所有公开库中都查不到**。华为/荣耀能识别是因为 `com.huawei.scanner`（`/system/priv-app/HiVision`）接了商业库，无公开 API
- go-upc 对部分国产码有效：`6902083881405` → 娃哈哈，`6920202888883` → 红牛

---

## 九、文档结构

| 文件 | 内容 |
|---|---|
| `README.md` | 中文主 README，含界面预览 |
| `README_EN.md` | 英文 README，结构与中文对称 |
| `CHANGELOG.md` | 按版本记录，1.4.0 在最上 |
| `SECURITY.md` | 漏洞报告渠道 |
| `HANDOFF.md` | 本文件 |
| `docs/设计方案.md` | 数据模型、事务纪律、分类机制、i18n、迁移链 |
| `docs/页面规格.md` | 线框、控件规格、状态矩阵、语言切换、折叠与滚动条 |
| `docs/index.html` | **产品站点首页（中文）**，Pages 从 `/docs` 发布 |
| `docs/en/index.html` | 产品站点英文页 |
| `docs/style.css` | 站点样式（深色，配色取自应用主色） |
| `docs/images/zh/*.png` | 中文截图 9 张 |
| `docs/images/en/*.png` | 英文截图 9 张 |
| `docs/images/hero-banner-{zh,en}.png` | README 与站点共用的首图 |
| `notes/v*.md` | 各版本的 Release 描述原文（中英对照），`create_release.py` 的输入 |

**文档必须与代码一致。** 曾发现 README 写"4 张核心表"实际 6 张、"7 张表实体"实际 6 张、引用不存在的图片、声称"零额外依赖"却引入了从未使用的 `zxing-android-embedded`。改代码后顺手核对文档。

---

## 十、产品站点（GitHub Pages）

站点源是 `main` 分支的 `/docs` 目录，纯静态 HTML，**不经过 Jekyll 构建**。
已于 2026-11-10 通过 API 启用（`POST /repos/{owner}/{repo}/pages`，body 为
`{"source":{"branch":"main","path":"/docs"}}`），构建状态 `built`。

| 路径 | 说明 |
|---|---|
| https://levanll.github.io/InventoryLedger/ | 中文首页 |
| https://levanll.github.io/InventoryLedger/en/ | 英文首页 |

**启用 Pages 的注意事项**：这个端点第一次尝试失败（返回 400），换用
`Invoke-WebRequest -UseBasicParsing` 并把 body 显式转成 UTF-8 字节后成功。
如果以后需要重建站点，用同样方式，不要用 `Invoke-RestMethod` 直接传对象。

`LanPulse` 是另一个独立站点（`https://levanll.github.io/LanPulse/`），两者互不影响。

### 本地预览

```powershell
# 必须用独立进程，PowerShell 的 Start-Job 会随命令结束而终止
Start-Process -FilePath "D:\python\python.exe" `
  -ArgumentList "-m","http.server","18765","--bind","127.0.0.1","--directory","<项目根>\docs" `
  -WindowStyle Hidden

# 停止（按命令行匹配，不要按 PID 记，因为每次不同）
Get-CimInstance Win32_Process -Filter "Name = 'python.exe'" |
  Where-Object { $_.CommandLine -match '18765' } |
  ForEach-Object { Stop-Process -Id $_.ProcessId -Force }
```

### 截图轮播的关键决策（改之前先读）

截图区是横向缓慢滑动的轮播，**不是九宫格**。手机截图竖长，网格会把每张压小又把页面拉长。

**容器绝不能设 `overflow: hidden`。** 这是踩过的坑：

- 最初用 `overflow: hidden` 横向裁切，再靠纵向内边距留放大余量
- 结果余量只够 1.08 倍，改到 1.5 倍立刻被纵向裁掉一截
- CSS 规定一个方向 `hidden` 时另一个方向不能 `visible`，靠内边距不可能覆盖任意倍数

现做法：`.marquee` 不设任何 `overflow`，横向溢出交给 `html { overflow-x: hidden }`。
**代价是两侧不能做渐隐**（`mask-image` 要求容器形成裁切上下文）。用户已确认接受这个取舍。

悬停放大用 `transform: scale(1.5)`，不用改宽高——改宽高触发 reflow，整个轨道重算，明显卡顿。

### 截图的白底问题

App 截图是纯白（`#FFF`），整站深色，白图直接铺满卡片会像贴上去的一块亮矩形。**不改截图**，用画框解决：

- 卡片底色比页面还深一档（`--panel-deep: #0a1019`）
- 图片四周 6px 内边距，白图不再顶到卡片边缘
- 图片自身圆角 6px + 内阴影，压住边缘的「硬」
- 上下各一条 8px 渐变（顶部 0.22、底部 0.30）软化硬切

---

## 十一、发布流程

```powershell
# 1. 改 app/build.gradle.kts 的 versionCode / versionName
# 2. 更新 CHANGELOG.md、README、站点里的版本号、APK 文件名与体积
# 3. 构建并实测
& "...gradle.bat" assembleDebug assembleRelease --no-daemon --console=plain
# 4. 装到设备验证（release 版不可调试，run-as 用不了，只能 UI 验证）
adb install -r -t app/build/outputs/apk/release/app-release.apk
# 5. 提交
git add -A && git commit -m "..."
# 6. 推送
git push https://x-access-token:<TOKEN>@github.com/Levanll/InventoryLedger.git HEAD:main
# 7. 打 tag 并推送
git tag -a vX.Y.Z -m "..." && git push <同上> vX.Y.Z
# 8. 创建 Release 并上传 APK
python scripts/create_release.py X.Y.Z --body notes/vX.Y.Z.md
# 9. ★ 发版后核对（见下）
```

### ★ 发版后必须核对状态表

**每一步都跑命令，不要凭印象填。** 发布时容易只顾流程，HANDOFF 第二节
的「当前状态」表沿用上一版数字——v1.4.0 就这样漏了 APK 体积和行数。

```bash
# 版本号（三处必须一致）
grep -E 'versionCode|versionName' app/build.gradle.kts
grep -n 'v[0-9]' HANDOFF.md | head -3
grep -n 'versionCode' docs/index.html

# APK 体积（精确到两位小数，与状态表比对）
ls -l app/build/outputs/apk/release/app-release.apk | awk '{printf "%.2f MB (%d bytes)\n",$5/1048576,$5}'

# 大文件行数（技术债节里写的数字）
for f in InboundScreen MainViewModel InventoryScreen; do
  printf "%-18s %s\n" "$f" "$(wc -l < app/src/main/java/cn/levanll/inventory/ui/$f.kt)"
done

# .kt 文件总数（十六节「第一件事」里写的数字）
find app/src/main/java/cn/levanll/inventory -name "*.kt" | wc -l

# tag 指向与实际 HEAD（打 tag 后若还有补丁，状态表要说明）
git rev-parse vX.Y.Z^{commit}
git log --oneline vX.Y.Z..HEAD

# 旧版本号是否还有残留（只应剩升级链等历史引用）
grep -rn "旧版本号" README.md README_EN.md docs/index.html docs/en/index.html
```

**最后一条尤其重要**：v1.4.0 发布时漏改了 6 处版本号字符串
（hero-badge、APK 文件名、versionCode、adb 示例、升级链），
推送到线上后才被发现。改完必须 grep 一遍。

**站点显示旧内容时先查 Pages 构建状态**，不要急着改文件：

```bash
# 用 token 查（匿名访问这个端点会 404）
curl -H "Authorization: Bearer <TOKEN>" \
  https://api.github.com/repos/Levanll/InventoryLedger/pages/builds/latest
# status=built 且 commit 指向最新提交，才说明站点真的更新了
```

### Release 描述必须是中英对照

格式对齐 LanPulse（`scripts/update_releases.py` 里有可复用的实现）：

```
## 本次更新          ← 中文段开头
（一段话概述）

### 新增 / 改进 / 修复 / 下载

---

<!-- English version below / 以下为英文版 -->

## What's new        ← 英文段开头
（对应的英文概述）

### Added / Improvements / Fixes / Downloads
```

**两段章节必须完全对称**，每段自带下载表与安装提示，不共享。
三个版本的 Release 现在都是这个结构，改动时保持。

### 创建 Release 时防乱码

PowerShell 把对象转 JSON 字符串时会破坏中文（变 `?`）。**必须走字节**：

```powershell
$json = $bodyObj | ConvertTo-Json -Depth 5
$bytes = [System.Text.Encoding]::UTF8.GetBytes($json)
Invoke-WebRequest -Body $bytes -ContentType "application/json; charset=utf-8"
```

更稳的做法是用 Python 的 `json.dumps(ensure_ascii=False).encode("utf-8")`，
见 `scripts/update_releases.py`。

创建后必须验证：`$rel.body -match '\?\?\?'` 为 false。

### token

从 `D:\Documents\deepseek-harness\default-workspace\lanpulse\.gh_token` 读取。**只读，不改该目录任何内容。** 只在推送命令的 URL 里临时使用，**不要写入 git 配置或任何文件**。

这个文件曾被删除过一次导致推送失败。缺失时向用户要新 token，不要试图从别处找凭证。

---

## 十二、库存列表：折叠与滚动指示条（v1.2.0）

这两个功能都在 `InventoryScreen.kt`，样式组件在 `Widgets.kt`。

### 两级折叠

数据结构上，`InventoryUiState.collapsedRoots: Set<Long>` 存的是**已折叠的 id**，不是已展开的。
这样默认全部展开符合直觉，新出现的分类也默认展开。

`toggleGroup(id)` 负责加减集合，一级与二级共用同一个集合——id 全局唯一，不需要分开存。

列表渲染是两层 `groupBy`：

```kotlin
state.items.groupBy { it.catL1 ?: "" }
    .mapValues { (_, rows) -> rows.groupBy { it.catL2 ?: "" } }
```

`items` 已按分类树排好序，`groupBy` 保持插入顺序，所以嵌套两层即得到正确的两级分组。

**关键点：折叠用的是 `catL1Id` / `catL2Id`，不是分类名。**
不同一级下可能存在同名二级（如「服装/配饰」与「日用家居/配饰」），用名字当 key 会串组。
这两个 id 由 `ItemWithCategory` 投影从 SQL 带出（`c1.id AS catL1Id, c2.id AS catL2Id`）。

### 滚动指示条

组件是 `Widgets.kt` 的 `ScrollIndicator`，接 `LazyListState`。几条实测得出的设计：

1. **滑块只在 draw 阶段算**（`drawBehind`）。最初在组合阶段读 `listState.layoutInfo`，
   每滚动一帧都触发重组，这是卡顿主因。
2. **拖动用 `rememberDraggableState` + Channel**，回调里只做整数运算并 `trySend`。
   最初每次拖动事件都 `scope.launch` 一个协程，高频拖动时协程堆积，表现为明显延迟。
   Channel 用 `CONFLATED`，只保留最新目标。
3. **拖动起点做快照**（`thumbStartPx`、`accumPx`）。若边拖边读 `firstVisibleItemIndex`，
   会与自身滚动形成正反馈而抖动。
4. **位置换算用滑块行程**（`usablePx`），不是条目索引。最初的写法拿 `baseIndex` 累加，
   量纲错配，永远到不了底部。
5. **上下留白必须相等**（各 10dp）。底部曾误用列表的 96dp 内容留白
   （那个留白是给最后一项能滚到 TabBar 上方用的），导致滑块悬在半空。

### 分类 chips 曾经完全不显示

`CategoryDao.listRootStats()` 原来的 JOIN 是错的：

```sql
-- 错误：商品的 category_id 指向末级分类（T恤），永远不等于一级分类（服装）的 id
FROM category c JOIN item i ON i.category_id = c.id WHERE c.depth = 1
```

改成递归 CTE 把每个商品沿 `parent_id` 向上回溯到所属一级分类再聚合。
修复前查询恒返回 0 行，修复后正确返回 4 个一级分类、21 个商品。

---

## 十二·五、「已用完」分区与双语补全（v1.3.0）

### 已用完分区

归零弹窗有「删除 / 保留记录」两个选项，但 `ItemDao.search()` 固定带 `WHERE quantity > 0`，
**两者都会让商品立刻从列表消失**，用户看不出差别，「保留记录」形同虚设。

现在：`deleted_at IS NULL AND quantity <= 0` 的商品由 `ItemDao.listUsedUp()` 取出，
渲染成列表底部的可折叠分区（`UsedUpHeader` / `UsedUpRow`，在 `InventoryScreen.kt`）。
展开后每行有「恢复」「删除」。

**踩过的坑**：`adjustQty()` 里先 `refreshInventory()` 再回调 `onZero()`，
所以归零那次刷新查不到刚归零的商品。弹窗被「保留记录」关掉后必须**再刷一次**，
否则用户点了保留看不到任何东西。这个缺陷就是本版本要修的核心问题。

### 双语的三层边界

| 层 | 载体 | 处理 |
|---|---|---|
| 界面文案 | `I18n.s(中文, English)` | 内联，切换即重组 |
| 业务异常 | `AppException(code, 中文, payload, en = 英文)` | `message` 按当前语言动态返回，UI 直接展示 `e.message` |
| 历史数据 | `stock_record.note` | **存稳定英文键**，显示时经 `RecordNotes.of()` 翻译 |

第三层最容易漏。`note` 是落库的历史事实，写入时按当时语言存会导致切语言后新旧记录混杂。
历史数据里已写死的中文（v1.3.0 之前）无法追溯改写，所以 `RecordNotes` 同时登记中文原文与英文键。

**`AppException` 的参数顺序有讲究**：`(code, zh, payload, en)` —— payload 在第 3 位是为了兼容
既有的 `AppException(code, "中文", mapOf(...))` 调用点，英文用具名参数 `en =` 传入。

### R8 规则曾经完全无效

`proguard-rules.pro` 里写的是 `com.example.inventory.**`，实际包名是 `cn.levanll.inventory`。
四条 keep 规则自项目创建起就没生效过，`AppException` 一直被混淆成 `C1.a`。
v1.3.0 修正后，`mapping.txt` 里这三个类保留原名，而未加 keep 的 `CategoryService` 仍是 `B1.l`。
**改完 proguard 规则必须查 mapping.txt 验证，不能只看构建成功。**

---

## 十二·六、v1.3.1：发布后审查修了什么

v1.3.0 的 APK 发出后做了一次代码审查，发现 6 个问题。**其中 2 个是真 bug，
且都出在本版本刚改过的代码里** —— 值得单独记下来，因为它们的成因相同：
修一个问题时带出了另一个。

### 空库存时「已用完」分区不渲染（最严重）

`InventoryScreen` 的空状态判断写的是 `state.items.isEmpty()`，而「已用完」分区
写在 `else` 分支的 `LazyColumn` 里。于是：把**最后一个**商品减到 0、选「保留记录」，
主列表空了 → 走 `EmptyState` → 分区连同「恢复 / 删除」入口一起消失，
界面显示「还没有商品」。

**这正是 v1.3.0 要解决的问题本身**，只是在空库存这个边界上仍然存在。
改为 `items.isEmpty() && usedUp.isEmpty()` 才算真正空库存。

**教训**：新增一个「附加分区」时，要检查所有会提前 return 的分支
（空状态 / loading / 错误态），确认附加分区在每条分支上都有落点。

### 条码改名后未失效内存缓存

v1.3.0 把写操作收进事务时，把 `barcodeLookup.remember(...)` 换成了
`inv.renameItemAndMemo(...)`。但 `remember()` 末尾有一句 `cache.remove(code)`，
新方法只写表、不清缓存。结果：同一会话内先扫过该条码、再改名、再扫，
`lookup()` 会命中旧 `ProductInfo` 把旧名字填回表单。

修法：在 `BarcodeLookupService` 加 `invalidate(barcode)`，改名成功后调用。

**教训**：把逻辑从 A 挪到 B 时，要检查 A 除了「主职责」之外还顺手做了什么
（清缓存、重置状态、裁剪队列）。这类附带行为最容易在搬运中丢失。

### 其余 4 项（工程侧，不影响用户）

- `scripts/create_release.py` 重跑时 DELETE 返回 204 无 body，`json.loads(b"")`
  抛的 `JSONDecodeError` 不是 `HTTPError`，不被捕获 → 直接崩。空 body 要单独处理。
- 该脚本 docstring 的示例写了不存在的 `--body-file`。
- 站点滚动带副本 figure 漏了 `aria-hidden`，屏幕阅读器会把同一张图读两遍。
- `scripts/uihelp.py` 的临时文件写死到 `test-artifacts/`，该目录归档后工具直接崩溃。

### 为什么发 1.3.1 而不是重发 1.3.0

APK 已发出，重传同一 tag 的资产会破坏「tag 对应一份确定产物」的语义，
且 versionCode 未变，已装用户不会收到更新提示。发小版本是唯一干净的做法。

**发版前自查**：改动涉及「列表 / 分区的显隐」与「跨层搬运逻辑」时，
对照上面两条教训各检查一遍。

---

## 十二·七、应用内更新（v1.4.0）

### 三个文件的分工

| 文件 | 职责 |
|---|---|
| `domain/UpdateChecker.kt` | 查 GitHub Releases、语义化版本比较、24 小时闸、隐私同意状态 |
| `domain/UpdateDownloader.kt` | 下载（.tmp → 改名）、签名校验、唤起安装器、启动时清理 |
| `ui/UpdateDialogs.kt` | 五个弹窗（同意 / 新版本 / 下载中 / 校验中 / 失败 / 需授权） |

### 隐私：为什么首次启动要问

这个项目一贯不替用户做决定（保存弹窗确认、条码冲突三选一、归零问删还是留）。
检查更新同样如此：`consentState()` 是**三态**（null = 没问过，true / false），
null 时弹一次询问框。拒绝写进 SharedPreferences，此后 `check()` 第一行就 return，
一次请求都不发。

### 几个容易做错的点

**版本比较不能用字符串**：`"1.10.0" < "1.9.0"` 按字典序为真，会漏掉更新。
`isNewer()` 逐段比数字，缺段补 0，解析不出的段按 0 处理 —— 宁可漏报也不误报，
误报会让用户看到一个装不上的「新版本」。

**下载地址必须从 assets 取**，不能按版本号拼：文件名 `InventoryLedger-1.4.0.apk`
带版本号，拼错就 404。

**先写 .tmp 再改名**：否则下载中断留下的半截文件会被 `listFiles()` 扫到，
可能被当成「已下载完成」。

**不能在触发安装后立刻删文件**：`startActivity(ACTION_VIEW)` 是异步的，
本进程可能立刻被切到后台，此时删文件会和系统安装器抢读，
表现为「解析包时出现问题」。正确做法是**下次启动时**删
（`UpdateDownloader.cleanupStale()`，阈值 24 小时，给同会话重试留余地）。

**放 cacheDir 不放 filesDir**：cacheDir 在存储紧张时系统会自动回收，
是「可以随时丢」的语义。filesDir 不会被自动清，写错了就永久占用用户空间。

**`retryInstallAfterPermission()` 要防死循环**：用户从「安装未知应用」设置页
返回后，若仍未授权，直接调 `startUpdateDownload()` 会立刻又被设回
`NeedInstallPermission`，形成弹窗反复跳。现在的做法是「未授权则再跳一次设置页」。

### 权限与 FileProvider

新增 `REQUEST_INSTALL_PACKAGES`。Android 7.0+ 不能用 `file://` 跨应用传文件
（FileUriExposedException），必须走 FileProvider：

- `res/xml/file_paths.xml` 只暴露 `cache-path` 的 `updates/` 子目录，
  **不要写 `path="/"` 或 `<root-path>`**，那等于把整个缓存/根目录交出去
- Manifest 里 `exported="false"` + `grantUriPermissions="true"`
- 安装 Intent 必须加 `FLAG_GRANT_READ_URI_PERMISSION`

Android 8+ 还要 `canRequestPackageInstalls()` 检查，否则用户点安装没反应。

### 验证中发现并修掉的一个缺陷

第一次装 v1.4.0 后每个冷启动都会**先闪一下「允许检查更新？」再自动消失**。

根因：`SettingsUiState.updateCheckEnabled` 的 `null` 有两种含义 ——
「还没从磁盘加载完」和「加载完了但用户确实没表态」。两者都是 null，
于是第一帧必然渲染询问框，等 `initUpdateState()` 读完磁盘才被真实值覆盖。

修法：加 `consentLoaded` 字段，弹窗条件改为
`consentLoaded && updateCheckEnabled == null`；「发现新版本」的条件也从
`!= null` 收紧为 `== true`（原写法会把加载中的 null 也算进去）。

**教训**：状态字段用 `null` 表达"未知"时，要区分「还不知道」与「知道了是没有」。
只要这个字段能驱动 UI，就必须配一个 loaded 标志，否则冷启动第一帧会闪。

### 真机验证方法（2026-11-13 在模拟器上实际走通）

已是最新版的 App 检测不到更新，所以要**临时把 versionName 改低**构建一个包
装上，它就会检测到远端有新版，从而完整走一遍
同意 → 提示 → 下载 → 校验 → 安装 → 清理。验证完装回正式包。

**必须用 release 降版包，不能用 debug 包。** 这一条用血的教训换来的：
第一次用 debug 包（versionName 改低）测试，下载下来的是 release 包，
两者签名不同 —— **我们自己的签名校验逻辑正确地拦下了它**，提示
「安装包校验失败，请重试」。这既证明了校验有效，也说明 debug 包走不完流程。

**完整升级链实测通过**（模拟器 stoveside34 / x86_64 API 34）：
v1.3.0(4) → 下载 v1.3.1 的 APK → 系统安装器 → v1.3.1(5)。

**自动清理双向验证**：把 cache 里的 APK `touch -d @<25小时前>` 后重启，
文件被删；新建的文件保留不动。24 小时阈值工作正常。

`res/xml/` 是空目录名，`file_paths.xml` 是 v1.4.0 新建的，不要以为原来就有。

### 模拟器环境（供以后复用）

```bash
export ANDROID_AVD_HOME=F:/android-dev/avd
export ANDROID_SDK_ROOT=F:/android-dev/sdk ANDROID_HOME=F:/android-dev/sdk
cd F:/android-dev/sdk/emulator && ./emulator.exe -avd stoveside34 \
  -no-snapshot -no-audio -no-window -gpu swiftshader_indirect \
  -no-boot-anim -port 5554
```

**踩过的坑：这台机器上 adb server 会被反复杀掉。**
表现为每次 `adb` 调用都打印 `daemon not running; starting now`，
紧接着 `device offline`，命令尾部还会挂住不返回。

应对：
1. 把 `start-server` 与后续操作**放在同一个 shell 调用里**，
   中间留 4–6 秒等 server 起稳
2. 每次调用完用 `job_kill` 收尾 —— 理由与教训见第十五节「后台任务忘了收尾」
3. **不要**设 `ADB_SERVER_SOCKET=tcp:127.0.0.1:5037`，会让连接更糟
   （报 `cannot start server on remote host`）
4. 卡死后 `adb kill-server` + `start-server` 能恢复，但要重新等设备上线

关闭模拟器用 `adb -s emulator-5554 emu kill`；`emulator.exe` 进程可能残留，
属正常，qemu 子进程退出即可。

**验证时的一个操作顺序坑**：卸载重装会把「安装未知应用」的授权清零
（该权限按包名保存），所以每次重装后做应用内更新，都要重新授权一次。
第一次授权后要**先在设置页打开开关 → 返回应用**，弹窗才会自动重试；
若先返回再点，会再次跳到设置页（这是 `retryInstallAfterPermission` 的预期行为）。

---

## 十三、设计决策（不要轻易推翻）

| 决策 | 理由 |
|---|---|
| 盘点功能已移除 | 个人场景下逐项核对成本远高于收益，用随时加减替代 |
| 批量出库已移除 | 与列表内加减重复，多一层选择成本 |
| 数据导出不提供 | 保持界面简洁，换机接受重新录入 |
| 云同步不做 | 隐私优先，避免后端维护成本 |
| 系统通知不做 | 需通知权限，过期提醒只在打开应用时出现 |
| 归零不自动删商品 | 误删不可逆，且历史流水要能引用 |
| 三级上限 | 不加限制分类树会无限膨胀 |
| 条码改名不锁死 | 弹出三选项让用户决定条码归属，而不是禁止改名 |
| 折叠用「折叠集合」而非「展开集合」 | 默认全部展开符合直觉，新分类也默认展开 |
| 折叠支持两级 | 只有一级折叠时，二级分类多的分组（如「服装」下 4 个二级）仍然很长 |
| 二级头加主色竖条 | 原本对比度只有一级一半，长列表里被当成普通分隔线而忽略 |
| 商品行跟随二级缩进 | 不缩进会让商品看起来属于一级分类而非二级 |
| 轮播容器不设 overflow | 见「十、产品站点」，靠内边距留余量无法覆盖任意放大倍数 |
| 站点截图不改图 | 白底是 App 本身的浅色模式，改图会失真；用画框适配更诚实 |

**这些都是用户明确拍板或经过实测验证的，改动前先确认。**

---

## 十四、下一步可能的工作

来自 README 的 Roadmap，优先级未定：

- [ ] 条码识别增强（接入商业库，用户自备 Key）
- [ ] 桌面小组件（显示临期数量）
- [ ] 批量编辑（多选改分类）
- [ ] 图片附件（`image_uri` 字段已预留）
- [ ] 深浅色手动切换（当前跟随系统）

### 技术债 / 可改进处

- `InboundScreen.kt` 899 行，是最大的单文件，可拆分
- `MainViewModel.kt` 1207 行，职责偏多（v1.4.0 加更新流程后又长了 200 多行，拆分优先级上升）
- `InventoryScreen.kt` 940 行
- 扫码功能尚未在荣耀设备实测
- 站点未做移动端真机验证，窄屏下轮播与表格的换行未确认
- `test-artifacts/` 已于 2026-11-10 归档到 `F:\deepseek-harness\_archive\20261110-test-artifacts\`（164.7 MB），仓库内不再存在
- 设计方案与页面规格已补齐 1.2.0 / 1.3.0 的实现细节，后续改功能时同步维护

---

## 十五、事故记录（教训）

### 源码毁灭事故

上一轮重构时，脚本里写了：

```powershell
if (Test-Path $newDir) { Remove-Item $newDir -Recurse -Force }
Move-Item $oldDir $newDir
```

因为目标目录已存在，`Remove-Item -Recurse -Force` **删掉了整个 `cn` 树，包含全部 22 个 .kt 源文件**，随后 `Move-Item` 失败。

**标准：在执行任何递归删除前，必须打印解析后的绝对路径和目录内容，确认是目标对象再删。优先移动到归档而不是删除。**

### 后台任务忘了收尾

在模拟器上验证 v1.4.0 时，为了赶流程连续起了 7 个后台任务。其中
一个（`am start -W` 检查安装结果）拿到需要的输出后我没杀掉，它一直
挂在那里，直到用户发现并问「为什么有个任务一直在跑」。

**根因**：这台机器上 adb server 会被系统反复杀掉（见十二·七节）。
`am start -W` 要等启动结果回传，adb 一断就永久阻塞，不会自己退出。

**标准：后台任务只是「不阻塞我继续干活」，不是「不用管」。**

- 起后台任务后，只要拿到了你要的那段输出，**立刻 `job_kill`**
- 不要指望它自己结束 —— 涉及网络、设备、外部进程的命令都可能永久阻塞
- 结束一批工作前，看一眼还有没有 `running` 状态的任务
- 把 `start-server` 与依赖它的命令**放在同一个 shell 调用里**，
  避免跨调用时 server 已被杀

这条在十二·七节也提过（当时混在模拟器环境里），但因为位置太深没被遵守。
现在提到事故记录，与「递归删除」并列 —— 两者都是「操作完成就该收尾」的同类问题。

### 提交身份与历史重写

仓库的作者/提交者身份统一为 `InventoryLedger Bot <125116742+Levanll@users.noreply.github.com>`。

**为什么用 noreply 邮箱**：GitHub 的 noreply 格式 `{用户id}+{登录名}@users.noreply.github.com`
能让提交正确关联到账号（头像、贡献图都正常），同时不暴露真实邮箱。

**仓库级身份已设置**，新提交不会再变成别的名字：

```powershell
git config user.name  "InventoryLedger Bot"
git config user.email "125116742+Levanll@users.noreply.github.com"
```

**已做过的历史重写**（2026-11-10）：11 个提交原本是 `DSH <local@dsh>`，用 `filter-branch` 全部改写后强制推送。
连带被改写的 `v1.0.0` 标签也做了 force push，事后清理了 `refs/original`。

**踩坑：`filter-branch --env-filter` 在 PowerShell 里传 here-string 会被拆行**，报 `fatal: bad revision 'Bot`。
正确做法是把 export 语句写成单行、用分号分隔：

```powershell
git filter-branch -f --env-filter "export GIT_AUTHOR_NAME='X'; export GIT_AUTHOR_EMAIL='Y'; export GIT_COMMITTER_NAME='X'; export GIT_COMMITTER_EMAIL='Y'" -- --all
```

**注意**：`filter-branch` 会改写所有引用的提交 hash，必须 `--force` 推送，且会让所有已 clone 的副本失效。
只在确实需要时做，且做完要确认远端分支与标签都已更新。

### 其他值得记的

- 用 PowerShell 的 `System.Drawing` 画图会遇到数组运算语义、`New-Object` 构造器歧义、UTF-8 BOM 三个坑。几何绘制改用 Python 纯计算
- 批量正则替换 Kotlin 源码时，跨行模板字符串与注释会被误伤。要么收紧正则（只匹配单行、不含 `$` 插值），要么逐条 `edit`。**改完必须编译验证**
- adb 传输二进制会损坏，必须 base64 编码后 push，再 `base64 -d`
- `adb shell screencap` 重定向到本地文件会损坏 PNG，必须先存到设备再 `adb pull`
- 坐标点击不可靠（布局会变），用 `scripts/uihelp.py` 按文字定位
- `Start-Job` 起的 HTTP 服务器会随 PowerShell 命令结束而终止，要用 `Start-Process` 起独立进程
- 查端口占用用 `Get-CimInstance Win32_Process` 匹配 `CommandLine`，`Get-NetTCPConnection` 不一定能拿到
- 写 PNG 时 `IHDR` 的颜色类型必须与每行字节匹配：RGB 用类型 2（3 字节/像素），RGBA 用类型 6（4 字节/像素），不匹配会生成打不开的文件
- PowerShell 读取 PNG 的字节偏移容易算错（IHDR 实际从第 16 字节开始），验证图片尺寸优先用 Python 解析
- **启用 Pages 用 `Invoke-WebRequest -UseBasicParsing`**，body 显式转 UTF-8 字节。
  用 `Invoke-RestMethod` 直接传对象会返回 400
- PowerShell 的 `.Replace()` 对含全角标点的长串容易静默不命中，替换后**必须回读文件确认**，
  不能只看命令输出

### 三次判断错误（不是环境问题，是我自己的问题）

**1. 误判 LanPulse 的 Release 没有英文**

只看了 `body` 前 400 字符就下结论说"LanPulse 的 Release 全是中文"。
实际它每个 Release 都是中英对照，英文段在 2000 字符之后，用 `## What's new` 开头。

**教训：判断一个文件/文档的结构，必须读完全文或至少扫一遍所有标题行，不能用开头片段代表整体。**

**2. 把缓存当成渲染缺陷**

浏览器加载 `/` 与 `/en/` 时命中了旧缓存，导致中文页显示英文内容。
在没有排除缓存的情况下，我一度认为是文件被写错了。

**教训：本地静态站点验证时，URL 加 `?v=N` 破缓存，或先确认 `document.documentElement.lang` 与预期一致，再判断内容对错。**

**3. 声称 Pages 需要用户手动启用**

第一次调 `POST /repos/{owner}/{repo}/pages` 返回 400，我判断为 token 权限不足，
让用户去网页手动操作。实际上换用 `Invoke-WebRequest -UseBasicParsing` 加 UTF-8 字节后一次就成功了（201）。

**教训：API 返回 400 是「请求有问题」，401/403 才是「权限有问题」。**
诊断前先分清状态码含义，不要把自己的请求格式错误归因给用户权限。

---

## 十六、给下一个会话的第一件事

```powershell
cd "D:\Documents\deepseek-harness\default-workspace\inventory-android"
git log --oneline -3          # 看最近三个提交，确认在 main 上
git status                    # 确认工作区干净
git config user.name          # 应为 InventoryLedger Bot
Get-ChildItem app\src\main\java\cn\levanll\inventory -Recurse -Filter *.kt | Measure-Object
# 应该是 30 个文件（v1.4.0 起；新增文件时同步这个数字）
```

**不要靠 SHA 核对起点**：每次提交都会让它过期，用 `git log` 看提交标题判断即可。

然后读 `docs/设计方案.md` 和本文件的第十二节（折叠与滚动条），再动手。

**用户偏好**：中文交流、直奔结论、不写客套话、给证据不给承诺、遇到阻塞说清「卡在哪 + 排除了什么 + 需要什么决策」。
