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

import android.content.pm.PackageManager
import android.content.Context
import rikka.shizuku.Shizuku
import java.io.DataOutputStream
import java.io.IOException
import java.util.concurrent.FutureTask
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * 逃生命令执行器：
 * 优先走 Shizuku 通道（免 root），否则降级 su（root）。
 * 基础版提供 强停 / 停用 / 卸载 三个动作。
 */
object ShellExecutor {

    enum class Mode {
        AUTO,
        ROOT
    }

    fun forceStop(ctx: Context, pkg: String, mode: Mode = Mode.AUTO): Pair<Boolean, String> =
        buildForceStopCommand(pkg, ProtectedTargets.from(ctx))?.let { run(it, mode) } ?: invalidPackage(pkg)

    fun disable(ctx: Context, pkg: String, mode: Mode = Mode.AUTO): Pair<Boolean, String> =
        buildDisableCommand(pkg, ProtectedTargets.from(ctx))?.let { run(it, mode) } ?: unsafePackage(pkg)

    fun uninstall(ctx: Context, pkg: String, mode: Mode = Mode.AUTO): Pair<Boolean, String> =
        buildUninstallCommand(pkg, ProtectedTargets.from(ctx))?.let { run(it, mode) } ?: unsafePackage(pkg)

    /** 通用 shell 命令执行（root/Shizuku 自动选择通道），用于 appops 等系统配置。 */
    fun execute(cmd: String, mode: Mode = Mode.AUTO): Pair<Boolean, String> = run(cmd, mode)

    internal fun forceStopForTest(pkg: String, policy: ProtectedTargets? = null): Pair<Boolean, String> =
        buildForceStopCommand(pkg, policy)?.let { true to it } ?: invalidPackage(pkg)

    internal fun disableForTest(pkg: String, policy: ProtectedTargets? = null): Pair<Boolean, String> =
        buildDisableCommand(pkg, policy)?.let { true to it } ?: unsafePackage(pkg)

    internal fun uninstallForTest(pkg: String, policy: ProtectedTargets? = null): Pair<Boolean, String> =
        buildUninstallCommand(pkg, policy)?.let { true to it } ?: unsafePackage(pkg)

    internal fun forceStopCommandForTest(pkg: String): String? = buildForceStopCommand(pkg)

    internal fun disableCommandForTest(pkg: String): String? = buildDisableCommand(pkg)

    internal fun uninstallCommandForTest(pkg: String): String? = buildUninstallCommand(pkg)

    private fun buildForceStopCommand(pkg: String, policy: ProtectedTargets? = null): String? =
        normalizePackage(pkg)?.takeUnless { isCriticalPackage(it) || policy?.canActOn(it, emptySet()) == false }
            ?.let { "am force-stop $it" }

    private fun buildDisableCommand(pkg: String, policy: ProtectedTargets? = null): String? =
        normalizePackage(pkg)?.takeUnless { isCriticalPackage(it) || policy?.canActOn(it, emptySet()) == false }
            ?.let { "pm disable-user --user 0 $it" }

    private fun buildUninstallCommand(pkg: String, policy: ProtectedTargets? = null): String? =
        normalizePackage(pkg)?.takeUnless { isCriticalPackage(it) || policy?.canActOn(it, emptySet()) == false }
            ?.let { "pm uninstall --user 0 $it" }

    private fun normalizePackage(pkg: String): String? =
        pkg.takeIf { AppSafety.isValidPackageName(it) }

    private fun invalidPackage(pkg: String): Pair<Boolean, String> =
        false to "包名不合法，已拒绝执行：$pkg"

    private fun isCriticalPackage(pkg: String): Boolean =
        pkg == "com.lilining.lockescape" || AppSafety.isProtectedPackage(pkg) ||
            AppSafety.isDefaultWhitelistedPackage(pkg)

    private fun unsafePackage(pkg: String): Pair<Boolean, String> =
        if (isCriticalPackage(pkg.trim()))
            false to "系统关键应用或默认桌面已受保护：$pkg"
        else invalidPackage(pkg)

