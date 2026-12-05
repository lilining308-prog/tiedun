/*
 * Copyright (C) 2026 liyan
 *
 * tiedun 铁盾 is licensed under Mulan PSL v2.
 * You can use this software according to the terms and conditions of
 * the Mulan PSL v2.
 * You may obtain a copy of Mulan PSL v2 at:
 *          http://license.coscl.org.cn/MulanPSL2
 * THIS SOFTWARE IS PROVIDED ON AN "AS IS" BASIS, WITHOUT WARRANTIES OF ANY KIND,
 * EITHER EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO NON-INFRINGEMENT,
 * MERCHANTABILITY OR FIT FOR A PARTICULAR PURPOSE.
 * See the Mulan PSL v2 for more details.
 *
 * SPDX-License-Identifier: MulanPSL-2.0
 */

package com.lilining.lockescape

import android.content.Context
import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * ADB 无障碍守护：常驻 sh 循环每 2 秒校验 enabled_accessibility_services，
 * 若本应用条目被移除则自动补回并启用。
 *
 * 抗杀设计（root 与非 root 同等待遇，不依赖 root）：
 * - 启动一律用「setsid + &」把循环脱管为孤儿进程（独立会话、挂到 init）：
 *   · root 通道：su 拉起；
 *   · Shizuku 通道（免 root）：Shizuku 拉起的只是立刻退出的外壳，真正的循环
 *     与调用方 binder / Shizuku 客户端生命周期完全解耦 —— App 被杀、被划掉、
 *     Shizuku 回收客户端进程，都不影响守护继续运行。
 * - 单实例与存活自述由 /data/local/tmp/td_guard/（shell 与 root 均可写）里的
 *   lock / alive / stop 标记承担；心跳超过 7 秒视为死亡，可被重新拉起接管。
 *
 * 安全边界（硬性）：
 * - 只补回本应用自己的无障碍服务条目，绝不移除其它应用条目；
 * - 绝不阻止卸载、绝不修改包管理器安装状态；
 * - 可随时停止守护进程，停止后不再改写任何系统设置。
 */
object AdbGuardDaemon {

    internal const val PKG = "com.lilining.lockescape"
    internal const val SERVICE_COMPONENT = "com.lilining.lockescape/.EscapeAccessibilityService"
    internal const val INTERVAL_SECONDS = 2

    private const val DIR = "/data/local/tmp/td_guard"

    @Volatile
    private var channel: String = ""

    /** 当前守护通道展示名。 */
    fun channelLabel(): String = if (channel.isEmpty()) "自守护" else "$channel 通道 · 自守护"

    /**
     * 守护是否在运行：查询心跳文件新旧（命令探测，root / Shizuku 择一执行）。
     * 孤儿循环不依赖内存句柄，应用进程重建后仍可识别。
     */
    fun isRunning(context: Context): Boolean = isRunningProbe()

    private fun isRunningProbe(): Boolean {
        val out = exec(probeCommand()) ?: return false
        return "TD_RUN" in out
    }

    /**
     * 拉起守护循环：root 可用走 root，否则走 Shizuku —— 两者都把循环
     * 脱管为孤儿进程。每条通道拉起后必须以心跳探测确认真正存活才算成功
     * （防止 su 被隐藏时静默假成功），失败自动切换下一条通道。
     */
    @Synchronized
    fun start(context: Context): Boolean {
        if (isRunning(context)) return true
        if (rootUsable()) {
            runCatching {
                val p = Runtime.getRuntime().exec(arrayOf("su", "-c", startCommand()))
                p.errorStream.bufferedReader().use { it.readText() }
                p.waitFor()
            }
            if (awaitAlive()) {
                channel = "root"
                return true
            }
        }
        runCatching { ShizukuProcess.runForOutput(startCommand()) }
        if (awaitAlive()) {
            channel = "Shizuku"
            return true
        }
        return isRunning(context)
    }

