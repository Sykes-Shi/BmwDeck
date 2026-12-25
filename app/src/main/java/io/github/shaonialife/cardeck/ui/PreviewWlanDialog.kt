package io.github.shaonialife.cardeck.ui

import android.app.Activity
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import io.github.shaonialife.cardeck.R
import io.github.shaonialife.cardeck.SessionController
import io.github.shaonialife.cardeck.net.VerifiedWlan

internal object PreviewWlanDialog {
    private fun active(a: Activity) = when {
        VerifiedWlan.earlyEnabled(a) -> 2
        VerifiedWlan.enabled(a) -> 1
        else -> 0
    }

    fun label(a: Activity) = listOf("连接试验 · 关闭", "连接试验 · 复用本车 WLAN", "连接试验 · 58 系列时序")[active(a)]

    fun show(a: Activity, updated: () -> Unit) {
        val items = arrayOf("保持原连接流程", "复用已验证的车机 WLAN", "提前发送状态 · 仅 58-K / 58-O")
        var choice = active(a)
        fun title() = when (choice) {
            2 -> "仅在匹配的宝马主机上调整蓝牙状态通知时机。切换到此项会清除 WLAN 试验记录。"
            1 -> if (VerifiedWlan.enabled(a)) VerifiedWlan.description(a)
                else "先正常投屏一次。只核对已连接的车机网络及本次邀请，保存本机指纹，不保存密码。"
            else -> if (VerifiedWlan.enabled(a)) "关闭试验并清除本机保存的 WLAN 试验记录。"
                else "兼容版连接试验 · 默认关闭"
        }
        fun busy() = SessionController.sessionStarting.get() || SessionController.videoSender != null ||
            SessionController.currentClient?.cancelled == false || SessionController.connectionProgress != null
        val popup = AlertDialog.Builder(a, R.style.PhoneDiagnosticDialog)
            .setTitle(title())
            .setSingleChoiceItems(items, choice) { d, i -> choice = i; (d as AlertDialog).setTitle(title()) }
            .setPositiveButton("确定") { _, _ ->
                if (choice == active(a)) return@setPositiveButton
                if (busy()) {
                    Toast.makeText(a, "请先断开车机，再切换连接试验", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                when (choice) {
                    1 -> VerifiedWlan.setEnabled(a, true)
                    2 -> VerifiedWlan.setEarlyEnabled(a, true)
                    else -> {
                        VerifiedWlan.setEarlyEnabled(a, false)
                        VerifiedWlan.setEnabled(a, false)
                    }
                }
                updated()
                Toast.makeText(a, if (choice == 1) VerifiedWlan.description(a) else label(a), Toast.LENGTH_LONG).show()
            }.setNegativeButton("取消", null).show()
        popup.findViewById<android.widget.TextView>(androidx.appcompat.R.id.alertTitle)?.apply {
            setSingleLine(false)
            maxLines = 6
            textSize = 16f
        }
    }
}