    /** 单条命令：统一走批量执行引擎（C 原生层，单进程一次性灌入）。 */
    private fun run(cmd: String, mode: Mode): Pair<Boolean, String> =
        executeBatch(listOf(cmd), mode).first()

    /**
     * 批量执行：整批命令一次性灌入执行引擎，全部顺序执行后逐条给出结果。
     * 通道选择与单条一致：AUTO 优先 Shizuku（单进程批量），否则 root 批量；
     * 引擎不可用时降级旧 Java 通道逐条执行，功能不倒退。
     */
    fun executeBatch(cmds: List<String>, mode: Mode = Mode.AUTO): List<Pair<Boolean, String>> {
        if (cmds.isEmpty()) return emptyList()
        return try {
            val shizukuUsable = mode == Mode.AUTO && Shizuku.pingBinder() &&
                (Shizuku.isPreV11() || Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED)
            val results = (if (shizukuUsable) runBatchViaShizuku(cmds) else null)
                ?: runBatchViaNative(cmds)
                ?: cmds.map { legacyRun(it, mode) }
            results
        } catch (e: Exception) {
            cmds.map { false to (e.message ?: e.javaClass.simpleName) }
        }
    }

    /** 引擎批量（root）：su 通道逐候选试启，单进程灌入整批脚本。 */
    private fun runBatchViaNative(cmds: List<String>): List<Pair<Boolean, String>>? {
        if (!NativeEngine.available) return null
        val batch = BatchProtocol.build(cmds)
        val timeout = batchTimeoutMs(cmds.size)
        var spawned = false
        for (argv in ENGINE_ARGV) {
            val run = NativeEngine.exec(argv, batch.script, timeout.toInt()) ?: continue
            when (run.status) {
                NativeEngine.ST_OK -> {
                    spawned = true
                    val parsed = BatchProtocol.parse(run.raw, cmds.size, batch.nonce, run.truncated)
                    return cmds.indices.map { verdict(cmds[it], parsed[it]) }
                }
                NativeEngine.ST_TIMEOUT ->
                    return cmds.map { false to "命令超时，请检查 root/Shizuku 授权或重试" }
                NativeEngine.ST_IO_FAIL ->
                    return cmds.map { false to "命令输出读取失败，无法确认执行结果" }
                else -> Unit // 该候选起不来，换下一个
            }
        }
        return if (spawned) cmds.map { false to "命令执行中断，结果未知" } else null
    }

