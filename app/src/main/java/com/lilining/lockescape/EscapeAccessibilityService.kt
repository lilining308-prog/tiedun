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

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 无障碍服务：
 * 1. onKeyEvent 监听物理按键（长按音量下键强制弹出逃生界面，连按4次为备用触发）
 * 2. onAccessibilityEvent 记录当前顶层包名
 */
class EscapeAccessibilityService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private val volumeKeyTrigger = VolumeKeyTrigger()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var shieldRepository: ShieldRepository
    private var longPressTask: Runnable? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        shieldRepository = ShieldRepository(this)
        // 启动前台保活服务
        startForegroundService(Intent(this, DaemonService::class.java))
        // MIUI/HyperOS 默认静默拦截后台弹出 Activity（appops 10021），
        // 有 root/Shizuku 通道时自动放开，保证锁机时触发的控制台能真正弹出。
        serviceScope.launch {
            val result = runCatching {
                ShellExecutor.execute(
                    "appops set $packageName 10021 allow",
                    Prefs.executionMode(this@EscapeAccessibilityService)
                )
            }
            Log.i(TAG, "appops 10021 grant: ${result.getOrNull() ?: result.exceptionOrNull()?.message}")
        }
    }

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        event ?: return false
        // 只处理音量键事件
        val isVolumeKey = event.keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
                event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
        if (!isVolumeKey) return false
        Log.i(
            TAG,
            "volume key: code=${event.keyCode} action=${event.action} repeat=${event.repeatCount} eventTime=${event.eventTime}"
        )

        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                volumeKeyTrigger.configure(Prefs.triggerCount(this), Prefs.triggerWindowMs(this))
                val decision = volumeKeyTrigger.onVolumeDown(
                    event.keyCode,
                    event.eventTime,
                    isRepeat = event.repeatCount > 0
                )
                if (decision.scheduleLongPress) {
                    cancelLongPress()
                    longPressTask = Runnable { triggerEscape() }
                    handler.postDelayed(longPressTask!!, Prefs.longPressMs(this))
                }
                if (decision.triggerEscape) {
                    triggerEscape()
                }
            }
            KeyEvent.ACTION_UP -> {
                val decision = volumeKeyTrigger.onVolumeUp(event.keyCode)
                if (decision.cancelLongPress) {
                    cancelLongPress()
                }
            }
        }
        // 只观察按键；普通调音量仍交给系统处理。
        return false
    }

    private fun cancelLongPress() {
        longPressTask?.let { handler.removeCallbacks(it) }
        longPressTask = null
    }

    private fun triggerEscape() {
        cancelLongPress()
        volumeKeyTrigger.resetAfterTrigger()
        Log.i(TAG, "triggerEscape: volume trigger fired, launching EscapeActivity")
        runCatching { Prefs.addEscapeLog(this, "音量触发：弹出逃生控制台") }
        // 息屏/打盹时先把屏幕点亮，否则控制台弹了也是黑屏
        runCatching {
            val pm = getSystemService(PowerManager::class.java)
            @Suppress("DEPRECATION")
            val wl = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                    PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    PowerManager.ON_AFTER_RELEASE,
                "tiedun:escape"
            )
            wl.acquire(10_000L)
        }
        val intent = Intent(this, EscapeActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        // 双通道弹出：直接 startActivity + 全屏意图通知兜底。
        // MIUI 后台弹出拦截 / 息屏 / 锁屏覆盖等场景下，全屏意图由系统强制拉起控制台。
        val started = runCatching {
            startActivity(intent)
            true
        }.getOrElse { e ->
            Log.e(TAG, "startActivity failed: ${e.message}")
            false
        }
        Log.i(TAG, "triggerEscape: startActivity=$started, posting full-screen notification fallback")
        postEscapeFullScreenNotification(intent)
    }

    private fun postEscapeFullScreenNotification(intent: Intent) {
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(
                    ESCAPE_CHANNEL_ID,
                    "逃生控制台",
                    NotificationManager.IMPORTANCE_HIGH
                )
            )
            val pi = PendingIntent.getActivity(
                this, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = Notification.Builder(this, ESCAPE_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle("铁盾：逃生触发")
                .setContentText("点击打开逃生控制台")
                .setCategory(Notification.CATEGORY_ALARM)
                .setPriority(Notification.PRIORITY_HIGH)
                .setFullScreenIntent(pi, true)
                .setAutoCancel(true)
                .build()
            nm.notify(ESCAPE_NOTIFICATION_ID, notification)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString()
            if (!pkg.isNullOrBlank()) {
                // The rescue console temporarily covers the suspect app. Keep the target
                // until it expires; other windows revoke it to prevent stale targeting.
                if (pkg == packageName) return
                val policy = ProtectedTargets.from(this)
                val whitelist = Prefs.userWhitelist(this)
                // Returning to a launcher means the user left the suspect app — revoke.
                if (AppSafety.isDefaultWhitelistedPackage(pkg)) {
                    Prefs.clearCurrentTopPackage(this)
                    return
                }
                // Keyboard / volume dialog / other system UI must not become a new target,
                // but they must not wipe a still-valid rescue target either — otherwise
                // the volume-key trigger itself erases the package the user just captured.
                if (pkg == policy.inputMethodPackage || AppSafety.isProtectedPackage(pkg)) {
                    return
                }
                if (!policy.canActOn(pkg, whitelist)) {
                    Prefs.clearCurrentTopPackage(this)
                    return
                }
                Prefs.saveCurrentTopPackage(this, pkg)
                if (::shieldRepository.isInitialized) {
                    serviceScope.launch {
                        if (shieldRepository.isBlacklisted(pkg)) {
                            val label = runCatching {
                                packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
                            }.getOrDefault(pkg)
                            shieldRepository.addEvent(pkg, label, "accessibility", "warning", "blacklist-hit")
                            launchShieldWarning(pkg)
                        }
                    }
                }
            }
        }
    }

    private fun launchShieldWarning(pkg: String) {
        val intent = Intent(this, EscapeActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra("shield_target_package", pkg)
        }
        startActivity(intent)
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        cancelLongPress()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "TiedunEscape"
        const val ESCAPE_CHANNEL_ID = "tiedun_escape"
        const val ESCAPE_NOTIFICATION_ID = 0x746965
    }
}
