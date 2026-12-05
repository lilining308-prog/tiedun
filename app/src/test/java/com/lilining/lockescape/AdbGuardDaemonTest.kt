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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbGuardDaemonTest {

    @Test
    fun scriptsCheckOwnServiceAndReappendWhenMissing() {
        val loop = AdbGuardDaemon.loopScript()
        assertTrue(loop.contains("settings get secure enabled_accessibility_services"))
        assertTrue(loop.contains(AdbGuardDaemon.SERVICE_COMPONENT))
        assertTrue(loop.contains("settings put secure accessibility_enabled 1"))
        assertTrue(loop.contains("sleep 2"))
        // 循环体嵌入单引号 sh -c，自身不得含单引号
        assertFalse(loop.contains("'"))
        // mksh 不允许 do 后直接跟分号（回归：曾导致脚本执行到 while 处中断）
        assertFalse(loop.contains("do;"))
        // 启动命令必须把循环脱管为孤儿进程（setsid + &），与调用方/Shizuku 客户端生死解耦
        val start = AdbGuardDaemon.startCommand()
        assertTrue(start.contains("setsid"))
        assertTrue(start.trim().endsWith("&"))
        // 心跳探测用于孤儿循环存活判定
        assertTrue(AdbGuardDaemon.probeCommand().contains("TD_RUN"))
    }

    @Test
    fun scriptsNeverTouchOtherPackagesOrUninstall() {
        val all = AdbGuardDaemon.loopScript() +
            AdbGuardDaemon.startCommand() + AdbGuardDaemon.probeCommand()
        // 只允许 settings put/accessibility_enabled 两类写操作，绝不 pm uninstall / pm disable 其它应用
        assertFalse(all.contains("pm uninstall"))
        assertFalse(all.contains("pm disable"))
        assertFalse(all.contains("force-stop"))
    }
}