    /** 引擎批量（Shizuku）：单个 sh 进程灌入整批脚本，标记切分逐条结果。 */
    private fun runBatchViaShizuku(cmds: List<String>): List<Pair<Boolean, String>>? {
        val batch = BatchProtocol.build(cmds)
        val timeout = batchTimeoutMs(cmds.size)
        return try {
            val method = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java, Array<String>::class.java, String::class.java
            )
            method.isAccessible = true
            val process = method.invoke(null, arrayOf("sh"), null, null) as Process
            Thread {
                try {
                    process.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(batch.script) }
                } catch (_: Exception) {
                    // 灌入失败：读端会以 EOF 收尾，结果按未执行处理
                }
            }.apply { isDaemon = true; start() }
            val raw = readProcessRaw(process, timeout) ?: return null
            val parsed = BatchProtocol.parse(raw.first, cmds.size, batch.nonce, raw.second)
            cmds.indices.map { verdict(cmds[it], parsed[it]) }
        } catch (_: Exception) {
            null
        }
    }

    /** 读满单进程输出（stdout；stderr 已在脚本内 2>&1 合并）；超时强杀返回 null。 */
    private fun readProcessRaw(process: Process, timeoutMs: Long): Pair<String, Boolean>? {
        val out = StringBuilder()
        val truncated = java.util.concurrent.atomic.AtomicBoolean(false)
        val reader = Thread {
            try {
                process.inputStream.bufferedReader(Charsets.UTF_8).use { r ->
                    val buf = CharArray(2048)
                    while (true) {
                        val n = r.read(buf)
                        if (n < 0) break
                        if (out.length < MAX_OUTPUT_CHARS * 4) {
                            val saved = minOf(n, MAX_OUTPUT_CHARS * 4 - out.length)
                            out.append(buf, 0, saved)
                            if (saved < n) truncated.set(true)
                        } else {
                            truncated.set(true)
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }.apply { isDaemon = true; start() }
        val done = java.util.concurrent.FutureTask { process.waitFor() }
        Thread(done, "escape-batch-wait").apply { isDaemon = true; start() }
        return try {
            done.get(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            reader.join(OUTPUT_DRAIN_TIMEOUT_MS)
            out.toString() to truncated.get()
        } catch (_: Exception) {
            runCatching { process.destroyForcibly() }
            null
        }
    }

    /** 批量结果逐条判定：回执制（pm uninstall 等仍以包管理器成功回执为准）。 */
    private fun verdict(cmd: String, r: BatchProtocol.CmdResult): Pair<Boolean, String> {
        val message = r.output.trim()
        val confirmed = r.exitCode != -1 && isCommandSuccessful(r.exitCode, message, cmd)
        val success = confirmed && !r.truncated
        return success to when {
            r.truncated -> "命令输出被截断，无法确认执行结果：${message.take(256)}"
            r.exitCode == -1 -> "命令未执行到，无法确认执行结果"
            message.isBlank() && r.exitCode != 0 -> "命令退出码 ${r.exitCode}"
            !confirmed && cmd.startsWith("pm ") ->
                "无法确认包管理命令结果，请检查应用状态：${message.ifBlank { "没有输出" }}"
            message.isBlank() -> "命令已完成"
            else -> message
        }
    }

    private fun batchTimeoutMs(count: Int): Long =
        (COMMAND_TIMEOUT_MS + count * 5_000L).coerceAtMost(60_000L)

    /** 旧 Java 通道（引擎不可用时的兜底，逐条执行）。 */
    private fun legacyRun(cmd: String, mode: Mode): Pair<Boolean, String> {
        return try {
            val available = mode == Mode.AUTO && Shizuku.pingBinder()
            val authorized = available && (Shizuku.isPreV11() ||
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED)
            runInternal(cmd, mode, available, authorized, ::runViaShizuku, ::runViaSu)
        } catch (e: Exception) {
            Pair(false, e.message ?: e.javaClass.simpleName)
        }
    }

    internal fun runForTest(
        command: String,
        mode: Mode,
        shizukuAvailable: Boolean,
        shizukuAuthorized: Boolean = true,
        runShizuku: (String) -> Pair<Boolean, String>,
        runSu: (String) -> Pair<Boolean, String>
    ): Pair<Boolean, String> = runInternal(command, mode, shizukuAvailable, shizukuAuthorized, runShizuku, runSu)

    internal fun runSuForTest(
        command: String,
        exec: (Array<String>) -> Pair<Boolean, String>
    ): Pair<Boolean, String> = runSuCommand(command, exec)

    private fun runInternal(
        cmd: String,
        mode: Mode,
        shizukuAvailable: Boolean,
        shizukuAuthorized: Boolean,
        runShizuku: (String) -> Pair<Boolean, String>,
        runSu: (String) -> Pair<Boolean, String>
    ): Pair<Boolean, String> {
        return when (mode) {
            Mode.ROOT -> runSu(cmd)
            Mode.AUTO -> if (shizukuAvailable && shizukuAuthorized) runShizuku(cmd) else runSu(cmd)
        }
    }

    private fun runViaShizuku(cmd: String): Pair<Boolean, String> {
        return runShizukuProcess(
            create = {
                // Shizuku 13.x 将 newProcess 设为私有，这里反射调用（返回 Process 子类）
                val method = Shizuku::class.java.getDeclaredMethod(
                    "newProcess",
                    Array<String>::class.java, Array<String>::class.java, String::class.java
                )
                method.isAccessible = true
                method.invoke(null, arrayOf("sh", "-c", cmd), null, null) as Process
            },
            await = { process -> waitForProcess(process, command = cmd) },
            fallback = { runViaSu(cmd) }
        )
    }

    internal fun runShizukuProcessForTest(
        create: () -> Process,
        await: (Process) -> Pair<Boolean, String>,
        fallback: () -> Pair<Boolean, String>
    ): Pair<Boolean, String> = runShizukuProcess(create, await, fallback)

    private fun runShizukuProcess(
        create: () -> Process,
        await: (Process) -> Pair<Boolean, String>,
        fallback: () -> Pair<Boolean, String>
    ): Pair<Boolean, String> {
        val process = try {
            create()
        } catch (e: Exception) {
            return fallback()
        }
        return try {
            await(process)
        } catch (e: Exception) {
            false to "Shizuku 命令结果未知，未通过 root 重复执行：${e.message ?: e.javaClass.simpleName}"
        }
    }

    private fun runViaSu(cmd: String): Pair<Boolean, String> {
        val suCandidates = listOf("su", "/system/xbin/su", "/system/bin/su", "/sbin/su", "/vendor/bin/su")
        val failures = mutableListOf<String>()
        for (suPath in suCandidates) {
            try {
                return runSuCommand(suPath, cmd) { args ->
                    val process = Runtime.getRuntime().exec(args)
                    waitForProcess(process, command = cmd)
                }
            } catch (e: IOException) {
                failures += "$suPath: ${e.message ?: e.javaClass.simpleName}"
            }
        }
        return false to "root 不可用（su 不可用）${failures.joinToString("；") { "[$it]" }}"
    }

    private fun runSuCommand(
        suPath: String,
        cmd: String,
        exec: (Array<String>) -> Pair<Boolean, String>
    ): Pair<Boolean, String> {
        val primary = exec(arrayOf(suPath, "-c", cmd))
        if (primary.first || !primary.second.trim().matches(
                Regex("(?i)^su: invalid uid/gid ['\"]?-c['\"]?$"))) {
            return primary
        }
        return exec(arrayOf(suPath, "0", "sh", "-c", cmd))
    }

    private fun runSuCommand(
        cmd: String,
        exec: (Array<String>) -> Pair<Boolean, String>
    ): Pair<Boolean, String> = runSuCommand("su", cmd, exec)

    internal fun waitForProcess(
        process: Process,
        timeoutMs: Long = COMMAND_TIMEOUT_MS,
        command: String = ""
    ): Pair<Boolean, String> {
        val output = StringBuilder()
        val error = StringBuilder()
        val truncated = java.util.concurrent.atomic.AtomicBoolean(false)
        val readFailure = java.util.concurrent.atomic.AtomicBoolean(false)
        fun drain(stream: java.io.InputStream, destination: StringBuilder): Thread = Thread {
            try {
                stream.bufferedReader().use { reader ->
                    val buffer = CharArray(1024)
                    while (true) {
                        val count = reader.read(buffer)
                        if (count < 0) break
                        if (destination.length < MAX_OUTPUT_CHARS) {
                            val saved = minOf(count, MAX_OUTPUT_CHARS - destination.length)
                            destination.append(buffer, 0, saved)
                            if (saved < count) truncated.set(true)
                        } else {
                            truncated.set(true)
                        }
                    }
                }
            } catch (_: IOException) {
                // Destroying a timed-out process can close its streams.
                readFailure.set(true)
            }
        }.apply { isDaemon = true; start() }

        val stdout = drain(process.inputStream, output)
        val stderr = drain(process.errorStream, error)
        // ShizukuRemoteProcess does not override Process.waitFor(timeout, unit).
        // The JDK default polls exitValue(), which its remote process rejects while running.
        val completion = FutureTask { process.waitFor() }
        Thread(completion, "escape-process-wait").apply { isDaemon = true; start() }
        try {
            val exit = try {
                completion.get(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                try {
                    process.destroyForcibly()
                } catch (_: Exception) {
                    // The remote process may already have exited or disconnected.
                } finally {
                    completion.cancel(true)
                }
                return false to "命令超时，请检查 root/Shizuku 授权或重试"
            } catch (e: ExecutionException) {
                try {
                    process.destroyForcibly()
                } catch (_: Exception) { }
                return false to "命令执行中断，结果未知：${e.cause?.message ?: e.message}"
            }
            stdout.join(OUTPUT_DRAIN_TIMEOUT_MS)
            stderr.join(OUTPUT_DRAIN_TIMEOUT_MS)
            if (stdout.isAlive || stderr.isAlive) {
                return false to "命令输出读取超时，无法确认执行结果"
            }
            val standardOutput = output.toString().trim()
            val standardError = error.toString().trim()
            val message = listOf(standardOutput, standardError).filter { it.isNotEmpty() }.joinToString("\n")
            val confirmed = isCommandSuccessful(exit, standardOutput, command)
            val success = confirmed && isCommandSuccessful(exit, standardError) &&
                !truncated.get() && !readFailure.get()
            return success to when {
                readFailure.get() -> "命令输出读取失败，无法确认执行结果"
                truncated.get() -> "命令输出被截断，无法确认执行结果：${message.take(256)}"
                message.isBlank() && exit != 0 -> "命令退出码 $exit"
                !confirmed && command.startsWith("pm ") -> "无法确认包管理命令结果，请检查应用状态：${message.ifBlank { "没有输出" }}"
                message.isBlank() -> "命令已完成"
                else -> message
            }
        } finally {
            // A remote process can close these itself; cleanup must not mask its actual result.
            try { process.inputStream.close() } catch (_: IOException) { }
            try { process.errorStream.close() } catch (_: IOException) { }
            try { process.outputStream.close() } catch (_: IOException) { }
        }
    }

    internal fun isCommandSuccessful(exit: Int, message: String, command: String = ""): Boolean {
        if (exit != 0) return false
        val confirmed = when {
            command.startsWith("pm uninstall ") -> message.trim() == "Success"
            command.startsWith("pm disable-user --user 0 ") -> {
                val pkg = command.substringAfterLast(' ')
                message.trim() == "Package $pkg new state: disabled-user"
            }
            else -> true
        }
        return confirmed && message.lineSequence().none { line ->
            val text = line.trimStart()
            text.startsWith("Failure", ignoreCase = true) ||
                text.startsWith("Error:", ignoreCase = true) ||
                text.startsWith("Security exception:", ignoreCase = true)
        }
    }

    /**
     * 预留：检测是否有可用的 root 通道
     */
    fun isAnyChannelAvailable(): Boolean {
        if (Shizuku.pingBinder() && (Shizuku.isPreV11() ||
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED)) return true
        for (suPath in SU_CANDIDATES) {
            try {
                val p = Runtime.getRuntime().exec(suPath)
                DataOutputStream(p.outputStream).use { it.writeBytes("exit\n"); it.flush() }
                if (waitForProcess(p).first) return true
            } catch (_: Exception) {
                // try next su path
            }
        }
        return false
    }

    private val SU_CANDIDATES = listOf("su", "/system/xbin/su", "/system/bin/su", "/sbin/su", "/vendor/bin/su")

    /** 引擎 shell 启动向量候选（root 批量通道）：su 成功后整批脚本经 stdin 灌入。 */
    private val ENGINE_ARGV: List<List<String>> = listOf(
        listOf("su", "-c", "sh"),
        listOf("su", "0", "sh"),
        listOf("/system/xbin/su", "-c", "sh"),
        listOf("/system/bin/su", "-c", "sh"),
        listOf("/sbin/su", "-c", "sh"),
        listOf("/vendor/bin/su", "-c", "sh")
    )

    private const val COMMAND_TIMEOUT_MS = 10_000L
    private const val OUTPUT_DRAIN_TIMEOUT_MS = 3_000L
    private const val MAX_OUTPUT_CHARS = 4096
}
