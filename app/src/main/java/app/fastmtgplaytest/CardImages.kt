package app.fastmtgplaytest

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.fastmtgplaytest.engine.CardUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Card pictures from Scryfall, downloaded when first looked at and then kept in the cache. */
object CardImages {
    /** null if there is no picture or no connection. */
    suspend fun load(context: Context, card: CardUi): Bitmap? = withContext(Dispatchers.IO) {
        if (card.hidden) return@withContext null
        val key = URLEncoder.encode(card.name, "UTF-8") + when { card.token -> ".token"; card.back -> ".back"; else -> "" }
        val file = File(File(context.cacheDir, "cards").apply { mkdirs() }, "$key.jpg")
        runCatching {
            if (!file.exists()) {
                val part = File(file.path + ".part")
                download(address(card)) { input -> part.outputStream().use(input::copyTo) }
                part.renameTo(file)
            }
            BitmapFactory.decodeFile(file.path) ?: null.also { file.delete() }
        }.getOrNull()
    }

    private fun address(card: CardUi): String {
        fun encode(s: String) = URLEncoder.encode(s, "UTF-8")
        if (!card.token) return "https://api.scryfall.com/cards/named?format=image&version=normal&exact=${encode(card.name)}" + if (card.back) "&face=back" else ""
        val stats = if ('/' in card.stats && card.stats.all { it.isDigit() || it == '/' }) card.stats.split("/").let { " pow=${it[0]} tou=${it[1]}" } else ""
        for (query in listOf("!\"${card.name}\" t:token$stats", "!\"${card.name}\" t:token").distinct()) runCatching {
            var json = ""
            download("https://api.scryfall.com/cards/search?q=${encode(query)}") { json = it.reader().readText() }
            return org.json.JSONObject(json).getJSONArray("data").getJSONObject(0).getJSONObject("image_uris").getString("normal")
        }
        error("no such token")
    }

    private fun download(address: String, read: (java.io.InputStream) -> Unit) {
        val connection = URL(address).openConnection() as HttpURLConnection
        // Scryfall asks for both headers.
        connection.setRequestProperty("User-Agent", "FastMTGPlaytest/${BuildConfig.VERSION_NAME}")
        connection.setRequestProperty("Accept", "*/*")
        connection.connectTimeout = 10_000; connection.readTimeout = 20_000
        try { connection.inputStream.use(read) } finally { connection.disconnect() }
    }
}
