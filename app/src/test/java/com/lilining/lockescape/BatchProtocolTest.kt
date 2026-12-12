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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchProtocolTest {

    @Test
    fun `build wraps commands and emits one marker per command`() {
        val batch = BatchProtocol.build(listOf("am kill x", "am force-stop x"))
        assertTrue(batch.script.contains("( am kill x ) 2>&1"))
        assertTrue(batch.script.contains("( am force-stop x ) 2>&1"))
        assertTrue(batch.script.contains("__TD_R_${batch.nonce}_0__%d"))
        assertTrue(batch.script.contains("__TD_R_${batch.nonce}_1__%d"))
        // 每条命令只打一个结束标记
        assertEquals(2, Regex("__TD_R_${Regex.escape(batch.nonce)}_").findAll(batch.script).count())
    }

    @Test
    fun `parse splits merged output into per-command results`() {
        val batch = BatchProtocol.build(listOf("a", "b", "c"))
        val raw = "out-a\n__TD_R_${batch.nonce}_0__0\n" +
            "out-b1\nout-b2\n__TD_R_${batch.nonce}_1__127\n" +
            "\n__TD_R_${batch.nonce}_2__0\n"
        val results = BatchProtocol.parse(raw, 3, batch.nonce)
        assertEquals(3, results.size)
        assertEquals("out-a", results[0].output)
        assertEquals(0, results[0].exitCode)
        assertEquals("out-b1\nout-b2", results[1].output)
        assertEquals(127, results[1].exitCode)
        assertEquals("", results[2].output)
        assertEquals(0, results[2].exitCode)
    }

    @Test
    fun `parse ignores markers forged by command output`() {
        val batch = BatchProtocol.build(listOf("a", "b"))
        // 命令输出伪造了同格式但 nonce 不同的标记，不得切分
        val raw = "safe\n__TD_R_deadbeefdeadbeef_1__0\nstill-a\n" +
            "\n__TD_R_${batch.nonce}_0__0\n" +
            "out-b\n__TD_R_${batch.nonce}_1__0\n"
        val results = BatchProtocol.parse(raw, 2, batch.nonce)
        // 命令输出自带的尾换行属于输出本身（printf 的前置换行才被标记吞掉）
        assertEquals("safe\n__TD_R_deadbeefdeadbeef_1__0\nstill-a\n", results[0].output)
        assertEquals("out-b", results[1].output)
    }

    @Test
    fun `commands never reached keep exit code -1`() {
        val batch = BatchProtocol.build(listOf("a", "b"))
        val raw = "only-first\n__TD_R_${batch.nonce}_0__0\n"
        val results = BatchProtocol.parse(raw, 2, batch.nonce)
        assertEquals(0, results[0].exitCode)
        assertEquals(-1, results[1].exitCode)
        assertFalse(results[1].exitCode == 0)
    }

    @Test
    fun `truncated flag marks results unusable as success evidence`() {
        val batch = BatchProtocol.build(listOf("a"))
        val raw = "x\n__TD_R_${batch.nonce}_0__0\n"
        val results = BatchProtocol.parse(raw, 1, batch.nonce, truncated = true)
        assertTrue(results[0].truncated)
    }

    @Test
    fun `multi-line compound command is a single unit`() {
        val batch = BatchProtocol.build(
            listOf("for p in \$(pidof x); do kill -9 \$p; done", "am force-stop x")
        )
        assertTrue(batch.script.contains("( for p in \$(pidof x); do kill -9 \$p; done ) 2>&1"))
        assertEquals(2, Regex("__TD_R_${Regex.escape(batch.nonce)}_").findAll(batch.script).count())
    }
}
