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
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * 悬浮救援面板（兜底 UI）：以 TYPE_ACCESSIBILITY_OVERLAY 悬浮层显示。
 *
 * 与病毒"悬浮遮罩盖屏"同款手段、但层级更高：无障碍悬浮层压在任何应用悬浮层
 * （TYPE_APPLICATION_OVERLAY）之上，锁机场景下始终保有一块可操作的前台。
 * 由无障碍服务添加，无需悬浮窗权限；只在页面/强停失败的兜底路径出现。
 *
 * 功能：强停目标 / 打开逃生控制台 / 勾选式应用卸载（全部应用打勾卸载）。
 *
 * 安全边界（硬性）：
 * - 卸载只执行 pm uninstall --user 0；
 * - 系统关键组件、默认桌面、输入法、本应用自身禁止勾选、禁止卸载；
 * - 用户白名单在救援面板中【允许】勾选卸载：被劫持场景下白名单可能已被污染，
 *   救援面板是用户亲手动的最后工具，逐项勾选 + 显式执行即确认。
 */
class RescueOverlay(private val service: AccessibilityService) {

    private var view: View? = null

    fun isShowing(): Boolean = view != null

    fun show(
        target: String?,
        onForceStop: (String) -> Boolean,
        onOpenConsole: () -> Unit,
        onClose: () -> Unit
    ) {
        if (view != null) return
        runCatching {
            val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val d = service.resources.displayMetrics.density
            val status = TextView(service).apply {
                text = if (target == null) "未识别到锁定目标" else "目标：$target"
                setTextColor(Color.WHITE)
                textSize = 15f
                setPadding(0, (8 * d).toInt(), 0, (8 * d).toInt())
            }
            val title = TextView(service).apply {
                text = "铁盾 · 救援面板"
                setTextColor(Color.parseColor("#7DE2B8"))
                textSize = 21f
            }
            val root = LinearLayout(service).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor("#F20B1512"))
                setPadding((28 * d).toInt(), (24 * d).toInt(), (28 * d).toInt(), (24 * d).toInt())
            }

            // 换屏时复用的视图必须先从旧父容器摘下，否则 addView 直接抛异常
            fun attach(v: View) {
                (v.parent as? ViewGroup)?.removeView(v)
                root.addView(v)
            }

