# APK 源码对应表

本表记录仓库当前提供的 APK。SHA-256 用于辨认二进制；"首次包含当前字节的提交"是溯源线索，不等同于已完成可重复构建验证。完整源码应包括 Android 资源、Manifest、Gradle 构建文件及所需非系统库的对应源码。当前版本按木兰宽松许可证第 2 版（MulanPSL-2.0）分发。

| SHA-256 | 对应文件（含相同内容的别名） | 首次包含当前字节的提交 | 说明 |
|---|---|---|---|
| `C00B8631DCC36809DB36B7D1F42F6A346BD0857241AB89D71C8C8E6EF3CE1E4F` | `deliverables/tiedun/tiedun-shield-v3.0-adb.apk`、`apk/tiedun/debug/tiedun-shield-v3.0-adb.apk` | [`990eb89`](https://github.com/lilining308-prog/tiedun/tree/990eb89e2bd976071a01725c6925d3fb9ca111a4) | **adb 变体** MulanPSL-2.0 debug 构建（2026-12-05）：锁机音量触发、ADB 守护、ADB 锁定修复；系统界面防误杀；锁屏弹出 + 息屏唤醒；UI 状态去重。两文件字节相同。配对源码包 `deliverables/tiedun/tiedun-shield-v3.0-adb-source.zip`（SHA-256 `4AD60828DC5E41ECF54AA33355740B5D2E2CE75703B8CC6B568EBA71620A671D`，源码基线 `a0cdf2d`）。 |
