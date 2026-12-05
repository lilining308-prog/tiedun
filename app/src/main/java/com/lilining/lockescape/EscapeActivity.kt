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

import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import com.lilining.lockescape.databinding.ActivityEscapeBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 全屏逃生拦截界面：
 * 展示被锁定的顶层包名，提供 强停 / 停用 / 卸载 三个逃生动作，以及持续压制模式。
 *
 * 持续压制：常开（可关），逃生控制台一打开就自动进入压制；
 * 尚未捕获到有效目标时会等待，不会因为“暂时没目标”而关掉开关。
 *
 * 安全保护：
 * 1. 系统关键应用（桌面/系统UI/设置/电话等）禁止停用与卸载，强停也会警告；
 * 2. 所有破坏性动作执行前必须二次确认。
 */
class EscapeActivity : Activity() {

    private lateinit var binding: ActivityEscapeBinding

    private val scope = MainScope()
    private var suppressJob: Job? = null
    private var actionJob: Job? = null
    /** 只有真正进入 force-stop 循环才算压制中；等待目标不算。 */
    @Volatile
    private var suppressRunning = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityEscapeBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 锁屏弹出三保险：manifest 属性 + API 27+ 运行时开关 + 窗口旗标
        android.util.Log.i("TiedunEscape", "EscapeActivity onCreate: showWhenLocked/turnScreenOn enabled")
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
        )

        // 若走了全屏通知兜底，控制台已显示，收掉通知
        runCatching {
            (getSystemService(android.app.NotificationManager::class.java))
                .cancel(EscapeAccessibilityService.ESCAPE_NOTIFICATION_ID)
        }

        // 设备被锁屏时自动请求解锁（配合 showWhenLocked / turnScreenOn）
        dismissKeyguard()

        refreshTopPackage()

        binding.btnForceStop.setOnClickListener {
            runAction("强停", "am force-stop 后该应用会立即退出，锁机病毒一般会重新拉起") { pkg, mode -> ShellExecutor.forceStop(this, pkg, mode) }
        }
        binding.btnDisable.setOnClickListener {
            runAction("停用", "停用后应用将无法启动，用于永久压制锁机病毒") { pkg, mode ->
                // 先终止目标进程，再停用，避免进程仍在前台时命令被顶住
                ShellExecutor.forceStop(this, pkg, mode)
                ShellExecutor.disable(this, pkg, mode)
            }
        }
        binding.btnUninstall.setOnClickListener {
            runAction("卸载", "卸载后应用将被移除（用户 0 范围）") { pkg, mode ->
                // 先终止目标进程，再卸载
                ShellExecutor.forceStop(this, pkg, mode)
                ShellExecutor.uninstall(this, pkg, mode)
            }
        }
        binding.btnExit.setOnClickListener { finish() }
        binding.btnRefresh.setOnClickListener { refreshTopPackage() }
        binding.btnWhitelistCurrent.setOnClickListener { whitelistCurrentPackage() }
        binding.btnWhitelistInput.setOnClickListener { whitelistInputPackage() }
        binding.btnRemoveWhitelist.setOnClickListener { removeWhitelistPackage() }
        binding.btnClearWhitelist.setOnClickListener { confirmClearWhitelist() }
        binding.btnClearLogs.setOnClickListener { confirmClearLogs() }
        binding.switchRootMode.isChecked = Prefs.executionMode(this) == ShellExecutor.Mode.ROOT
        binding.switchRootMode.setOnCheckedChangeListener { _, checked ->
            Prefs.saveExecutionMode(this, if (checked) ShellExecutor.Mode.ROOT else ShellExecutor.Mode.AUTO)
            toast(if (checked) "已切换为 root 优先模式" else "已切换为自动模式")
        }

        // 持续压制：常开，打开控制台即压制；开关状态持久化
        binding.switchSuppress.isChecked = Prefs.suppressAlwaysOn(this)
        binding.switchSuppress.setOnCheckedChangeListener { _, checked ->
            Prefs.saveSuppressAlwaysOn(this, checked)
            if (checked) {
                startSuppress()
            } else {
                stopSuppress()
                binding.tvResult.text = "持续压制已关闭"
                Prefs.addEscapeLog(this, "关闭持续压制")
            }
        }

        // 控制台打开即压制
        if (Prefs.suppressAlwaysOn(this)) {
            startSuppress()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshTopPackage()
        // 从后台回来时若开着常开压制但循环已停，重新拉起
        if (Prefs.suppressAlwaysOn(this) && suppressJob?.isActive != true) {
            startSuppress()
        }
    }

    private fun dismissKeyguard() {
        val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (km.isKeyguardLocked) {
            km.requestDismissKeyguard(this, null)
        }
    }

    /**
     * 启动持续压制。
     * 无目标时进入等待（开关保持打开），有目标后每 SUPPRESS_INTERVAL_MS 强停一次。
     */
    private fun startSuppress() {
        stopSuppress()
        binding.switchSuppress.isChecked = true
        binding.tvResult.text = "持续压制：等待目标…"
        suppressJob = scope.launch {
            // 阶段一：等待有效目标（不因暂无目标而关掉开关）
            val pkg = awaitActionableTarget()
            if (pkg == null) {
                if (isActive) {
                    binding.tvResult.text = "持续压制：等待目标中…（切换到目标应用后自动压制）"
                }
                return@launch
            }
            // 阶段二：进入强停循环
            suppressRunning = true
            binding.tvResult.text = "持续压制中：$pkg"
            Prefs.addEscapeLog(this@EscapeActivity, "开启持续压制 $pkg")
            try {
                while (isActive) {
                    if (!Prefs.canActOn(this@EscapeActivity, pkg) || isBlockedForSuppress(pkg)) {
                        binding.tvResult.text = "压制已停止：目标失效、受保护或已加入白名单"
                        Prefs.addEscapeLog(this@EscapeActivity, "停止持续压制 $pkg")
                        break
                    }
                    val mode = Prefs.executionMode(this@EscapeActivity)
                    val (ok, out) = withContext(Dispatchers.IO) {
                        if (Prefs.canActOn(this@EscapeActivity, pkg))
                            ShellExecutor.forceStop(this@EscapeActivity, pkg, mode)
                        else false to "目标已变化或受保护"
                    }
                    if (!ok) {
                        binding.tvResult.text = "压制失败：$out"
                        Prefs.addEscapeLog(this@EscapeActivity, "压制失败 $pkg -> $out")
                        break
                    }
                    delay(SUPPRESS_INTERVAL_MS)
                }
            } finally {
                suppressRunning = false
            }
        }
    }

    private fun stopSuppress() {
        suppressJob?.cancel()
        suppressJob = null
        suppressRunning = false
    }

    /** 轮询等待一个可压制的目标；循环被取消或活动销毁时返回 null。 */
    private suspend fun awaitActionableTarget(): String? {
        while (scope.isActive) {
            val pkg = Prefs.currentTopPackage(this)
            if (pkg.isNotBlank() && AppSafety.isValidPackageName(pkg) &&
                !isBlockedForSuppress(pkg) && Prefs.canActOn(this, pkg)
            ) {
                return pkg
            }
            delay(TARGET_POLL_INTERVAL_MS)
        }
        return null
    }

    /** 压制黑名单：系统关键包、本应用、默认桌面、输入法、白名单。 */
    private fun isBlockedForSuppress(pkg: String): Boolean =
        isSystemApp(pkg) || pkg == packageName ||
            AppSafety.isDefaultWhitelistedPackage(pkg) || isWhitelisted(pkg)

    private fun refreshTopPackage() {
        val pkg = Prefs.currentTopPackage(this)
        val sb = StringBuilder("最近目标应用：${pkg.ifBlank { "无（请切换到目标应用后触发逃生）" }}")
        if (isSystemApp(pkg)) {
            sb.append("\n⚠ 警告：这是系统关键应用，禁止停用/卸载！")
        }
        if (isWhitelisted(pkg)) {
            sb.append("\n已加入白名单：不会触发风控或逃生动作")
        }
        binding.tvTopPackage.text = sb.toString()
        binding.tvThreatProfile.text = threatProfileText(pkg)
        binding.tvWhitelist.text = whitelistText()
        binding.tvLogs.text = Prefs.getEscapeLogs(this).joinToString("\n").ifBlank { "暂无逃生记录" }
    }

    private fun threatProfileText(pkg: String): String {
        if (pkg.isBlank()) return "目标画像：等待无障碍服务捕获顶层包名。"
        val profile = PackageThreatInspector.inspect(this, pkg)
        return buildString {
            append("目标画像：${profile.title}（评分 ${profile.score}）")
            append("\n建议：${profile.recommendation}")
            append("\n依据：")
            append(profile.reasons.joinToString("；"))
        }
    }

    /** 只保护会导致设备不可用的关键系统包；普通预装应用允许处理。 */
    private fun isSystemApp(pkg: String): Boolean = AppSafety.isProtectedPackage(pkg)

    private fun isWhitelisted(pkg: String): Boolean =
        AppSafety.isWhitelistedPackage(pkg, Prefs.userWhitelist(this))

    private fun whitelistText(): String {
        val whitelist = Prefs.userWhitelist(this).sorted()
        return if (whitelist.isEmpty()) {
            "用户白名单：暂无。系统桌面已默认屏蔽。"
        } else {
            "用户白名单：\n" + whitelist.joinToString("\n")
        }
    }

    private fun whitelistCurrentPackage() {
        val pkg = Prefs.currentTopPackage(this)
        if (pkg.isBlank() || !AppSafety.isValidPackageName(pkg)) {
            toast("尚未捕获到顶层应用包名")
            return
        }
        addWhitelistPackage(pkg)
    }

    private fun whitelistInputPackage() {
        addWhitelistPackage(binding.etWhitelistPackage.text?.toString().orEmpty())
        binding.etWhitelistPackage.text?.clear()
    }

    private fun addWhitelistPackage(pkg: String) {
        val normalized = pkg.trim()
        if (normalized.isBlank()) {
            toast("请输入包名")
            return
        }
        if (!AppSafety.isValidPackageName(normalized)) {
            toast("包名格式不正确")
            return
        }
        Prefs.addUserWhitelistPackage(this, normalized)
        if (Prefs.currentTopPackage(this) == normalized) {
            Prefs.clearCurrentTopPackage(this)
        }
        Prefs.addEscapeLog(this, "加入白名单 $normalized")
        toast("已加入白名单：$normalized")
        refreshTopPackage()
    }

    private fun removeWhitelistPackage() {
        val normalized = binding.etWhitelistPackage.text?.toString().orEmpty().trim()
        if (normalized.isBlank()) {
            toast("请输入要移除的包名")
            return
        }
        Prefs.removeUserWhitelistPackage(this, normalized)
        binding.etWhitelistPackage.text?.clear()
        Prefs.addEscapeLog(this, "移除白名单 $normalized")
        toast("已移除白名单：$normalized")
        refreshTopPackage()
    }

    private fun confirmClearWhitelist() {
        AlertDialog.Builder(this)
            .setTitle("清空用户白名单")
            .setMessage("将清空你手动添加的白名单。系统桌面默认屏蔽仍然保留。")
            .setPositiveButton("确认清空") { _, _ ->
                Prefs.clearUserWhitelist(this)
                Prefs.addEscapeLog(this, "清空用户白名单")
                refreshTopPackage()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmClearLogs() {
        AlertDialog.Builder(this)
            .setTitle("清空逃生记录")
            .setMessage("将删除当前保存的逃生记录。")
            .setPositiveButton("确认清空") { _, _ ->
                Prefs.clearEscapeLogs(this)
                refreshTopPackage()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun runAction(
        actionName: String,
        desc: String,
        action: (String, ShellExecutor.Mode) -> Pair<Boolean, String>
    ) {
        val pkg = Prefs.currentTopPackage(this)
        if (pkg.isBlank() || !AppSafety.isValidPackageName(pkg)) {
            toast("尚未捕获到顶层应用包名")
            return
        }
        val system = isSystemApp(pkg) || pkg == packageName
        if (isWhitelisted(pkg)) {
            AlertDialog.Builder(this)
                .setTitle("已拦截：白名单应用")
                .setMessage("$pkg 已在白名单中，不会执行$actionName。")
                .setPositiveButton("知道了", null)
                .setOnDismissListener { refreshTopPackage() }
                .show()
            return
        }
        if (system) {
            AlertDialog.Builder(this)
                .setTitle("已拦截：系统关键应用")
                .setMessage("$pkg 是系统关键组件或逃生工具，禁止执行$actionName，以免设备不可用或失去逃生入口。")
                .setPositiveButton("知道了", null)
                .setNegativeButton("取消", null)
                .setOnDismissListener { refreshTopPackage() }
                .show()
            return
        }
        if (!Prefs.canActOn(this, pkg)) {
            toast("目标已失效或受保护，请重新确认")
            refreshTopPackage()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("确认$actionName")
            .setMessage("将对 $pkg 执行：$actionName\n\n$desc")
            .setPositiveButton("确认$actionName") { _, _ ->
                if (!Prefs.canActOn(this, pkg)) {
                    toast("目标已变化或受保护，请重新确认")
                    refreshTopPackage()
                } else {
                    execute(pkg, actionName, action)
                }
            }
            .setNegativeButton("取消", null)
            .setOnDismissListener { refreshTopPackage() }
            .show()
    }

    private fun execute(
        pkg: String,
        actionName: String,
        action: (String, ShellExecutor.Mode) -> Pair<Boolean, String>
    ) {
        if (!Prefs.canActOn(this, pkg)) {
            toast("目标已变化或受保护，请重新确认")
            return
        }
        // 强制接管：终止之前的压制循环与动作任务，执行用户刚确认的操作
        if (suppressRunning || suppressJob?.isActive == true || actionJob?.isActive == true) {
            stopSuppress()
            actionJob?.cancel()
            actionJob = null
        }
        binding.tvResult.text = "执行中..."
        actionJob = scope.launch {
            val mode = Prefs.executionMode(this@EscapeActivity)
            val (ok, out) = withContext(Dispatchers.IO) {
                if (Prefs.canActOn(this@EscapeActivity, pkg)) action(pkg, mode)
                else false to "目标已变化或受保护，请重新确认"
            }
            Prefs.addEscapeLog(
                this@EscapeActivity,
                if (ok) "成功[$mode]：$pkg -> $out" else "失败[$mode]：$pkg -> $out"
            )
            when {
                // 卸载成功：提示并提供「返回」，点击后回桌面
                ok && actionName == "卸载" -> {
                    binding.tvResult.text = "删除成功：$pkg"
                    showUninstallSuccess(pkg)
                }
                // 卸载失败：明确提示可能删除失败
                !ok && actionName == "卸载" -> {
                    binding.tvResult.text = "可能删除失败：$out"
                    showUninstallFailure(pkg, out)
                }
                else -> {
                    binding.tvResult.text = if (ok) "成功：$out" else "失败：$out"
                    refreshTopPackage()
                    // 手动动作完成后，若常开压制仍开着则自动恢复压制
                    if (Prefs.suppressAlwaysOn(this@EscapeActivity) && isActive) {
                        startSuppress()
                    }
                }
            }
        }
    }

    private fun showUninstallSuccess(pkg: String) {
        AlertDialog.Builder(this)
            .setTitle("删除成功")
            .setMessage("$pkg 已从设备移除。\n\n点击「返回」回到桌面。")
            .setCancelable(false)
            .setPositiveButton("返回") { _, _ -> backToHome() }
            .show()
    }

    private fun showUninstallFailure(pkg: String, detail: String) {
        AlertDialog.Builder(this)
            .setTitle("可能删除失败")
            .setMessage("未能确认 $pkg 已删除：$detail\n\n请返回桌面查看图标是否仍在，必要时重试。")
            .setCancelable(false)
            .setPositiveButton("返回桌面") { _, _ -> backToHome() }
            .setNegativeButton("留在本页") { _, _ ->
                refreshTopPackage()
                if (Prefs.suppressAlwaysOn(this)) startSuppress()
            }
            .show()
    }

    private fun backToHome() {
        Prefs.addEscapeLog(this, "卸载流程结束，返回桌面")
        val home = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        startActivity(home)
        finish()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        super.onDestroy()
        stopSuppress()
        scope.cancel()
    }

    companion object {
        /** 持续压制间隔 */
        private const val SUPPRESS_INTERVAL_MS = 2000L
        /** 等待目标时的轮询间隔 */
        private const val TARGET_POLL_INTERVAL_MS = 1000L
    }
}
