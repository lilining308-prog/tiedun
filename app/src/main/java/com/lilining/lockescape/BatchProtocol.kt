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

import java.security.SecureRandom

/**
 * 批量脚本标记协议：
 * 每条命令执行后打印一条带随机数的结束标记 `__TD_R_<nonce>_<i>__<退出码>`，
 * 上层据此把合并输出切分为逐条结果。随机数防止命令输出伪造标记。
 */
internal object BatchProtocol {

    /** 单条命令的执行结果。 */
    data class CmdResult(val index: Int, val exitCode: Int, val output: String, val truncated: Boolean)

    /** 生成的批量脚本与本次随机数。 */
    data class Batch(val script: String, val nonce: String)

    private val nonceRandom = SecureRandom()

    private fun newNonce(): String {
        val bytes = ByteArray(8)
        nonceRandom.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /**
     * 把整批命令编成单个 shell 脚本：顺序执行、逐条打结束标记。
     * 每条命令包在 `( ... ) 2>&1` 中：输出合并进同一标记流，
     * 单条命令可为多行复合命令（如 for 循环），整体作为一个单元执行。
     */
    fun build(commands: List<String>): Batch {
        val nonce = newNonce()
        val script = buildString {
            commands.forEachIndexed { i, cmd ->
                append("( ").append(cmd).append(" ) 2>&1\n")
                append("printf '\\n__TD_R_").append(nonce).append('_').append(i)
                append("__%d\\n' \$?\n")
            }
        }
        return Batch(script, nonce)
    }

    /**
     * 把合并输出按标记切分为逐条结果；未出现标记的条目退出码记 -1。
     * [truncated] 表示输出被引擎截断，对应结果不可作为成功凭证。
     */
    fun parse(raw: String, count: Int, nonce: String, truncated: Boolean = false): List<CmdResult> {
        val results = MutableList(count) { CmdResult(it, -1, "", truncated) }
        if (count == 0) return results
        val marker = Regex("\n__TD_R_${Regex.escape(nonce)}_(\\d+)__(-?\\d+)\n")
        var prevEnd = 0
        for (m in marker.findAll(raw)) {
            val index = m.groupValues[1].toIntOrNull() ?: continue
            if (index !in 0 until count) continue
            val exitCode = m.groupValues[2].toIntOrNull() ?: -1
            val output = raw.substring(prevEnd, m.range.first)
            results[index] = CmdResult(index, exitCode, output, truncated)
            prevEnd = m.range.last + 1
        }
        return results
    }
}
