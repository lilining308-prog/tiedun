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
import java.io.File
import java.io.InputStreamReader

/**
 * Root 守护进程：通过 su 启动一个受控 shell 循环。
 *
 * 职责：
 * 1. 周期采集当前前台窗口信息（dumpsys window / activity），写入应用可读状态文件；
 * 2. 可选地“锁定”本应用无障碍服务：若用户开启了 Keeper 且服务被系统或用户关掉，
 *    则重新写回 enabled_accessibility_services，并保留其它应用的无障碍服务条目。
 *
 * 安全边界（硬性）：
 * - 只有 Keeper 总开关打开时才会改写无障碍设置；
 * - 绝不清除、替换其它应用的无障碍服务；
 * - 绝不阻止卸载、绝不修改包管理器安装状态；
 * - 可随时停止守护进程；停止后不再改写任何系统设置。
 */
object RootMonitorDaemon {

    private const val SCRIPT_NAME = "root_monitor.sh"
    private const val STATUS_NAME = "root_monitor_status"
    private const val KEEPER_NAME = "root_keeper_enabled"
    private const val STOP_NAME = "root_monitor_stop"
    private const val LOG_NAME = "root_monitor.log"

    private const val PKG = "com.lilining.lockescape"
    private const val SERVICE_COMPONENT = "com.lilining.lockescape/.EscapeAccessibilityService"

    /** 守护是否在跑：状态脚本每 2 秒刷新一次状态文件，7 秒内视为存活。 */
    fun isRunning(): Boolean {
        val status = File("/data/data/$PKG/files", STATUS_NAME)
        return status.exists() && System.currentTimeMillis() - status.lastModified() < 7_000L
    }

    /** 写入 Keeper 开关标记（1=开启无障碍锁定，0=关闭）。 */
    fun setKeeperEnabled(context: Context, enabled: Boolean) {
        file(context, KEEPER_NAME).writeText(if (enabled) "1" else "0")
    }

    fun isKeeperEnabled(context: Context): Boolean =
        runCatching { file(context, KEEPER_NAME).readText().trim() == "1" }.getOrDefault(false)

    /** 启动 root 守护循环。返回是否成功拉起进程。 */
    @Synchronized
    fun start(context: Context): Boolean {
        if (isRunning()) return true
        val script = file(context, SCRIPT_NAME)
        val status = file(context, STATUS_NAME)
        val keeper = file(context, KEEPER_NAME)
        val stop = file(context, STOP_NAME)
        val log = file(context, LOG_NAME)
        stop.delete()
        if (!keeper.exists()) keeper.writeText("0")
        script.writeText(buildScript(status.absolutePath, keeper.absolutePath, stop.absolutePath, log.absolutePath))
        // 统一走执行引擎：setsid + & 拉起孤儿循环，与调用方进程解耦
        return runCatching {
            val (ok, _) = ShellExecutor.execute(
                "setsid sh ${script.absolutePath} >/dev/null 2>&1 &",
                ShellExecutor.Mode.ROOT
            )
            ok
        }.getOrDefault(false)
    }

    /** 停止守护进程。先写停止标记（脚本 2 秒内自退出），再经引擎补一刀 pkill。 */
    @Synchronized
    fun stop(context: Context) {
        runCatching { file(context, STOP_NAME).writeText("1") }
        runCatching { ShellExecutor.execute("pkill -f root_monitor.sh", ShellExecutor.Mode.ROOT) }
    }

    /** 读取守护进程最近一次写出的前台窗口摘要。 */
    fun statusText(context: Context): String =
        runCatching { file(context, STATUS_NAME).readText().trim() }.getOrDefault("")

    fun keeperLog(context: Context): String =
        runCatching {
            file(context, LOG_NAME).readLines().takeLast(8).joinToString("\n")
        }.getOrDefault("")

    fun lastForegroundPackage(context: Context): String {
        val raw = statusText(context)
        val match = Regex("([A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+)/").find(raw)
        return match?.groupValues?.get(1) ?: ""
    }

    private fun file(context: Context, name: String): File =
        File(context.filesDir, name)

    /**
     * 生成守护脚本。
     * 路径用位置参数传入，避免在 Kotlin 里拼接用户可控内容造成注入；
     * shell 变量使用 \$ 转义，避免被 Kotlin 字符串模板吞掉。
     */
    private fun buildScript(statusPath: String, keeperPath: String, stopPath: String, logPath: String): String {
        val lines = listOf(
            "#!/system/bin/sh",
            "STATUS_FILE=\"$statusPath\"",
            "KEEPER_FILE=\"$keeperPath\"",
            "STOP_FILE=\"$stopPath\"",
            "LOG_FILE=\"$logPath\"",
            "PKG_NAME=\"$PKG\"",
            "SERVICE_COMPONENT=\"$SERVICE_COMPONENT\"",
            "",
            "append_log() {",
            "  echo \"\$(date '+%Y-%m-%d %H:%M:%S') \$1\" >> \"\$LOG_FILE\" 2>/dev/null",
            "}",
            "",
            "while [ ! -f \"\$STOP_FILE\" ]; do",
            "  focus=\$(dumpsys window 2>/dev/null | grep mCurrentFocus | head -n 1)",
            "  if [ -z \"\$focus\" ]; then",
            "    focus=\$(dumpsys window 2>/dev/null | grep -E 'mFocusedApp|mResumedActivity' | head -n 1)",
            "  fi",
            "  if [ -z \"\$focus\" ]; then",
            "    focus=\$(dumpsys activity activities 2>/dev/null | grep topResumedActivity | head -n 1)",
            "  fi",
            "  echo \"ts=\$(date +%s) \$focus\" > \"\$STATUS_FILE.tmp\" 2>/dev/null \\",
            "    && mv \"\$STATUS_FILE.tmp\" \"\$STATUS_FILE\" 2>/dev/null",
            "",
            "  if [ -f \"\$KEEPER_FILE\" ] && [ \"\$(cat \"\$KEEPER_FILE\" 2>/dev/null)\" = \"1\" ]; then",
            "    cur=\$(settings get secure enabled_accessibility_services 2>/dev/null)",
            "    [ \"\$cur\" = \"null\" ] && cur=\"\"",
            "    case \":\$cur:\" in",
            "      *\":\$PKG_NAME/\"* ) : ;;",
            "      *)",
            "        if [ -z \"\$cur\" ]; then",
            "          settings put secure enabled_accessibility_services \"\$SERVICE_COMPONENT\"",
            "        else",
            "          settings put secure enabled_accessibility_services \"\$cur:\$SERVICE_COMPONENT\"",
            "        fi",
            "        settings put secure accessibility_enabled 1",
            "        append_log \"re-enabled accessibility\"",
            "        ;;",
            "    esac",
            "  fi",
            "",
            "  sleep 2",
            "done",
            "append_log \"daemon stopped\""
        )
        return lines.joinToString("\n")
    }
}
