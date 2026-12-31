package app.fastmtgplaytest.engine

import forge.gamemodes.match.HostedMatch
import forge.gui.FThreads
import forge.gui.GuiBase
import forge.gui.download.GuiDownloadService
import forge.gui.interfaces.IGuiBase
import forge.gui.interfaces.IGuiGame
import forge.gui.interfaces.IProgressBar
import forge.item.PaperCard
import forge.localinstance.properties.ForgePreferences.FPref
import forge.localinstance.skin.FSkinProp
import forge.localinstance.skin.ISkinImage
import forge.model.FModel
import forge.sound.IAudioClip
import forge.sound.IAudioMusic
import forge.util.FSerializableFunction
import forge.util.ImageFetcher
import org.jupnp.UpnpServiceConfiguration
import java.io.File
import java.io.InputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.function.Consumer
import java.util.zip.ZipInputStream

/** Starts Forge once per process. [resDir] is the folder that contains Forge's `res` folder. */
object Engine {
    @Volatile var ready = false
        private set

    /** Called with a description when Forge fails in a way that stops the running game. */
    @Volatile internal var onCrash: ((String) -> Unit)? = null

    /** Unpacks forge-data.zip into [dir], unless that [version] is already there. */
    fun unpack(zip: () -> InputStream, dir: File, version: String) {
        val stamp = File(dir, "version")
        if (stamp.exists() && stamp.readText() == version) return
        File(dir, "res").deleteRecursively()
        ZipInputStream(zip().buffered()).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                val file = File(dir, entry.name)
                if (entry.isDirectory) file.mkdirs()
                else { file.parentFile!!.mkdirs(); file.outputStream().use(input::copyTo) }
            }
        }
        stamp.writeText(version) // last, so an interrupted run starts over
    }

    @Synchronized
    fun start(resDir: File, progress: (Float) -> Unit = {}) {
        if (ready) return
        GuiBase.setInterface(Headless(resDir))
        FModel.initialize(object : IProgressBar {
            private var max = 1000
            override fun setDescription(s0: String?) {}
            override fun setValue(progress0: Int) = progress(progress0.toFloat() / max)
            override fun reset() {}
            override fun setShowETA(b0: Boolean) {}
            override fun setShowCount(b0: Boolean) {}
            override fun setPercentMode(b0: Boolean) {}
            override fun getMaximum() = max
            override fun setMaximum(maximum0: Int) { max = maximum0 }
        }) { prefs ->
            mapOf(
                FPref.PLAYER_NAME to "You",
                FPref.LOAD_CARD_SCRIPTS_LAZILY to "true", // a fraction of the memory
                FPref.DECKGEN_CARDBASED to "false",
                FPref.UI_ENABLE_SOUNDS to "false",
                FPref.UI_ENABLE_MUSIC to "false",
                FPref.UI_RECORD_REPLAYS to "false",
                FPref.UI_MATCHES_PER_GAME to "1",
                FPref.UI_SHOW_ACTIONABLE_HIGHLIGHTS to "true",
                // Ask about cards in libraries, graveyards and so on in a list; only the hand and battlefield are tapped on the table.
                FPref.UI_SELECT_FROM_CARD_DISPLAYS to "false",
                FPref.YIELD_AUTO_PASS_NO_ACTIONS to "true",
                // Simulated copies of the game would call Claude too, and are heavy on a phone.
                FPref.MATCH_AI_FLAT_MONTE_CARLO to "false",
                FPref.UI_CURRENT_AI_PROFILE to "Default",
            ).forEach { (key, value) -> prefs.setPref(key, value) }
            null
        }
        ready = true
    }

    fun setAutoPass(on: Boolean) = FModel.getPreferences().setPref(FPref.YIELD_AUTO_PASS_NO_ACTIONS, on.toString())
}

/** Forge's "GUI thread". Not Android's main thread, so a prompt may block it while the user thinks. */
internal object Edt {
    @Volatile private var thread: Thread? = null
    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "Forge UI").apply { isDaemon = true; thread = this }
    }

    val isCurrent get() = Thread.currentThread() === thread

    fun later(task: () -> Unit) {
        executor.execute { runCatching(task).onFailure { it.printStackTrace() } }
    }

    fun andWait(task: () -> Unit) {
        if (isCurrent) return task()
        val done = CompletableFuture<Unit>()
        executor.execute {
            try { done.complete(task()) } catch (e: Throwable) { done.completeExceptionally(e) }
        }
        done.get()
    }
}

