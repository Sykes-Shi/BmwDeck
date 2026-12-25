package io.github.shaonialife.cardeck.ui

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import io.github.shaonialife.cardeck.R
import io.github.shaonialife.cardeck.render.CarPicture
import io.github.shaonialife.cardeck.render.CarPictures
import io.github.shaonialife.cardeck.render.ProjectionAreaMode

internal object CarPictureDialog {
    fun show(activity: Activity) = Panel(activity).show()

    private class Panel(val activity: Activity) {
        private fun dialog() = AlertDialog.Builder(activity, R.style.PhoneDiagnosticDialog)
        private fun toast(text: String) = Toast.makeText(activity, text, Toast.LENGTH_SHORT).show()
        private fun live() = !activity.isFinishing && !activity.isDestroyed
        private fun summary(p: CarPicture) =
            "${p.scale}% · ${p.fps} fps · ${p.area?.label ?: "跟随档案"}" + if (p.fit != null) " · 已校准" else ""

        fun show() {
            if (!live()) return
            val state = CarPictures.view(activity)
            if (state == null) {
                dialog().setTitle("本车画面").setMessage("请先连接一次这辆车，读取车机屏幕尺寸。之后即使断开，也能在这里调整或恢复画面。")
                    .setPositiveButton("知道了", null).show()
                return
            }
            val options = mutableListOf<Pair<String, () -> Unit>>()
            val next = state.next
            val current = state.applied
            fun change(update: (CarPicture) -> CarPicture) {
                toast(if (CarPictures.edit(activity, state, update)) "已保存到本车，下次连接试用" else "连接已变化，请重新选择")
                show()
            }
            options += "分辨率缩放　${next.scale}%" to {
                val choices = (30..160 step 5).toList()
                choose("分辨率缩放", choices.map { "$it%" }, choices.indexOf(next.scale)) { index ->
                    change { it.copy(scale = choices[index]) }
                }
            }
            options += "帧率　${next.fps} fps" to {
                choose("目标帧率", listOf("30 fps", "60 fps"), if (next.fps == 60) 1 else 0) { index ->
                    change { it.copy(fps = if (index == 1) 60 else 30) }
                }
            }
            options += "遮挡避让　${next.area?.label ?: "跟随档案"}" to {
                val modes = listOf(null) + ProjectionAreaMode.entries
                val auto = state.fallback?.let { "跟随档案 · ${it.label}" } ?: "跟随车机档案"
                choose("遮挡避让", modes.map { it?.label ?: auto }, modes.indexOf(next.area)) { index ->
                    change { it.changeArea(modes[index]) }
                }
            }
            options += "触控校准　五点定位" to {
                when {
                    current == null -> { toast("请先连接并确认车机已显示画面"); show() }
                    !current.geometryMatches(next) ->
                        { toast("请先重新连接，让新的画面参数生效"); show() }
                    else -> dialog().setTitle("停车后校准触控")
                        .setMessage("仅用于触控屏。请在车机上依次点按四角和中央的圆心，60 秒内完成。期间触摸只用于校准，取消或超时即退出。")
                        .setPositiveButton("开始") { _, _ -> calibrate(state) }
                        .setNegativeButton("返回") { _, _ -> show() }.show()
                }
            }
            if (current?.fit != null || next.fit != null) {
                options += "清除触控校准" to {
                    toast(if (CarPictures.clearFit(activity, state)) "已恢复原始触控，可重新确认" else "连接已变化")
                    show()
                }
            }
            if (current != null && current.geometryMatches(next)) {
                options += "确认当前画面可用" to {
                    dialog().setTitle("保存为本车可用画面？")
                        .setMessage("${state.screen.dimensions}　${summary(current)}\n\n请先在车机上核对画面完整、触控位置准确。保存后将替换此前的可用记录。")
                        .setPositiveButton("确认可用") { _, _ ->
                            toast(if (CarPictures.confirm(activity, state)) "已记住本车可用画面" else "画面已变化，请重新确认")
                            show()
                        }.setNegativeButton("返回") { _, _ -> show() }.show()
                }
            }
            options += (if (state.saved != null) "恢复上次可用画面" else "恢复初始设置") to {
                dialog().setTitle("恢复本车设置？")
                    .setMessage((state.saved?.let { summary(it) } ?: "使用原有显示设置和车机档案。") +
                        "\n\n触控立即恢复，其余参数下次连接生效。")
                    .setPositiveButton("恢复") { _, _ ->
                        toast(if (CarPictures.restore(activity, state)) "已恢复，请重新连接" else "状态已变化，请重试")
                        show()
                    }.setNegativeButton("返回") { _, _ -> show() }.show()
            }
            val title = "${state.label.take(16)} · ${state.screen.dimensions}"
            val hint = when {
                current == null -> "未投屏 · 下次连接试用"
                !current.geometryMatches(next) ->
                    "当前 ${current.scale}% · ${current.fps} fps，重连试用新设置"
                current.confirmed(state.fallback ?: ProjectionAreaMode.FULL) != state.saved -> "试用中 · 请核对车机后确认"
                else -> "已确认 · 本车专用"
            }
            dialog().setTitle("$title\n$hint").setItems(options.map { it.first }.toTypedArray()) { _, index ->
                options[index].second()
            }.setNegativeButton("关闭", null).show()
        }

        private fun choose(title: String, options: List<String>, selected: Int, action: (Int) -> Unit) {
            dialog().setTitle(title).setSingleChoiceItems(options.toTypedArray(), selected) { choice, index ->
                choice.dismiss()
                action(index)
            }.setNegativeButton("返回") { _, _ -> show() }.show()
        }

        private fun calibrate(snapshot: CarPictures.View) {
            val token = CarPictures.startProbe(activity, snapshot) ?: run { toast("连接已变化，请重新进入"); return }
            val handler = Handler(Looper.getMainLooper())
            val popup = dialog().setTitle("五点触控校准").setMessage("请点按车机上的圆心")
                .setNegativeButton("取消", null).setPositiveButton("试用校准") { _, _ ->
                    if (CarPictures.preview(token)) toast("请在车机试点，再确认当前画面可用")
                    show()
                }.show()
            val apply = popup.getButton(AlertDialog.BUTTON_POSITIVE)
            apply.isEnabled = false
            val refresh = object : Runnable {
                override fun run() {
                    if (!popup.isShowing || !live() || !CarPictures.ownsProbe(token)) {
                        if (popup.isShowing) popup.dismiss()
                        CarPictures.stopProbe(token)
                        return
                    }
                    val index = CarPictures.targetIndex() ?: 0
                    apply.isEnabled = CarPictures.validProbe(token)
                    popup.setMessage(when {
                        index < 5 -> "请点按车机上的圆心　${index + 1} / 5"
                        apply.isEnabled -> "五点已采集。试用后可确认保存，或恢复上次可用画面。"
                        else -> "触点偏差过大，本次结果已舍弃。请取消后重新校准。"
                    })
                    handler.postDelayed(this, 250)
                }
            }
            popup.setOnDismissListener {
                handler.removeCallbacks(refresh)
                CarPictures.stopProbe(token)
            }
            refresh.run()
        }
    }
}
