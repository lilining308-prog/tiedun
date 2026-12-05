# APK 源码对应表

本表记录仓库中已提交的 APK。SHA-256 用于辨认二进制；“首次包含当前字节的提交”是溯源线索，不等同于已完成可重复构建验证。完整源码应包括 Android 资源、Manifest、Gradle 构建文件及所需非系统库的对应源码。下面的提交目前仅在本地仓库历史中核对过，未逐个验证公开远端可访问。旧版 APK 的历史文件名不能证明它恰由该提交构建；请按提交历史追溯源码并核查对应关系。此表中的旧 APK 原始字节未作修改，因此不能把外置更正 NOTICE 误称为已嵌入旧包。本表记录的是事实与缺口，不是合规认证。表中 `2.0` 及更早版本按 GPL-3.0 分发，其授权与义务不因后续换标改变；自换标（2026-11-24，GPL-3.0 → MulanPSL-2.0）起的新版本按木兰宽松许可证第 2 版分发。

| SHA-256 | 对应文件（含相同内容的别名） | 首次包含当前字节的提交 | 材料状态 |
|---|---|---|---|
| `C00B8631DCC36809DB36B7D1F42F6A346BD0857241AB89D71C8C8E6EF3CE1E4F` | `deliverables/tiedun/tiedun-shield-v3.0-adb.apk`、`apk/tiedun/debug/tiedun-shield-v3.0-adb.apk`（2026-12-05 起为本字节） | [`990eb89`](https://github.com/lilining308-prog/tiedun/tree/990eb89e2bd976071a01725c6925d3fb9ca111a4) | **adb 变体** MulanPSL-2.0 debug 构建（2026-12-05）：修复锁机音量触发、ADB 守护闪退、ADB 锁定命令超时（ShizukuRemoteProcess 等待语义）、系统界面防误杀、锁屏弹出+息屏唤醒；配对源码包 `tiedun-shield-v3.0-adb-source.zip`（SHA-256 `7C4B9AA0154B5B3DDF8D0C39B8C5CBB378B90B56DE2DCEE058C06A5B1EA51065`）。上一字节 `07C2B08C…` 保留在 git 历史（`990eb89`）。 |
| `CA16A39A7A62CD6198BBCE726DBAF5F04CBDFE7863C7BFEA15366EE00CABFAB7` | `deliverables/lock-escape-current-release.apk`（2026-11-26 起为本字节；2026-12-05 文件已从当前树清理，字节见 git 历史） | [`21b4cc3`](https://github.com/lilining308-prog/tiedun/tree/21b4cc36999e9bcf8704e62ef0e16378b492e405) | standard 变体 MulanPSL-2.0 release 构建（2026-11-26）；内置 `assets/license/` 木兰全套材料，无 `assets/GPL/`。按原名原路径覆盖旧包，被覆盖字节保留在 git 历史。 |
| `E6881E944B1FCFA5DCE18A82A36244A73ADFAB468026668D8D70C1CC19144F4A` | `deliverables/tiedun/tiedun-shield-debug.apk`、`apk/tiedun/debug/tiedun-shield-debug.apk`（2026-11-26 起为本字节；2026-12-05 文件已从当前树清理，字节见 git 历史） | [`21b4cc3`](https://github.com/lilining308-prog/tiedun/tree/21b4cc36999e9bcf8704e62ef0e16378b492e405) | standard 变体 MulanPSL-2.0 debug 构建（2026-11-26），两文件字节相同；内置 `assets/license/` 木兰全套材料。按原名原路径覆盖旧包，被覆盖字节保留在 git 历史。 |
| `07C2B08CE291A1E877A42F6C3A519429EA6BF75E084259FF21DAABB95E169384` | `deliverables/tiedun/tiedun-shield-v3.0-adb.apk`、`apk/tiedun/debug/tiedun-shield-v3.0-adb.apk`（2026-11-26 UI 重绘后为本字节；2026-12-05 已换新，本行存档） | [`57a2ac5`](https://github.com/lilining308-prog/tiedun/tree/57a2ac590603f6388f0fbeec55e431d419f2e1da) | **adb 变体** MulanPSL-2.0 debug 构建（2026-11-26，Material 3 UI 重绘）：内置 Shizuku 优化的 ADB 无障碍守护（`ADB_GUARD` 门控）。内置 `assets/license/` 木兰全套材料。上一字节 `08CEDFC6…` 保留在 git 历史（`21b4cc3`）。 |
| `3AB9F8BD63A6A936CE513C13F6C648CE866F061659F94F5DDB9E5F045EE86A45` | `apk/tiedun-v2.0-official.apk`、`apk/tiedun-v2.0-release.apk`、`apk/tiedun-v2.0-su-direct-gpl.apk`、`apk/推荐下载-2.0正式版/铁盾-2.0正式版-推荐下载.apk`、`apk/推荐下载-2.0正式版/铁盾-2.0-SU直接启动-GPL版.apk` | [`103a8ca`](https://github.com/lilining308-prog/tiedun/tree/103a8ca353162aa447b377c04eb2e39d226560c3) | APK 含 GPL 材料；内置 NOTICE 仍含旧的 PhoneGuard 矛盾表述。分发时应随附对应源码与更正后的独立 NOTICE。 |
| `551E5050D4ABD7E925B896C1D53E042F0A716D63D381B28CFA5D2BC7D7700F38` | `apk/tiedun-v2.0-debug.apk`、`apk/调试版-开发测试/铁盾-2.0调试版-开发测试.apk` | [`be9875e`](https://github.com/lilining308-prog/tiedun/tree/be9875eeb6e7b01cad14e51597e5965db7638c9f) | APK 含 GPL 材料；内置 NOTICE 含旧表述，源码与构建可重复性仍待验证。 |
| `ABCFBC300D0FFD2E2C89A0DF9370B2271E8A1298400382C4B685C64CCD4CB711` | `apk/app-debug.apk`、`apk/调试版-开发测试/app-debug-当前调试版.apk` | [`c0700af`](https://github.com/lilining308-prog/tiedun/tree/c0700af38b75247823ea68497c9bff2f1fb7bc3b) | APK 含 GPL 材料；内置 NOTICE 含旧表述；“当前调试版”是历史文件名，不代表当前工作区源码。 |
| `2A6FFFD2049B4EF6FD197602668C59093222F79B8BEA32E3816E9FF579EEC3B1` | `apk/tiedun-v0.1.0-debug.apk`、`apk/历史版本-不推荐/铁盾-0.1.0历史调试版-不推荐.apk` | [`7ca1879`](https://github.com/lilining308-prog/tiedun/tree/7ca1879bb276f1b45d199c9b4afce195d9d379d9) | 历史 APK 内无 `assets/GPL/`；仅保留历史溯源，不作为推荐下载。必须随包另附 GPL 文本和对应源码。 |

2026-11-26 adb 变体构建换新后，上表前三行即当前交付包的登记：`tiedun-shield-v3.0-adb.apk` 自此为独立变体（Shizuku 无障碍守护），不再与 `tiedun-shield-debug.apk` 同字节。2026-11-25 护盾三功能构建换新后，上表前两行曾是当前交付包的登记：`app/build/outputs/` 下本地构建与之字节一致。被覆盖字节保留在 git 历史（2026-11-24 换标构建见 commit `a12f063` 之前的版本，GPL 时期旧包见 commit `526cd70` 之前的版本），本表不把被覆盖的字节冒称为仍在仓库工作区。

2026-11-25 本地验证：`testDebugUnitTest`（184 项、0 失败）、`assembleDebug`、`assembleRelease` 均成功；新 APK 内置 `assets/license/` 木兰全套材料、无 `assets/GPL/`。

2026-11-26 UI 重绘（Material 3 现代风，全部界面）后 adb 变体换新：`test`（0 失败）、`assembleAdbDebug` 成功；仅按既定口径换 `tiedun-shield-v3.0-adb.apk` 一个产物，其余包仍为前次字节。上一行验证记录：

2026-11-26 本地验证：`test`（standard/adb × debug/release 四变体单测，0 失败）、`assembleStandardRelease`、`assembleStandardDebug`、`assembleAdbRelease`、`assembleAdbDebug` 均成功；新 APK 内置 `assets/license/` 木兰全套材料、无 `assets/GPL/`。

2026-10-03 本地验证：从当前工作区执行 `testDebugUnitTest`（175 项、0 失败）、`assembleDebug`、`assembleRelease`、`lintDebug` 均成功；这些本地构建没有发布到 `apk/` 或远端，不能替代已发布 APK 的源码与许可义务。发布前应以最终二进制重新计算哈希，不能使用临时构建目录的哈希当作长期发布标识。

## 尚未解除的分发缺口

- `0.1.0` 两个历史 APK 内没有 GPL/第三方声明，且最初包含二进制的提交中没有 `LICENSE`；当时 `README.md` 曾把无法核实许可的 PhoneGuard 和 wasted 列作参考。保留历史文件不等于已向获取者补发许可和源码，也无法仅凭后来修正文档证明早期代码没有复用未授权实现。
- 对 `0.1.0` 的源码归属与实际分发范围，需要依据原始构建记录/作者材料进一步核实；本地 Git 历史和 APK 内容不足以代替这些证据。
- 三组 `2.0` APK 内附的旧版 NOTICE 与目前修订版不同；仓库文件的改动不会改变已经发布的二进制。表中的 `2.0` 正式包、SU 直启包和 release 包字节完全相同，区别仅是文件名，不能把它们解释为不同构建。
- 上表只验证字节相同的别名和首次出现的 Git 提交，尚未验证这些提交构建出的 APK 与表中二进制相同，也未核实所有历史获取者能取得对应源码及依赖声明。因此目前不能据此宣称所有历史分发均已完全合规。
- 旧版 `SOURCE_PATHS.md` 只指向随时间变化的 `main`，没有标注该 APK 的固定源码提交；本表提供查找线索，但在确证对应构建源码之前，不应对该旧包作“已满足 GPL-3.0 对应源码提供义务”的结论。
- 新构建版本需与配套源码一同交付；不断变化的远端 `main` 不能代替与具体 APK 对应的源码。
- 未核实早期衍生/引用关系前，不把 `0.1.0` 历史包或其源码宣称为已经消除 PhoneGuard/wasted 来源疑点的版本。
- `app/build.gradle.kts` 的 release 构建目前仍使用 debug 签名。更换签名或发布渠道时也须单独标识生成物；本表不把本地 release 构建冒称为已发布正式 APK。

## 分发核对

对于旧版二进制，已在仓库文档中停止把它们当成“当前构建”宣传；若仍提供下载，须先确认对应源码、许可与可获取途径，并在下载处直接给出。已有下载链接和历史获取者不因本表的补充而自动得到材料。

1. 对实际提供的 APK 计算 SHA-256，按哈希核对对应源码版本，避免把不同内容的 APK 当成同一版本。
2. 下载页面同时提供该 APK 所对应的完整源码或固定提交及可获得源代码的明确方式，不能仅指向不断变化的 `main`。
3. 一并提供 `LICENSE`、`NOTICE`、`THIRD_PARTY_NOTICES.md` 和依赖的许可声明；对于 APK 内未附许可材料的历史版本，必须在包外补齐。
4. 若修改上游 GPL/Apache 代码，保留原作者声明、记录修改日期，满足 GPL-3.0 和 Apache-2.0 的修改声明要求。
5. 涉及第三方 AndroidX、Material、Kotlin 和 Shizuku 库时，按实际 APK 依赖清单逐项核对其版权与许可文本；本仓库目前未提供逐一核验过的完整依赖许可清单，不能把根目录 `NOTICE` 当作全部依赖已核验的证明。
6. 新构建的 APK 必须与同时提供的源码版本绑定；本地未提交源码只随本机存在，不会自动到达下载者。

核对已发布版本是否合规，需要实际向获取者提供上述材料并能证明材料与其 APK 对应；只在本地更新仓库文本无法追溯修复已经发生的分发。

本次检查没有修改 `apk/` 中历史二进制的字节，避免把无法溯源的重打包文件冒充原始版本；尚无证据可以把全部历史 APK 标为“完全合规”。

许可文件已修订并打入本地新构建；仓库的“暂停推荐”说明只有在这些文档实际进入分发渠道后才会对下载者可见。

下一步可独立完成的工作：核对四组 APK 与 Git 历史源码的实际构建对应关系，按发布构建的解析依赖生成逐项许可清单，然后为可验证的新版本同时提供固定源码及 APK。对既有获取者的材料交付仍需在实际分发渠道完成。
