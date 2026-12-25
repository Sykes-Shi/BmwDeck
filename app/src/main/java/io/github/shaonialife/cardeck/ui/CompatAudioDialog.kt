package io.github.shaonialife.cardeck.ui

import io.github.shaonialife.cardeck.render.CarPictures
import io.github.shaonialife.cardeck.projectionHistoryKey
import android.os.Build
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import io.github.shaonialife.cardeck.R
import io.github.shaonialife.cardeck.audio.CompatAudioMode
import io.github.shaonialife.cardeck.audio.CompatAudioPrefs
import io.github.shaonialife.cardeck.audio.HeadUnitProfile
import io.github.shaonialife.cardeck.audio.PhoneProfile
import io.github.shaonialife.cardeck.bt.XiaomiBluetoothProfileCompat
import io.github.shaonialife.cardeck.bt.TargetDevicePrefs
import io.github.shaonialife.cardeck.render.ProjectionAreaMode

internal class CompatAudioDialog(
    private val activity: AppCompatActivity,
    private val pickTarget: () -> Unit,
    private val onAdaptationChanged: () -> Unit,
) {
    private fun dialog() = AlertDialog.Builder(activity, R.style.PhoneDiagnosticDialog)

    fun open() {
        val target = TargetDevicePrefs.get(activity)
        if (target == null) {
            dialog().setTitle("选择要设置的车机")
                .setMessage("选择一台已配对的车机后，即可为它保存车机和手机组合，以及这组设备的连接与音频设置。")
                .setPositiveButton("选择车机") { _, _ -> pickTarget() }
                .setNegativeButton("关闭", null).show()
            return
        }
        val profile = CompatAudioPrefs.forTarget(activity, target.address)
        val options = mutableListOf<Pair<String, () -> Unit>>()
        val adaptation = if (profile.universal) "通用适配" else "按车机和手机档案"
        options += "适配方式　$adaptation" to {
            choose(
                "本车适配方式",
                listOf("按车机和手机档案", "通用适配 · 适合没有专属档案的组合"),
                if (profile.universal) 1 else 0,
            ) {
                CompatAudioPrefs.setUniversal(activity, target.address, it == 1)
                onAdaptationChanged()
            }
        }
        if (!profile.universal) {
            val phone = if (profile.phone == PhoneProfile.AUTO) "本机 · ${Build.MODEL}" else profile.phone.label
            options += "车机档案　${profile.head.label}" to {
                choose("车机档案", HeadUnitProfile.entries.map { it.label }, profile.head.ordinal) {
                    CompatAudioPrefs.choosePair(activity, profile.copy(head = HeadUnitProfile.entries[it]))
                }
            }
            options += "手机档案　$phone" to {
                choose("手机档案", PhoneProfile.entries.map { it.label }, profile.phone.ordinal) {
                    CompatAudioPrefs.choosePair(activity, profile.copy(phone = PhoneProfile.entries[it]))
                }
            }
        }
        val audio = if (profile.useGt5Id9Fixes && profile.mode == CompatAudioMode.AUTO) "自动 · 优先 AAC 48 kHz" else profile.mode.label
        options += "音频模式　$audio" to {
            choose("车机声音格式", CompatAudioMode.entries.map { it.label }, profile.mode.ordinal) {
                CompatAudioPrefs.saveMode(activity, profile.copy(mode = CompatAudioMode.entries[it]))
            }
        }
        if (!profile.useOnePlusId6Fixes && profile.mode != CompatAudioMode.AUTO) {
            val hint = if (profile.fallback) "尝试其他格式" else "仅保留画面"
            options += "首选不可用时　$hint" to {
                choose("首选格式不可用时", listOf("尝试其他可用格式", "仅保留画面"), if (profile.fallback) 0 else 1) {
                    CompatAudioPrefs.saveMode(activity, profile.copy(fallback = it == 0))
                }
            }
        }
        if (profile.useOnePlusId6Fixes) {
            options += "车机声音　先连画面，再手动试播" to {
                dialog().setTitle("一加 15 · ID6 声音试播")
                    .setMessage("画面稳定后，在手机上点「连接声音」选择格式并授权试播。每次连接只尝试一种可用格式。所选格式不可用时，继续保留画面。")
                    .setPositiveButton("返回") { _, _ -> open() }.show()
            }
        }
        if (profile.universal) {
            options += "画面遮挡避让　${profile.universalAreaMode.label}" to {
                choose("本车画面遮挡避让", ProjectionAreaMode.entries.map { it.label }, profile.universalAreaMode.ordinal) {
                    CompatAudioPrefs.saveUniversalArea(activity, profile, ProjectionAreaMode.entries[it])
                    CarPictures.view(activity)?.takeIf { screen -> screen.screen.car == projectionHistoryKey(profile.target) }
                        ?.let { screen -> CarPictures.edit(activity, screen) { it.changeArea(null) } }
                }
            }
        }
        if (profile.useGt5Id9Fixes) {
            val current = if (profile.avoidBottomBar) "开启" else "关闭"
            options += "避让车机底栏　$current" to {
                choose("避让车机底栏", listOf("开启", "关闭"), if (profile.avoidBottomBar) 0 else 1) {
                    CompatAudioPrefs.saveSafeArea(activity, profile, it == 0)
                    CarPictures.view(activity)?.takeIf { screen -> screen.screen.car == projectionHistoryKey(profile.target) }
                        ?.let { screen -> CarPictures.edit(activity, screen) { it.changeArea(null) } }
                }
            }
        }
        options += "查看最近音频结果" to {
            dialog().setTitle("最近音频结果")
                .setMessage(CompatAudioPrefs.lastReport(activity, profile) ?: "这个档案还没有音频协商记录。下次连接时选择车机播放声音。")
                .setPositiveButton("返回") { _, _ -> open() }.show()
        }
        val linkEnabled = if (profile.universal) null else XiaomiBluetoothProfileCompat.setting(activity, profile)
        if (linkEnabled != null) {
            val mode = if (linkEnabled) "兼容连接" else "标准连接"
            options += "蓝牙连接　$mode" to {
                choose("下次蓝牙连接", listOf("标准连接", "兼容连接 · 保留通话和媒体蓝牙"), if (linkEnabled) 1 else 0) {
                    XiaomiBluetoothProfileCompat.setEnabled(activity, profile, it == 1)
                }
            }
        }
        dialog().setTitle("${target.name} · 下次连接生效")
            .setItems(options.map { it.first }.toTypedArray()) { _, index -> options[index].second() }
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
