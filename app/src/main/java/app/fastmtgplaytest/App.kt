package app.fastmtgplaytest

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import app.fastmtgplaytest.engine.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Everything that outlives a screen. One per process, so a running game survives leaving the app. */
class App private constructor(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val settings = Settings(context)
    private val store = DeckStore(File(context.filesDir, "decks"))

    var decks by mutableStateOf(store.all()); private set
    /** Decklists as the rules engine understands them, filled in as they are read. */
    val parsed = mutableStateMapOf<DeckList, ParsedDeck>()
    /** The Commander precons that can be added, null until they are read. */
    var precons by mutableStateOf<List<Precon>?>(null); private set
    var ready by mutableStateOf(false); private set
    var startError by mutableStateOf<String?>(null); private set
    var duel by mutableStateOf<Duel?>(null); private set
    var series by mutableStateOf<Series?>(null); private set
    private var again: () -> Unit = {}
    var starting by mutableStateOf(false); private set

    init {
        scope.launch {
            try {
                withContext(Dispatchers.Default) {
                    val dir = File(context.filesDir, "forge")
                    Engine.unpack({ context.assets.open("forge-data.zip") }, dir, BuildConfig.VERSION_CODE.toString())
                    Engine.start(dir)
                }
                Engine.setAutoPass(settings.autoPass)
                ready = true
                decks.forEach { parse(it) }
                precons = withContext(Dispatchers.Default) { Precons.load(File(context.filesDir, "forge")) }
            } catch (e: Throwable) {
                android.util.Log.e("Playtest", "start failed", e)
                startError = e.toString()
            }
        }
    }

    private suspend fun parse(deck: DeckList): ParsedDeck = parsed[deck] ?: withContext(Dispatchers.Default) { DeckParser.parse(deck.text) }.also { parsed[deck] = it }

    /** Saves [deck], replacing the one called [oldName] if it was renamed. */
    fun save(deck: DeckList, oldName: String?) {
        if (oldName != null && oldName != deck.name) store.delete(oldName)
        store.save(deck)
        decks = store.all()
        if (ready) scope.launch { parse(deck) }
    }

    fun delete(deck: DeckList) { store.delete(deck.name); decks = store.all() }

    fun start(yours: DeckList, theirs: DeckList, commander: Boolean, claude: Boolean) {
        if (starting) return
        starting = true
        scope.launch {
            try {
                val a = parse(yours).toForge(yours.name, commander); val b = parse(theirs).toForge(theirs.name, commander)
                duel?.close()
                lateinit var table: Table
                val opponent = if (claude) Opponent.Claude(ClaudeBrain(settings.apiKey, settings.model, settings.effort, planner = ClaudeModel.OPUS.takeIf { settings.planFirst }) { cost -> table.showCost(cost) }) else Opponent.ForgeAi
                duel = withContext(Dispatchers.Default) { Duel.start(a, b, commander, opponent) { table = it } }
            } catch (e: Exception) {
                android.util.Log.e("Playtest", "game failed to start", e)
                startError = e.toString()
            } finally { starting = false }
        }
    }

    /** Two computer players; [claude] says for each side whether Claude plays it. */
    fun startSeries(decks: List<DeckList>, claude: List<Boolean>, commander: Boolean, games: Int, budget: Double) {
        if (starting) return
        starting = true
        again = { startSeries(decks, claude, commander, games, budget) }
        scope.launch {
            try {
                lateinit var next: Series
                val sides = decks.mapIndexed { i, deck ->
                    Side(deck.name, parse(deck), if (claude[i]) ClaudeBrain(settings.apiKey, settings.model, settings.effort) { cost -> next.spent(i, cost) } else null)
                }
                next = Series(sides, commander, games, budget)
                series?.stop()
                series = next
                next.start()
            } finally { starting = false }
        }
    }
    fun seriesAgain() = again()
    fun leaveSeries() { series?.stop(); series = null }

    fun leave() { duel?.close(); duel = null }

    companion object {
        @Volatile private var instance: App? = null
        fun get(context: Context) = instance ?: synchronized(this) { instance ?: App(context.applicationContext).also { instance = it } }
    }
}

class Settings(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("settings", 0)

    var model by mutableStateOf(runCatching { ClaudeModel.valueOf(prefs.getString("model", "")!!) }.getOrDefault(ClaudeModel.OPUS)); private set
    var effort by mutableStateOf(runCatching { Effort.valueOf(prefs.getString("effort", "")!!) }.getOrDefault(Effort.LOW)); private set
    var autoPass by mutableStateOf(prefs.getBoolean("autoPass", true)); private set
    /** Whether Opus studies Claude's deck before a game. */
    var planFirst by mutableStateOf(prefs.getBoolean("planFirst", true)); private set
    var hasKey by mutableStateOf(prefs.contains("key")); private set

    fun chooseModel(value: ClaudeModel) { model = value; prefs.edit { putString("model", value.name) } }
    fun chooseEffort(value: Effort) { effort = value; prefs.edit { putString("effort", value.name) } }
    fun chooseAutoPass(on: Boolean) { autoPass = on; prefs.edit { putBoolean("autoPass", on) }; if (Engine.ready) Engine.setAutoPass(on) }

    fun choosePlanFirst(on: Boolean) { planFirst = on; prefs.edit { putBoolean("planFirst", on) } }

    /** The last choices on the start screen. */
    fun remember(name: String, value: String) = prefs.edit { putString("last.$name", value) }
    fun last(name: String): String? = prefs.getString("last.$name", null)

    /** Stored encrypted; the encryption key can't leave the phone's key store. */
    var apiKey: String
        get() = runCatching {
            val (iv, data) = prefs.getString("key", null)!!.split(" ").map { Base64.decode(it, Base64.NO_WRAP) }
            String(Cipher.getInstance(CIPHER).apply { init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, iv)) }.doFinal(data))
        }.getOrDefault("")
        set(value) {
            if (value.isBlank()) prefs.edit { remove("key") }
            else {
                val cipher = Cipher.getInstance(CIPHER).apply { init(Cipher.ENCRYPT_MODE, secret()) }
                val data = cipher.doFinal(value.trim().toByteArray())
                prefs.edit { putString("key", listOf(cipher.iv, data).joinToString(" ") { Base64.encodeToString(it, Base64.NO_WRAP) }) }
            }
            hasKey = value.isNotBlank()
        }

    private fun secret(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("api", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("api", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    private companion object { const val CIPHER = "AES/GCM/NoPadding" }
}
