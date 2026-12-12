/*
 * Copyright (C) 2026 liyan
 *
 * tiedun 铁盾 is licensed under Mulan PSL v2.
 * You can use this software according to the terms and conditions of
 * the Mulan PSL v2.
 * You may obtain a copy of Mulan PSL v2 at:
 *          http://license.coscl.org.cn/MulanPSL2
 * THIS SOFTWARE IS PROVIDED ON AN "AS IS" BASIS, WITHOUT WARRANTIES OF ANY KIND,
 * EITHER EXPRESS OR IMPLIED, INCLUDING BUT NOT NON-INFRINGEMENT,
 * MERCHANTABILITY OR FIT FOR A PARTICULAR PURPOSE.
 * See the Mulan PSL v2 for more details.
 *
 * SPDX-License-Identifier: MulanPSL-2.0
 */

package com.lilining.lockescape

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * JNI 桥：批量命令执行引擎（C 实现见 src/main/cpp/shell_engine.c）。
 *
 * 引擎在单个进程内一次性接收整批命令并全部执行，
 * 输出硬上限 1 MiB，超时强杀；内存由 C 侧成对管理。
 */
internal object NativeEngine {

    /** 运行状态：正常完成 */
    const val ST_OK = 0
    /** 运行状态：总截止超时（子进程已强杀） */
    const val ST_TIMEOUT = 1
    /** 运行状态：shell 无法启动 */
    const val ST_SPAWN_FAIL = 2
    /** 运行状态：管道读写失败 */
    const val ST_IO_FAIL = 3

    /** 引擎输出硬上限（与 C 侧 MAX_OUTPUT 一致） */
    const val MAX_OUTPUT_BYTES = 1 shl 20

    /** 原生库是否可用；不可用时上层降级 Java 通道，功能不倒退。 */
    val available: Boolean = try {
        System.loadLibrary("tiedun_engine")
        true
    } catch (_: Throwable) {
        false
    }

    /** 单次批量执行结果。 */
    data class Run(val status: Int, val exitCode: Int, val raw: String, val truncated: Boolean)

    /**
     * 一次性灌入整批脚本并在一个进程内全部执行。
     * 返回 null 表示引擎级失败（参数非法 / 内存不足）。
     */
    fun exec(argv: List<String>, script: String, timeoutMs: Int): Run? {
        if (!available || argv.isEmpty() || script.isEmpty()) return null
        val raw = try {
            execBatch(argv.toTypedArray(), script.toByteArray(Charsets.UTF_8), timeoutMs)
        } catch (_: Throwable) {
            return null
        } ?: return null
        if (raw.size < 8) return null
        val header = ByteBuffer.wrap(raw, 0, 8).order(ByteOrder.nativeOrder())
        val status = header.int
        val exitCode = header.int
        val outBytes = raw.copyOfRange(8, raw.size)
        val truncated = outBytes.size >= MAX_OUTPUT_BYTES - 1
        return Run(status, exitCode, String(outBytes, Charsets.UTF_8), truncated)
    }

    private external fun execBatch(argv: Array<String>, script: ByteArray, timeoutMs: Int): ByteArray?
}
