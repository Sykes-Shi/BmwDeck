package io.github.shaonialife.cardeck.launcher

import android.app.Activity
import android.graphics.Color
import android.text.Html
import android.text.InputFilter
import android.text.method.LinkMovementMethod
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import io.github.shaonialife.cardeck.R
import io.github.shaonialife.cardeck.util.Bg

internal class WeatherCityDialog(
    private val activity: Activity,
    private val current: String,
    private val onSelect: (WeatherCity?) -> Unit,
) {
    fun show() {
        val builder = AlertDialog.Builder(activity, R.style.PhoneDiagnosticDialog)
        val context = builder.context
        val pad = (context.resources.displayMetrics.density * 22).toInt()
        val field = EditText(context).apply {
            hint = "输入城市，例如南通"
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            filters = arrayOf(InputFilter.LengthFilter(48))
            setText(current)
            selectAll()
        }
        val status = TextView(context).apply {
            setTextColor(Color.rgb(186, 206, 228))
            textSize = 14f
            text = "搜索时发送城市名。选定后，天气卡片按该城市的中心坐标联网更新。"
        }
        val credits = TextView(context).apply {
            textSize = 13f
            setPadding(0, pad / 2, 0, 0)
            setLinkTextColor(Color.rgb(148, 205, 255))
            movementMethod = LinkMovementMethod.getInstance()
            text = Html.fromHtml(
                """天气由 <a href="https://open-meteo.com/">Open-Meteo</a> 提供，温度取整。""" +
                    """地名来自 <a href="https://www.geonames.org/">GeoNames</a>。""" +
                    """<a href="https://creativecommons.org/licenses/by/4.0/">CC BY 4.0</a>""",
                Html.FROM_HTML_MODE_COMPACT,
            )
        }
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(field)
            addView(status)
            addView(credits)
        }
        builder.setTitle("天气城市")
            .setView(ScrollView(context).apply { addView(body) })
            .setNegativeButton("取消", null)
            .setPositiveButton("搜索", null)
        if (current.isNotEmpty()) builder.setNeutralButton("清除城市") { _, _ -> onSelect(null) }
        val dialog = builder.show()
        val search = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        field.setOnEditorActionListener { _, action, _ ->
            action == EditorInfo.IME_ACTION_SEARCH && search.isEnabled && search.performClick()
        }
        search.setOnClickListener {
            val query = weatherSearchTerm(field.text.toString())
            if (query.length < 2) {
                field.error = "请至少输入两个字"
                return@setOnClickListener
            }
            search.isEnabled = false
            field.isEnabled = false
            status.text = "正在查找城市…"
            val app = activity.applicationContext
            Bg.run("weather-city") {
                val cities = runCatching { WidgetWeather.search(app, query) }.getOrNull()
                activity.runOnUiThread {
                    if (!dialog.isShowing || activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    search.isEnabled = true
                    field.isEnabled = true
                    when {
                        cities == null -> status.text = "暂时无法连接天气服务，请检查网络后重试。"
                        cities.isEmpty() -> status.text = "没找到这座城市，试试简称或拼音。"
                        else -> {
                            status.text = "请选择城市所在的地区。"
                            AlertDialog.Builder(activity, R.style.PhoneDiagnosticDialog)
                                .setTitle("选择天气城市")
                                .setItems(cities.map { it.label }.toTypedArray()) { _, index ->
                                    dialog.dismiss()
                                    onSelect(cities[index])
                                }
                                .setNegativeButton("重新搜索", null)
                                .show()
                        }
                    }
                }
            }
        }
    }
}
