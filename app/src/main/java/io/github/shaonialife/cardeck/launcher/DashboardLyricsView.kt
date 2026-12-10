package io.github.shaonialife.cardeck.launcher

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatTextView

/** Keep the current phrase prominent while leaving the next lines legible in the map split. */
class DashboardLyricsView(context: Context, attrs: AttributeSet) : AppCompatTextView(context, attrs) {
    private var upcomingColor: Int? = null

    fun showExcerpt(excerpt: String?, secondary: Int) {
        visibility = if (excerpt.isNullOrBlank()) GONE else VISIBLE
        val lines = excerpt.orEmpty()
        if (lines.contentEquals(text) && upcomingColor == secondary) return
        upcomingColor = secondary
        val firstEnd = lines.indexOf('\n').let { if (it < 0) lines.length else it }
        text = SpannableString(lines).apply {
            if (firstEnd > 0) setSpan(StyleSpan(Typeface.BOLD), 0, firstEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (firstEnd < lines.length) {
                setSpan(RelativeSizeSpan(0.83f), firstEnd + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(ForegroundColorSpan(secondary), firstEnd + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }
}