    /** 轮询心跳确认循环真正拉起（每次 200ms，最多 5 次）。 */
    private fun awaitAlive(): Boolean {
        repeat(5) {
            java.lang.Thread.sleep(200)
            if (isRunningProbe()) return true
        }
        return false
    }

    /** 停止守护：写停止标记，循环 2 秒内自行退出并释放锁。 */
    @Synchronized
    fun stop(context: Context) {
        exec("mkdir -p $DIR 2>/dev/null; : > $DIR/stop")
        channel = ""
    }

    /**
     * 启动命令：setsid + & 脱管孤儿循环。单实例由 mkdir 锁 + 心跳接管保证
     * （旧循环心跳超过 7 秒视为死亡，新循环清理接管）。全部为常量拼接，
     * 无用户可控内容；shell 变量使用 \$ 转义，整体为单引号包裹的 sh -c 脚本。
     */
    internal fun startCommand(): String = "setsid sh -c '${loopScript()}' >/dev/null 2>&1 &"

    /** 存活探测命令：心跳文件 7 秒内刷新则输出 TD_RUN。 */
    internal fun probeCommand(): String =
        "test -f $DIR/alive && [ \$(( \$(date +%s) - \$(stat -c %Y $DIR/alive) )) -lt 7 ] && echo TD_RUN"

    /** 守护循环本体（sh 语法；不得包含单引号）。 */
    internal fun loopScript(): String = listOf(
        "D=$DIR",
        "mkdir -p \$D",
        "if [ -d \$D/lock ] && [ -f \$D/alive ] && [ \$(( \$(date +%s) - \$(stat -c %Y \$D/alive) )) -lt 7 ]; then exit 0; fi",
        "rm -rf \$D/lock \$D/stop",
        "mkdir \$D/lock",
        "while :; do",
        "  [ -f \$D/stop ] && { rm -rf \$D/lock \$D/stop; exit 0; }",
        "  cur=\$(settings get secure enabled_accessibility_services 2>/dev/null)",
        "  [ \"\$cur\" = \"null\" ] && cur=\"\"",
        "  case \":\$cur:\" in",
        "    *\":$PKG/\"*) : ;;",
        "    *)",
        "      if [ -z \"\$cur\" ]; then",
        "        settings put secure enabled_accessibility_services \"$SERVICE_COMPONENT\"",
        "      else",
        "        settings put secure enabled_accessibility_services \"\$cur:$SERVICE_COMPONENT\"",
        "      fi",
        "      settings put secure accessibility_enabled 1",
        "      ;;",
        "  esac",
        "  : > \$D/alive",
        "  sleep $INTERVAL_SECONDS",
        "done"
    ).joinToString("\n")

    /** 执行一条 shell 命令并读回输出（root 优先，Shizuku 兜底）；失败返回 null。 */
    private fun exec(command: String): String? {
        if (rootUsable()) {
            val out = runCatching {
                val p = Runtime.getRuntime().exec(arrayOf("su", "-c", command))
                val text = p.inputStream.bufferedReader().use { it.readText() }
                p.errorStream.bufferedReader().use { it.readText() }
                val code = p.waitFor()
                if (code == 0) text else null
            }.getOrNull()
            if (out != null) return out
        }
        return runCatching { ShizukuProcess.runForOutput(command).output }.getOrNull()
    }

    /** su 是否可用（缓存 30 秒，避免频繁探测）。 */
    @Volatile
    private var rootCheckAt = 0L

    @Volatile
    private var rootOk = false

    private fun rootUsable(): Boolean {
        val now = System.currentTimeMillis()
        if (now - rootCheckAt < 30_000L) return rootOk
        rootOk = runCatching {
            val p = Runtime.getRuntime().exec(arrayOf("su", "-c", "echo TD_OK"))
            val out = p.inputStream.bufferedReader().use { it.readText() }
            p.waitFor()
            out.contains("TD_OK")
        }.getOrDefault(false)
        rootCheckAt = now
        return rootOk
    }
}
