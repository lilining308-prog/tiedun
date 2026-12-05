<<<<<<< HEAD
QQ群 https://qm.qq.com/q/msNIXckO1W 
=======
QQ群 https://qm.qq.com/q/msNIXckO1W
>>>>>>> github/main
官网 https://tiedun.dpdns.org/
# tiedun 铁盾

**中文** | [English](README_EN.md)

Android 锁机应急 · 无障碍护盾：被锁机病毒 / 恶意锁屏控制时，**长按音量下 1.5 秒（或连按 4 次）** 呼出逃生控制台，经 Shizuku / root 强停、停用或卸载锁机组件——并常驻守护，防止复发。

## 核心思路

```
无障碍服务常驻监听前台切换 + 音量键组合（长按音量下 / 连按 4 次）
  → 触发全屏处理界面
  → 无障碍 / Root 通道获取当前顶层包名
  → 安全校验（黑名单、白名单、系统关键包）
  → Shizuku/root 执行：am force-stop → pm disable-user（或 pm uninstall）
  → 持续压制可选：2s 循环强停，防止问题组件自动重启
```

## 功能

| 能力 | 说明 |
|------|------|
| 黑名单护盾 | 监测前台应用，命中黑名单弹出警告并可处理 |
| 白名单保护 | 系统桌面、输入法、关键组件与用户白名单禁止操作 |
| 应急处理 | 强停 / 停用 / 卸载，执行前二次确认 |
| 持续压制 | 常开可选，控制台打开即压制，2s 循环强停 |
| Root 守护 | root 守护进程采集前台窗口，可选锁定本应用无障碍 |
| Shizuku 通道 | 无 root 时经 Shizuku 执行固定命令 |
| 逃生触发 | 长按音量下 1.5s 或连按音量键 4 次 |
| 运行保障 | 前台服务、开机恢复、电池优化引导、崩溃记录 |

## 触发方式

目标识别依赖用户开启无障碍服务；只有在目标应用成为前台窗口后触发，才会保留其包名。系统设置、桌面、系统组件和输入法窗口会清除之前的目标；处理界面自身不会覆盖目标。记录超过 2 分钟自动失效，防止误操作旧目标。按键触发只是打开人工确认界面，不会自动卸载或停用任何应用。

执行前会再次校验目标包名、最近捕获时间、用户白名单、当前默认桌面和当前输入法；目标变更或失效则停止操作。命令输出中出现失败提示、输出读取不完整或超时，都不会报告为成功；停用和卸载还需收到包管理器对应的成功回执。Shizuku 命令已经发出但结果未知时，不会通过 root 重复执行。

| 触发 | 操作 |
|------|------|
| 长按音量下键 | 按住 1.5 秒弹出处理界面 |
| 连按音量键 | 1.5 秒内连按 4 次弹出处理界面 |

## 处理动作

| 动作 | 命令 | 系统应用保护 |
|------|------|--------------|
| 强制停止 | am force-stop | 可执行但警告 |
| 停用 | pm disable-user --user 0 | 黑名单禁止 |
| 卸载 | pm uninstall --user 0 | 黑名单禁止，成功后返回桌面 |
| 持续压制 | 2s 循环 force-stop | 黑名单禁止 |

卸载成功会提示并返回桌面；失败时提示「可能删除失败」，可选择返回桌面或留在本页重试。

## 构建

```bash
gradle :app:assembleDebug
gradle :app:testDebugUnitTest
```

## 依赖与许可

- 本项目按 **木兰宽松许可证第 2 版（MulanPSL-2.0）** 发布，全文见 [LICENSE](LICENSE)。
- 唯一引入的第三方项目：[RikkaApps/Shizuku](https://github.com/RikkaApps/Shizuku)（Apache-2.0，root 权限通道，以依赖形式引入），完整许可文本见 [NOTICE](NOTICE)。
- 传递依赖（AndroidX / Material / Kotlin / Coroutines 等）逐项清单见 [docs/DEPENDENCY_LICENSES.md](docs/DEPENDENCY_LICENSES.md)。
- 分发 APK 时须提供与该 APK 对应的源码版本、`LICENSE`、`NOTICE`、`THIRD_PARTY_NOTICES.md`。
- APK 内 `assets/license/` 打包许可与源码获取说明。

## 设计说明

本项目为原创实现：界面、图标、文案与代码结构均独立设计，未复制任何第三方项目源码。

安全边界：

- 系统关键组件、默认桌面、输入法、Shizuku 与本工具自身禁止处理。
- Root 无障碍锁定仅在用户显式开启时生效，随时可关，不阻止卸载。
- 目标画像与评分仅作参考，不构成病毒鉴定结论。

---

本项目按木兰宽松许可证第 2 版（MulanPSL-2.0）发布，欢迎修改与扩展，请保留版权声明，修改后标注改动，并按 [LICENSE](LICENSE) 与 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) 履行相应义务。
