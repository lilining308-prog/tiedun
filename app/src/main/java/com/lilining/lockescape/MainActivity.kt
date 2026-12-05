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

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.lilining.lockescape.databinding.ActivityMainBinding
import rikka.shizuku.Shizuku

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    private val shizukuPermissionListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
        if (grantResult == PackageManager.PERMISSION_GRANTED) {
            toast("Shizuku 权限已授予")
        } else {
            toast("Shizuku 权限被拒绝")
        }
        refreshStatus()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnEnableAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        binding.btnShizuku.setOnClickListener { requestShizukuPermission() }
        binding.btnBatteryOptimization.setOnClickListener { requestIgnoreBatteryOptimizations() }
        binding.btnTestEscape.setOnClickListener {
            startActivity(Intent(this, EscapeActivity::class.java))
        }
        binding.btnRootEscape.setOnClickListener {
            startActivity(Intent(this, RootLauncherActivity::class.java))
        }
        binding.btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        binding.btnBlacklist.setOnClickListener {
            startActivity(Intent(this, BlacklistActivity::class.java))
        }

        binding.switchRootKeeper.isChecked = Prefs.rootKeeperEnabled(this)
        binding.switchRootKeeper.setOnCheckedChangeListener { _, checked ->
            Prefs.saveRootKeeperEnabled(this, checked)
            RootMonitorDaemon.setKeeperEnabled(this, checked)
            if (checked) {
                val started = RootMonitorDaemon.start(this)
                Prefs.saveRootDaemonEnabled(this, started)
                if (started) {
                    Prefs.addEscapeLog(this, "开启 Root 无障碍锁定")
                    toast("Root 无障碍锁定已开启")
                } else {
                    toast("无法启动 root 守护，请检查 su 授权")
                    binding.switchRootKeeper.isChecked = false
                    Prefs.saveRootKeeperEnabled(this, false)
                    RootMonitorDaemon.setKeeperEnabled(this, false)
                }
            } else {
                RootMonitorDaemon.setKeeperEnabled(this, false)
                Prefs.addEscapeLog(this, "关闭 Root 无障碍锁定")
                toast("已关闭无障碍锁定，可正常在系统设置中关闭服务")
            }
            refreshStatus()
        }

        binding.btnRootDaemon.setOnClickListener {
            if (RootMonitorDaemon.isRunning()) {
                RootMonitorDaemon.stop(this)
                Prefs.saveRootDaemonEnabled(this, false)
                Prefs.addEscapeLog(this, "停止 Root 守护监听")
                toast("Root 守护已停止")
            } else {
                val result = RootChannel.startMonitor(this)
                Prefs.saveRootDaemonEnabled(this, result.available)
                toast(result.message)
            }
            refreshStatus()
        }

        binding.btnAdbLock.setOnClickListener {
            val locked = AdbAccessibilityLock.isLocked()
            val r = if (locked) AdbAccessibilityLock.unlock() else AdbAccessibilityLock.lock()
            Prefs.addEscapeLog(this, if (locked) "ADB 无障碍解锁：${r.message}" else "ADB 无障碍锁定：${r.message}")
            toast(r.message)
            if (!r.ok && !AdbAccessibilityLock.isShizukuReady()) {
                // 通道全断的最大原因：Shizuku 未授权。直接弹授权框，用户点一次“允许”即通。
                requestShizukuPermission()
            }
            refreshStatus()
        }

        binding.btnAdbCommand.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("ADB 手动锁定命令")
                .setMessage(AdbAccessibilityLock.manualLockCommand)
                .setPositiveButton("知道了", null)
                .show()
        }

        if (BuildConfig.ADB_GUARD) {
            binding.cardAdbGuard.visibility = android.view.View.VISIBLE
            binding.btnAdbGuard.setOnClickListener {
                if (AdbGuardDaemon.isRunning(this)) {
                    AdbGuardDaemon.stop(this)
                    Prefs.saveAdbGuardEnabled(this, false)
                    Prefs.saveAdbGuardRunning(this, false)
                    Prefs.addEscapeLog(this, "停止 ADB 无障碍守护")
                    toast("ADB 守护已停止")
                } else {
                    val started = AdbGuardDaemon.start(this)
                    Prefs.saveAdbGuardEnabled(this, started)
                    Prefs.saveAdbGuardRunning(this, started)
                    if (started) {
                        Prefs.addEscapeLog(this, "启动 ADB 无障碍守护（${AdbGuardDaemon.channelLabel()}）")
                        toast("ADB 守护已启动，每 2 秒自动锁定无障碍")
                    } else {
                        toast("无法启动 ADB 守护：Shizuku 未授权，已为你弹出授权框")
                        requestShizukuPermission()
                    }
                }
                refreshStatus()
            }
        }

        requestNotificationPermissionIfNeeded()

        // 若用户此前开启过锁定，进程重建后自动拉起守护
        if (Prefs.rootKeeperEnabled(this) || Prefs.rootDaemonEnabled(this)) {
            RootMonitorDaemon.setKeeperEnabled(this, Prefs.rootKeeperEnabled(this))
            RootMonitorDaemon.start(this)
        }
        if (BuildConfig.ADB_GUARD && Prefs.adbGuardEnabled(this)) {
            AdbGuardDaemon.start(this)
            Prefs.saveAdbGuardRunning(this, true)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    override fun onStart() {
        super.onStart()
        runCatching { Shizuku.addRequestPermissionResultListener(shizukuPermissionListener) }
    }

    override fun onStop() {
        super.onStop()
        runCatching { Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener) }
    }

    private fun refreshStatus() {
        binding.tvAccessibilityStatus.text =
            if (isAccessibilityEnabled()) "无障碍服务：已开启" else "无障碍服务：未开启"
        binding.tvShizukuStatus.text = shizukuStatusText()
        binding.tvBatteryStatus.text = batteryOptimizationText()
        binding.tvCurrentTop.text = "最近目标应用：" + Prefs.currentTopPackage(this).ifBlank { "无（等待无障碍事件）" }
        val logs = Prefs.getEscapeLogs(this)
        binding.tvLogs.text = if (logs.isEmpty()) "暂无逃生记录" else logs.joinToString("\n")
        binding.tvChannelStatus.text = channelStatusText()

        val rootRunning = RootMonitorDaemon.isRunning()
        binding.tvRootDaemonStatus.text = buildString {
            append("Root 守护：").append(if (rootRunning) "运行中" else "未运行")
            val fg = RootMonitorDaemon.lastForegroundPackage(this@MainActivity)
            if (fg.isNotBlank()) append("\nRoot 观测前台：").append(fg)
            val keeperLog = RootMonitorDaemon.keeperLog(this@MainActivity)
            if (keeperLog.isNotBlank()) append("\n").append(keeperLog)
        }
        binding.btnRootDaemon.text = if (rootRunning) "停止 Root 守护监听" else "启动 Root 守护监听"

        if (BuildConfig.ADB_GUARD) {
            val guardRunning = AdbGuardDaemon.isRunning(this)
            binding.btnAdbGuard.text = if (guardRunning) "停止 ADB 无障碍守护" else "启动 ADB 无障碍守护"
            binding.tvAdbGuardStatus.text =
                "ADB 守护：" + (if (guardRunning) "运行中（每 2 秒校验）" else "未运行")
            Prefs.saveAdbGuardRunning(this, guardRunning)
        }

        val adbLocked = AdbAccessibilityLock.isLocked()
        binding.btnAdbLock.text = if (adbLocked) "解除 ADB 无障碍锁定" else "ADB 无障碍锁定"
        binding.tvAdbLockStatus.text =
            "ADB/Shizuku 锁定：" + (if (adbLocked) "已锁定" else "未锁定")
    }

    /** Shizuku 就绪判定：binder 掉线 / 未授权 / 服务异常一律视为未就绪，绝不抛出。 */
    private fun shizukuReadySafe(): Boolean = runCatching {
        Shizuku.pingBinder() && (Shizuku.isPreV11() ||
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED)
    }.getOrDefault(false)

    private fun channelStatusText(): String {
        val mode = Prefs.executionMode(this)
        val shizukuReady = shizukuReadySafe()
        val root = RootChannel.probe()
        return buildString {
            append("执行通道：")
            append(if (mode == ShellExecutor.Mode.ROOT) "root 优先" else "自动（Shizuku 优先）")
            append(" · Root：").append(root.message)
        }
    }

    private fun batteryOptimizationText(): String = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            "电池优化：已忽略（后台监听稳定）"
        } else {
            "电池优化：未忽略（系统可能杀掉后台监听）"
        }
    } else {
        "电池优化：无需处理（Android 6 以下）"
    }

    private fun requestIgnoreBatteryOptimizations() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            toast("当前系统无需忽略电池优化")
            return
        }
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            toast("已处于忽略电池优化状态")
            return
        }
        startActivity(
            Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:$packageName")
            )
        )
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) return
        ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1001)
    }

    private fun isAccessibilityEnabled(): Boolean {
        val am = getSystemService(ACCESSIBILITY_SERVICE) as AccessibilityManager
        val enabled = am.getEnabledAccessibilityServiceList(
            android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK
        )
        return enabled.any { it.resolveInfo.serviceInfo.packageName == packageName }
    }

    private fun shizukuStatusText(): String = runCatching {
        when {
            Shizuku.pingBinder() && Shizuku.isPreV11() -> "Shizuku：已连接（系统授予）"
            Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED ->
                "Shizuku：已连接 + 已授权"
            Shizuku.pingBinder() -> "Shizuku：已连接，未授权"
            else -> "Shizuku：未连接（需安装 Shizuku 并以 adb/root 启动）"
        }
    }.getOrDefault("Shizuku：未连接（需安装 Shizuku 并以 adb/root 启动）")

    private fun requestShizukuPermission() {
        runCatching {
            if (!Shizuku.pingBinder()) {
                toast("Shizuku 未运行，请先通过 adb 或 root 启动 Shizuku")
                return
            }
            if (Shizuku.isPreV11()) {
                toast("Shizuku 为系统授予模式，无需额外授权")
                return
            }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Shizuku.requestPermission(0)
            } else {
                toast("Shizuku 已有权限")
            }
        }.onFailure { toast("Shizuku 调用失败：" + (it.message ?: "未知错误")) }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
