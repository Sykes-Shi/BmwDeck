package io.github.shaonialife.cardeck.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Handler
import android.os.Looper
import java.io.File
import java.util.concurrent.Executors

internal object WidgetAlbum {
    const val LIMIT = 12
    const val FILES = "albumFiles"
    const val SHOW = "showAlbum"
    const val DIGITAL = "digitalClock"
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "widget-photos") }
    private val main = Handler(Looper.getMainLooper())

    fun preferences(context: Context) = context.getSharedPreferences("home_widgets", Context.MODE_PRIVATE)

    fun files(context: Context): List<String> =
        preferences(context).getString(FILES, "").orEmpty().split('|').filter { it.isNotEmpty() }

    fun showing(context: Context) = preferences(context).getBoolean(SHOW, false) && files(context).isNotEmpty()

    fun show(context: Context, album: Boolean) {
        preferences(context).edit().putBoolean(SHOW, album).apply()
    }

    private fun folder(context: Context) = File(context.filesDir, "widget-pictures")

    fun load(context: Context, name: String): Bitmap? = runCatching {
        val source = ImageDecoder.createSource(File(folder(context), name))
        ImageDecoder.decodeBitmap(source) { decoder, _, _ -> decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE }
    }.getOrNull()

    // Only keep display-sized copies of the user's explicit selection. An empty list clears the album.
    fun replace(context: Context, uris: List<Uri>, done: (Boolean) -> Unit) {
        val app = context.applicationContext
        writer.execute {
            val directory = folder(app)
            val staged = mutableListOf<File>()
            val saved = runCatching {
                check(directory.isDirectory || directory.mkdirs())
                require(uris.size <= LIMIT)
                for (uri in uris.distinct()) {
                    val file = File.createTempFile("photo-", ".jpg", directory)
                    staged.add(file)
                    val image = ImageDecoder.decodeBitmap(ImageDecoder.createSource(app.contentResolver, uri)) { decoder, info, _ ->
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        val size = info.size
                        val longest = maxOf(size.width, size.height)
                        if (longest > 1280) {
                            decoder.setTargetSize(maxOf(1, size.width * 1280 / longest), maxOf(1, size.height * 1280 / longest))
                        }
                    }
                    try {
                        file.outputStream().use { check(image.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
                    } finally {
                        image.recycle()
                    }
                }
                val prefs = preferences(app)
                val previous = files(app)
                val wasAlbum = showing(app)
                val ok = prefs.edit().putString(FILES, staged.joinToString("|") { it.name })
                    .putBoolean(SHOW, staged.isNotEmpty()).commit()
                if (!ok) {
                    prefs.edit().putString(FILES, previous.joinToString("|")).putBoolean(SHOW, wasAlbum).apply()
                }
                ok
            }.getOrDefault(false)
            if (saved) directory.listFiles()?.filterNot { it in staged }?.forEach { it.delete() }
            else staged.forEach { it.delete() }
            main.post { done(saved) }
        }
    }
}
