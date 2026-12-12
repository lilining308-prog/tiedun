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
    private var emergencyTask: Runnable? = null
    private val rescueOverlay by lazy { RescueOverlay(this) }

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
                if (decision.scheduleEmergency) {
                    cancelEmergency()
                    emergencyTask = Runnable { triggerEmergency() }
                    handler.postDelayed(emergencyTask!!, VolumeKeyTrigger.EMERGENCY_PRESS_MS)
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
                if (decision.cancelEmergency) {
                    cancelEmergency()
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

    private fun cancelEmergency() {
        emergencyTask?.let { handler.removeCallbacks(it) }
        emergencyTask = null
    }

    /**
     * 紧急模式（长按音量上 2 秒）：不经确认界面，直接强制停止当前锁定的应用，
     * 随后发出带“打开逃生页面”入口与操作提示的通知。
     * 只执行 force-stop（不卸载、不禁用）；受安全校验保护的包一律不动。
     */
    private fun triggerEmergency() {
        cancelEmergency()
        val target = resolveTarget()
        if (target == null) {
            runCatching { Prefs.addEscapeLog(this, "紧急模式：无有效锁定目标") }
            postEmergencyNotification(null, false, "")
            showRescueOverlay(null)
            return
        }
        val (ok, msg) = forceStopHard(target)
        if (!ok) {
            showRescueOverlay(target)
        }
        runCatching {
            Prefs.addEscapeLog(this, "紧急模式：强停 $target -> ${if (ok) "成功（$msg）" else "失败：$msg"}")
        }
        postEmergencyNotification(target, ok, msg)
        // 延迟复检：3 秒后再验尸，防目标借服务/广播复活；
        // 复活则再来一轮强杀并上救援面板，通知改写为最终判定。
        handler.postDelayed({
            runCatching {
                if (isPackageDead(target)) {
                    Prefs.addEscapeLog(this, "紧急模式：3 秒复检确认 $target 已停止")
                    postEmergencyNotification(target, true, "3 秒复检确认停止")
                } else {
                    Prefs.addEscapeLog(this, "紧急模式：3 秒复检发现 $target 复活，再次强杀")
                    val (ok2, msg2) = forceStopHard(target)
                    showRescueOverlay(target)
                    postEmergencyNotification(
                        target,
                        ok2,
                        "复检发现复活，已再次强杀（$msg2）"
                    )
                }
            }
        }, VERIFY_DELAY_MS)
    }

    /**
     * 解析处置目标：优先无障碍事件跟踪到的前台包；
     * 弹窗/悬浮层锁定（不触发 WINDOW_STATE_CHANGED）时扫描当前窗口列表，
     * 取最上层可疑包 —— 修“病毒还在前台却识别不到”。
     */
    private fun resolveTarget(): String? {
        val tracked = Prefs.currentTopPackage(this)
        if (isEligibleTarget(tracked)) return tracked
        runCatching {
            for (w in windows.sortedByDescending { it.layer }) {
                val pkg = w.root?.packageName?.toString() ?: continue
                if (isEligibleTarget(pkg)) return pkg
            }
        }
        return null
    }

    private fun isEligibleTarget(pkg: String?): Boolean {
        if (pkg.isNullOrBlank() || pkg == packageName) return false
        if (AppSafety.isDefaultWhitelistedPackage(pkg)) return false
        val policy = ProtectedTargets.from(this)
        if (pkg == policy.inputMethodPackage || AppSafety.isProtectedPackage(pkg)) return false
        return Prefs.canActOn(this, pkg)
    }

    /** 兜底：页面弹不出来时上悬浮救援面板（压在病毒悬浮层之上保住前台）。 */
    private fun showRescueOverlay(target: String?) {
        runCatching {
            rescueOverlay.show(
                target = target,
                onForceStop = { pkg -> forceStopHard(pkg).first },
                onOpenConsole = {
                    runCatching {
                        startActivity(
                            Intent(this, EscapeActivity::class.java).apply {
                                addFlags(
                                    Intent.FLAG_ACTIVITY_NEW_TASK or
                                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                                )
                            }
                        )
                    }
                },
                onClose = { rescueOverlay.dismiss() }
            )
        }
    }

    /**
     * 强停升级链：整批强停指令一次性灌入执行引擎，全部顺序执行
     * （am kill → SIGKILL 全进程扫 → am force-stop 两轮补杀）。
     * 判定不看命令返回值：停止之后立刻查看，以实际进程消失为准。
     */
    private fun forceStopHard(target: String): Pair<Boolean, String> {
        val results = runCatching {
            ShellExecutor.executeBatch(killChainBatch(target), ShellExecutor.Mode.AUTO)
        }.getOrDefault(emptyList())
        if (awaitDead(target)) return true to "强停链完成（${results.size} 条指令全部执行）"
        // 复核补刀：再灌一轮整批强停
        runCatching { ShellExecutor.executeBatch(killChainBatch(target), ShellExecutor.Mode.AUTO) }
        return if (awaitDead(target)) {
            true to "SIGKILL 强杀"
        } else {
            false to (results.lastOrNull()?.second ?: "目标仍在运行")
        }
    }

    /**
     * 停止后立刻查看：1 秒内每 250ms 验尸，进程消失即判成功。
     * 修正“成功的说失败 / 失败的说成功”——只以实际进程状态为判据。
     */
    private fun awaitDead(target: String): Boolean {
        repeat(4) {
            if (isPackageDead(target)) return true
            java.lang.Thread.sleep(250)
        }
        return isPackageDead(target)
    }

    /** 验尸：包名下已无任何进程。 */
    private fun isPackageDead(target: String): Boolean {
        val (ok, out) = runCatching {
            ShellExecutor.execute("pidof $target 2>/dev/null || true", ShellExecutor.Mode.AUTO)
        }.getOrElse { false to "?" }
        return ok && out.trim().isEmpty()
    }

    /** 紧急模式通知：处置结果 + “打开逃生页面”入口 + 页面没弹出时的兜底提示。 */
    private fun postEmergencyNotification(target: String?, ok: Boolean, msg: String) {
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(ESCAPE_CHANNEL_ID, "逃生控制台", NotificationManager.IMPORTANCE_HIGH)
            )
            val intent = Intent(this, EscapeActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
            }
            val pi = PendingIntent.getActivity(
                this, 1, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val title = "铁盾 · 紧急模式：命令成功执行"
            val body = "点击打开逃生页面。如果没有出来，长按音量上键直接强制停止。"
            val notification = Notification.Builder(this, ESCAPE_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(Notification.BigTextStyle().bigText(body))
                .setCategory(Notification.CATEGORY_ALARM)
                .setPriority(Notification.PRIORITY_HIGH)
                .setFullScreenIntent(pi, true)
                .setAutoCancel(true)
                .build()
            nm.notify(ESCAPE_NOTIFICATION_ID + 1, notification)
        }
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
        if (!started) {
            showRescueOverlay(resolveTarget())
        }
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
                .setContentText("点击打开逃生控制台。如果没有出来，长按音量上键直接强制停止。")
                .setStyle(
                    Notification.BigTextStyle()
                        .bigText("点击打开逃生控制台。如果没有出来，长按音量上键直接强制停止。")
                )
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
        runCatching { rescueOverlay.dismiss() }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "TiedunEscape"
        const val ESCAPE_CHANNEL_ID = "tiedun_escape"
        const val ESCAPE_NOTIFICATION_ID = 0x746965

        /** 紧急模式延迟复检间隔：强停后 3 秒再验尸确认。 */
        const val VERIFY_DELAY_MS = 3000L

        /**
         * 整批强停指令：一次性灌入执行引擎，全部顺序执行。
         * am kill → SIGKILL 全进程扫 → 补一轮 SIGKILL → am force-stop 两轮补杀。
         */
        internal fun killChainBatch(target: String): List<String> = listOf(
            "am kill $target 2>/dev/null",
            "for p in \$(pidof $target 2>/dev/null); do kill -9 \$p 2>/dev/null; done",
            "sleep 1",
            "for p in \$(pidof $target 2>/dev/null); do kill -9 \$p 2>/dev/null; done",
            "am force-stop $target 2>/dev/null",
            "sleep 1",
            "am force-stop $target 2>/dev/null",
            "for p in \$(pidof $target 2>/dev/null); do kill -9 \$p 2>/dev/null; done"
        )

        /** 暴力强杀链（合并文本形态，测试与日志用）。 */
        internal fun killChainCommand(target: String): String =
            killChainBatch(target).joinToString("; ")
    }
}