            // ---- 主界面 ----
            val main = LinearLayout(service).apply { orientation = LinearLayout.VERTICAL }
            main.addView(title)
            main.addView(status)
            main.addView(Button(service).apply {
                text = "强制停止目标（SIGKILL）"
                setOnClickListener {
                    runCatching {
                        val t = target
                        if (t == null) {
                            status.text = "没有可处置目标"
                        } else {
                            onForceStop(t)
                            status.text = "命令成功执行（$t）"
                        }
                    }
                }
            })
            main.addView(Button(service).apply {
                text = "打开逃生控制台"
                setOnClickListener { runCatching { onOpenConsole() } }
            })
            main.addView(Button(service).apply {
                text = "选择应用卸载（勾选）"
                setOnClickListener {
                    runCatching {
                        root.removeAllViews()
                        attach(title)
                        attach(status)
                        attach(buildUninstallPicker(d, status) {
                            root.removeAllViews()
                            root.addView(main)
                        })
                    }.onFailure {
                        runCatching { status.text = "清单加载失败：${it.message}" }
                    }
                }
            })
            main.addView(Button(service).apply {
                text = "关闭"
                setOnClickListener { runCatching { onClose() } }
            })
            root.addView(main)

            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.CENTER }
            wm.addView(root, lp)
            view = root
        }
    }

    /**
     * 勾选式卸载清单：全部应用列出打勾；硬保护应用置灰锁死；
     * 白名单应用允许勾选（被劫持时白名单可能被污染，救援面板以用户勾选为准）。
     * “卸载勾选应用”对勾选项执行 pm uninstall --user 0（后台线程逐个执行）。
     */
    private fun buildUninstallPicker(d: Float, status: TextView, onBack: () -> Unit): View {
        val container = LinearLayout(service).apply { orientation = LinearLayout.VERTICAL }
        val checks = mutableListOf<Pair<CheckBox, String>>()
        val rowTvs = HashMap<String, TextView>()
        val list = LinearLayout(service).apply { orientation = LinearLayout.VERTICAL }
        val whitelist = Prefs.userWhitelist(service)
        val policy = ProtectedTargets.from(service)

        // 应用清单走 adb/shell 扫描（pm list packages -3 = 用户安装的第三方应用）：
        // 不受包可见性过滤，PackageManager 直查在部分系统上只返回极少数应用。
        val pkgs = runCatching {
            ShellExecutor.execute("pm list packages -3", ShellExecutor.Mode.AUTO).second
                .lines()
                .mapNotNull { l ->
                    l.trim().takeIf { it.startsWith("package:") }?.substring("package:".length)
                }
                .filter { it.isNotBlank() }
                .distinct()
        }.getOrDefault(emptyList())
        if (pkgs.isEmpty()) {
            status.text = "未扫描到应用（执行通道不可用）"
        }
        val labels = HashMap<String, String>()
        for (p in pkgs) {
            labels[p] = runCatching {
                val ai = service.packageManager.getApplicationInfo(p, 0)
                service.packageManager.getApplicationLabel(ai).toString()
            }.getOrDefault(p)
        }
        for (pkg in pkgs.sortedBy { labels[it] ?: it }) {
            val label = labels[pkg] ?: pkg
            // 硬保护：自身 / 系统关键 / 默认桌面 / 输入法 —— 永远不可勾选
            val hardProtected = pkg == service.packageName ||
                AppSafety.isProtectedPackage(pkg) ||
                AppSafety.isDefaultWhitelistedPackage(pkg) ||
                pkg == policy.inputMethodPackage
            val inWhitelist = pkg in whitelist
            val row = LinearLayout(service).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val cb = CheckBox(service).apply { isEnabled = !hardProtected }
            val tag = when {
                hardProtected -> "  （受保护）"
                inWhitelist -> "  （白名单·可勾选）"
                else -> ""
            }
            val tv = TextView(service).apply {
                text = "$label  ·  $pkg$tag"
                setTextColor(
                    if (hardProtected) Color.parseColor("#8B9AAB") else Color.WHITE
                )
                textSize = 13f
                setPadding((8 * d).toInt(), 0, 0, 0)
            }
            row.addView(cb)
            row.addView(tv)
            list.addView(row)
            rowTvs[pkg] = tv
            if (!hardProtected) checks += cb to pkg
        }

        container.addView(ScrollView(service).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (320 * d).toInt()
            )
            addView(list)
        })
        container.addView(Button(service).apply {
            text = "卸载勾选应用"
            setOnClickListener {
                runCatching {
                    val targets = checks.filter { it.first.isChecked }.map { it.second }
                    if (targets.isEmpty()) {
                        status.text = "未勾选任何应用"
                        return@setOnClickListener
                    }
                    status.text = "正在卸载（${targets.size} 个）…"
                    val handler = android.os.Handler(android.os.Looper.getMainLooper())
                    Thread {
                        val report = StringBuilder()
                        var okCount = 0
                        for (pkg in targets) {
                            val out = runCatching {
                                ShellExecutor.execute(
                                    "pm uninstall --user 0 $pkg",
                                    ShellExecutor.Mode.AUTO
                                ).second.trim()
                            }.getOrDefault("命令异常")
                            val ok = "Success" in out
                            if (ok) okCount++
                            report.append(pkg)
                                .append("：")
                                .append(if (ok) "删除成功" else "删除失败（$out）")
                                .append("\n")
                            handler.post {
                                rowTvs[pkg]?.let { tv ->
                                    tv.text = "${tv.text}  →  ${if (ok) "已删除" else "删除失败"}"
                                }
                            }
                        }
                        handler.post {
                            status.text = "删除完成：成功 $okCount / ${targets.size}\n$report"
                        }
                    }.apply { isDaemon = true; start() }
                }
            }
        })
        container.addView(Button(service).apply {
            text = "全不选"
            setOnClickListener { runCatching { checks.forEach { it.first.isChecked = false } } }
        })
        container.addView(Button(service).apply {
            text = "返回"
            setOnClickListener { runCatching { onBack() } }
        })
        return container
    }

    fun dismiss() {
        val v = view ?: return
        view = null
        runCatching {
            val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            wm.removeView(v)
        }
    }
}
