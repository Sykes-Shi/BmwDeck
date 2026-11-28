package io.github.shaonialife.cardeck.ui

import android.os.Build
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import io.github.shaonialife.cardeck.R
import io.github.shaonialife.cardeck.audio.CompatAudioMode
import io.github.shaonialife.cardeck.audio.CompatAudioPrefs
import io.github.shaonialife.cardeck.audio.HeadUnitProfile
import io.github.shaonialife.cardeck.audio.PhoneProfile
import io.github.shaonialife.cardeck.bt.TargetDevicePrefs

internal class CompatAudioDialog(
    private val activity: AppCompatActivity,
    private val pickTarget: () -> Unit,
) {
    private fun dialog() = AlertDialog.Builder(activity, R.style.PhoneDiagnosticDialog)

    fun open() {
        val target = TargetDevicePrefs.get(activity)
        if (target == null) {
            dialog().setTitle("选择要设置的车机")
                .setMessage("自动连接任意车机时，声音按双方能力协商。选择一台已配对车机，就可以单独保存它的手机档案和音频模式。")
                .setPositiveButton("选择车机") { _, _ -> pickTarget() }
                .setNegativeButton("关闭", null).show()
            return
        }
        val profile = CompatAudioPrefs.forTarget(activity, target.address)
        val phone = if (profile.phone == PhoneProfile.AUTO) "本机 · ${Build.MODEL}" else profile.phone.label
        val rows = mutableListOf("车机档案　${profile.head.label}", "手机档案　$phone", "音频模式　${profile.mode.label}")
        if (profile.mode != CompatAudioMode.AUTO) {
            rows += if (profile.fallback) "首选不可用时　尝试其他格式" else "首选不可用时　仅保留画面"
        }
        val reportIndex = rows.size
        rows += "查看最近音频结果"
        dialog().setTitle("${target.name} · 下次连接生效")
            .setItems(rows.toTypedArray()) { _, index ->
                when (index) {
                    0 -> choose("车机档案", HeadUnitProfile.entries.map { it.label }, profile.head.ordinal) {
                        CompatAudioPrefs.choosePair(activity, profile.copy(head = HeadUnitProfile.entries[it]))
                    }
                    1 -> choose("手机档案", PhoneProfile.entries.map { it.label }, profile.phone.ordinal) {
                        CompatAudioPrefs.choosePair(activity, profile.copy(phone = PhoneProfile.entries[it]))
                    }
                    2 -> choose("车机声音格式", CompatAudioMode.entries.map { it.label }, profile.mode.ordinal) {
                        CompatAudioPrefs.saveMode(activity, profile.copy(mode = CompatAudioMode.entries[it]))
                    }
                    reportIndex -> dialog().setTitle("最近音频结果")
                        .setMessage(CompatAudioPrefs.lastReport(activity, profile) ?: "这个档案还没有音频协商记录。下次连接时选择车机播放声音。")
                        .setPositiveButton("返回") { _, _ -> open() }.show()
                    else -> choose("首选格式不可用时", listOf("尝试其他可用格式", "仅保留画面"), if (profile.fallback) 0 else 1) {
                        CompatAudioPrefs.saveMode(activity, profile.copy(fallback = it == 0))
                    }
                }
            }
            .setPositiveButton("完成", null).show()
    }

    private fun choose(title: String, labels: List<String>, selected: Int, save: (Int) -> Unit) {
        dialog().setTitle(title).setSingleChoiceItems(labels.toTypedArray(), selected) { picker, which ->
            save(which)
            picker.dismiss()
            open()
        }.setNegativeButton("返回") { _, _ -> open() }.show()
    }
}
