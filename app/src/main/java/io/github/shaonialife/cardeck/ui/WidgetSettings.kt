package io.github.shaonialife.cardeck.ui

import android.net.Uri
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import io.github.shaonialife.cardeck.R
import io.github.shaonialife.cardeck.launcher.WidgetAlbum
import io.github.shaonialife.cardeck.launcher.WidgetWeather

internal class WidgetSettings(private val activity: AppCompatActivity) {
    private val picker = activity.registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(WidgetAlbum.LIMIT),
    ) { uris ->
        when {
            uris.size > WidgetAlbum.LIMIT -> notify("最多可选择 12 张照片")
            uris.isNotEmpty() -> save(uris)
        }
    }

    fun bind() {
        update()
        activity.findViewById<View>(R.id.btnWidgets).setOnClickListener { open() }
    }

    private fun update() {
        if (activity.isDestroyed || activity.isFinishing) return
        val city = WidgetWeather.cached(activity).city.ifBlank { "选择天气城市" }
        val third = if (WidgetAlbum.showing(activity)) "相册" else "日历"
        activity.findViewById<TextView>(R.id.widgetSummary).text =
            activity.getString(R.string.home_widgets_summary, city, third)
    }

    private fun open() {
        val city = WidgetWeather.cached(activity).city.ifBlank { "未设置" }
        val count = WidgetAlbum.files(activity).size
        val third = if (WidgetAlbum.showing(activity)) "相册" else "日历"
        val options = mutableListOf("天气城市　$city", "右侧卡片　$third", if (count == 0) "选择照片" else "更换照片　已选 ${count} 张")
        if (count > 0) options.add("清空小组件相册")
        AlertDialog.Builder(activity, R.style.PhoneDiagnosticDialog)
            .setTitle(R.string.home_widgets_title)
            .setItems(options.toTypedArray()) { _, which ->
                when (which) {
                    0 -> WidgetWeather.chooseCity(activity, ::update)
                    1 -> chooseThird()
                    2 -> pick()
                    3 -> AlertDialog.Builder(activity, R.style.PhoneDiagnosticDialog)
                        .setTitle("清空小组件相册？")
                        .setMessage("清除 BmwDeck 保存的照片副本，右侧卡片恢复为日历。")
                        .setPositiveButton("清空") { _, _ -> save(emptyList()) }
                        .setNegativeButton("取消", null).show()
                }
            }
            .setNegativeButton("关闭", null).show()
    }

    private fun chooseThird() {
        AlertDialog.Builder(activity, R.style.PhoneDiagnosticDialog)
            .setTitle("右侧卡片")
            .setSingleChoiceItems(arrayOf("日历", "相册"), if (WidgetAlbum.showing(activity)) 1 else 0) { dialog, index ->
                dialog.dismiss()
                if (index == 1 && WidgetAlbum.files(activity).isEmpty()) pick()
                else {
                    WidgetAlbum.show(activity, index == 1)
                    update()
                }
            }
            .setNegativeButton("取消", null).show()
    }

    private fun pick() {
        runCatching {
            picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }.onFailure { notify("手机暂时无法打开照片选择器") }
    }

    private fun save(uris: List<Uri>) {
        WidgetAlbum.replace(activity, uris) { ok ->
            update()
            notify(when {
                !ok -> "照片更新失败，请重新选择"
                uris.isEmpty() -> "已恢复日历"
                else -> "相册已启用，共 ${uris.distinct().size} 张照片"
            })
        }
    }

    private fun notify(message: String) {
        Toast.makeText(activity.applicationContext, message, Toast.LENGTH_SHORT).show()
    }
}