/** Forge asks its host application for much more than we need: only threads and the data folder matter here. */
private class Headless(private val dir: File) : IGuiBase {
    override fun isRunningOnDesktop() = false
    override fun isLibgdxPort() = false
    override fun getCurrentVersion() = "2.0.16"
    override fun getUserAgent() = "FastMTGPlaytest"
    override fun invokeInEdtNow(runnable: Runnable) = runnable.run()
    override fun invokeInEdtLater(runnable: Runnable) = Edt.later(runnable::run)
    override fun invokeInEdtAndWait(proc: Runnable) = Edt.andWait(proc::run)
    override fun runBackgroundTask(message: String?, task: Runnable) = FThreads.invokeInBackgroundThread(task)
    override fun isGuiThread() = Edt.isCurrent
    override fun getAssetsDir() = dir.path + File.separator
    override fun getImageFetcher(): ImageFetcher? = null
    override fun getSkinIcon(skinProp: FSkinProp?): ISkinImage? = null
    override fun getUnskinnedIcon(path: String?): ISkinImage? = null
    override fun getCardArt(card: PaperCard?, backFace: Boolean): ISkinImage? = null
    override fun createLayeredImage(card: PaperCard?, background: FSkinProp?, overlayFilename: String?, opacity: Float): ISkinImage? = null
    override fun clearImageCache() {}
    override fun encodeSymbols(str: String, formatReminderText: Boolean) = str
    override fun getAvatarCount() = 1
    override fun getSleevesCount() = 1
    override fun getScreenScale() = 1f
    override fun preventSystemSleep(preventSleep: Boolean) {}
    override fun download(service: GuiDownloadService?, callback: Consumer<Boolean>?) {}
    override fun copyToClipboard(text: String?) {}
    override fun browseToUrl(url: String?) {}
    override fun showCardList(title: String?, message: String?, list: MutableList<PaperCard>?) {}
    override fun showBoxedProduct(title: String?, message: String?, list: MutableList<PaperCard>?) = false
    override fun showBugReportDialog(title: String?, text: String?, showExitAppBtn: Boolean) {
        System.err.println("Forge problem: $title\n$text")
        Engine.onCrash?.invoke(text.orEmpty())
    }
    override fun showImageDialog(image: ISkinImage?, message: String?, title: String?) {}
    override fun showOptionDialog(message: String?, title: String?, icon: FSkinProp?, options: MutableList<String>?, defaultOption: Int) = defaultOption
    override fun showInputDialog(message: String?, title: String?, icon: FSkinProp?, initialInput: String?, inputOptions: MutableList<String>?, isNumeric: Boolean) = initialInput
    override fun showFileDialog(title: String?, defaultDir: String?): String? = null
    override fun getSaveFile(defaultFile: File?): File? = null
    override fun <T : Any?> order(title: String?, top: String?, remainingObjectsMin: Int, remainingObjectsMax: Int, sourceChoices: MutableList<T>, destChoices: MutableList<T>?): MutableList<T> = sourceChoices
    override fun <T : Any?> getChoices(message: String?, min: Int, max: Int, choices: MutableCollection<T>, selected: MutableCollection<T>?, display: FSerializableFunction<T, String>?): MutableList<T> = choices.take(min.coerceAtLeast(0)).toMutableList()
    override fun chooseCard(title: String?, message: String?, list: MutableList<PaperCard>?): PaperCard? = list?.firstOrNull()
    override fun isSupportedAudioFormat(file: File?) = false
    override fun createAudioClip(filename: String?): IAudioClip? = null
    override fun createAudioMusic(filename: String?): IAudioMusic? = null
    override fun startAltSoundSystem(filename: String?, isSynchronized: Boolean) {}
    override fun showSpellShop() {}
    override fun showBazaar() {}
    override fun getNewGuiGame(): IGuiGame = error("Tables are created by Duel")
    override fun hostMatch() = HostedMatch()
    override fun getUpnpPlatformService(): UpnpServiceConfiguration? = null
    override fun hasNetGame() = false
}
