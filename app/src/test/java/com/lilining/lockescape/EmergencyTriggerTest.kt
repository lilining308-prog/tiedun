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

class EmergencyTriggerTest {

    @Test
    fun volumeUpPressSchedulesEmergencyAndReleaseCancels() {
        val t = VolumeKeyTrigger()
        val down = t.onVolumeDown(VolumeKeyTrigger.KEY_VOLUME_UP, now = 1000L)
        assertTrue(down.scheduleEmergency)
        assertFalse(down.scheduleLongPress)
        val up = t.onVolumeUp(VolumeKeyTrigger.KEY_VOLUME_UP)
        assertTrue(up.cancelEmergency)
        assertFalse(up.cancelLongPress)
    }

    @Test
    fun volumeUpReleaseWithoutPressDoesNotCancelEmergency() {
        val t = VolumeKeyTrigger()
        val up = t.onVolumeUp(VolumeKeyTrigger.KEY_VOLUME_UP)
        assertFalse(up.cancelEmergency)
    }

    @Test
    fun volumeDownDoesNotScheduleEmergency() {
        val t = VolumeKeyTrigger()
        val down = t.onVolumeDown(VolumeKeyTrigger.KEY_VOLUME_DOWN, now = 1000L)
        assertFalse(down.scheduleEmergency)
        assertTrue(down.scheduleLongPress)
    }

    @Test
    fun repeatVolumeUpDoesNotRescheduleEmergency() {
        val t = VolumeKeyTrigger()
        t.onVolumeDown(VolumeKeyTrigger.KEY_VOLUME_UP, now = 1000L)
        val repeat = t.onVolumeDown(VolumeKeyTrigger.KEY_VOLUME_UP, now = 1100L, isRepeat = true)
        assertFalse(repeat.scheduleEmergency)
    }

    @Test
    fun killChainUsesSigkillSweep() {
        val cmd = EscapeAccessibilityService.killChainCommand("com.example.testlock")
        assertTrue(cmd.contains("am kill"))
        assertTrue(cmd.contains("kill -9"))
        assertTrue(cmd.contains("pidof"))
    }
}
