package io.github.shaonialife.cardeck.launcher

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.TextView
import io.github.shaonialife.cardeck.R

/** Only visible when the selected provider closes on the projection's dedicated map display. */
class MapBackdropActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!ownsMapDisplay()) {
            finishAndRemoveTask()
            return
        }
        setContentView(TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 16f
            setTextColor(getColor(R.color.car_text))
            setBackgroundColor(getColor(R.color.car_surface))
            setText(R.string.car_map_wait)
        })
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        if (!ownsMapDisplay()) finishAndRemoveTask()
    }

    private fun ownsMapDisplay(): Boolean {
        val id = display?.displayId ?: return false
        return id > 0 && id == VirtualLauncher.mapDisplayId &&
            VirtualLauncher.isCurrentSession(intent.getLongExtra("mapSession", -1L))
    }
}
