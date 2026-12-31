package app.fastmtgplaytest

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.fastmtgplaytest.engine.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.ServerSocket
import kotlin.concurrent.thread

/** Runs on a phone, against the shrunk release build. Uses no API key and costs nothing. */
@RunWith(AndroidJUnit4::class)
class DeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun log(text: String) { Log.i("DeviceTest", text) }

    @Before fun start() {
        val dir = File(context.cacheDir, "devicetest")
        val t0 = System.nanoTime()
        if (!Engine.ready) Engine.unpack({ context.assets.open("forge-data.zip") }, dir, "test")
        val t1 = System.nanoTime()
        val fresh = !Engine.ready
        Engine.start(dir)
        TestDecks.skipPauses()
        if (fresh) log("unpack ${(t1 - t0) / 1000000} ms, start ${(System.nanoTime() - t1) / 1000000} ms")
    }

    private fun play(a: String, b: String, commander: Boolean, opponent: Opponent) {
        val t = System.nanoTime()
        val duel = Duel.start(DeckParser.parse(a).toForge("a", commander), DeckParser.parse(b).toForge("b", commander), commander, opponent)
        val end = AutoUser(duel, 60).play()
        val run = Runtime.getRuntime()
        log("turn ${end.turn} ${end.result} after ${(System.nanoTime() - t) / 1000000} ms, heap ${(run.totalMemory() - run.freeMemory()) shr 20} of ${run.maxMemory() shr 20} MB")
        assertNull(end.crash, end.crash)
        assertTrue("turn ${end.turn}: ${end.prompt}", end.result != null || end.turn > 8)
        duel.close()
    }

    @Test fun commanderAgainstForgeAi() = play(TestDecks.GREEN_COMMANDER, TestDecks.GREEN_COMMANDER, true, Opponent.ForgeAi)
    @Test fun normalAgainstClaude() = play(TestDecks.BLUE, TestDecks.RED, false, Opponent.Claude(FakeClaude()))

    @Test fun statistics() {
        val stats = DeckStats.of(DeckParser.parse(TestDecks.GREEN_COMMANDER))
        log("$stats"); assertEquals(100, stats.cards); assertEquals(80, stats.lands)
    }

    @Test fun readsClaudesAnswer() {
        val body = """{"id":"msg_1","type":"message","role":"assistant","model":"claude-opus-5-6","stop_reason":"end_turn","stop_sequence":null,"content":[{"type":"text","text":"{\"choices\":[1],\"plan\":\"p\",\"say\":\"\"}"}],"usage":{"input_tokens":1000,"output_tokens":100}}"""
        val server = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        thread {
            server.accept().use { s ->
                val input = s.getInputStream().buffered(); val head = StringBuilder()
                while (!head.endsWith("\r\n\r\n")) head.append(input.read().toChar())
                repeat(Regex("(?i)content-length: (\\d+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0) { input.read() }
                s.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
            }
        }
        var cost = 0.0
        val answer = ClaudeBrain("test", ClaudeModel.OPUS, Effort.LOW, "http://127.0.0.1:${server.localPort}") { cost = it }
            .decide(Question("deck", "situation", "text", listOf("a", "b"), 1, 1))
        assertEquals(Decision(listOf(1), "p", ""), answer); assertEquals(0.006, cost, 1e-9)
    }

    @Test fun explainsAWrongKey() {
        val e = assertThrows(BrainException::class.java) { ClaudeBrain("not-a-key", ClaudeModel.OPUS, Effort.LOW).decide(Question("deck", "situation", "text", listOf("a", "b"), 1, 1)) }
        log("wrong key: ${e.message}"); assertTrue(e.message!!, "API key" in e.message!!)
    }

    @Test fun storesTheKeyEncrypted() {
        val settings = Settings(context)
        if (settings.hasKey) return // never touch a real key
        settings.apiKey = " test-key "
        assertEquals("test-key", Settings(context).apiKey)
        assertFalse(context.getSharedPreferences("settings", 0).getString("key", "")!!.contains("test"))
        settings.apiKey = ""; assertFalse(Settings(context).hasKey)
    }

    @Test fun downloadsCardImages() = runBlocking {
        val card = CardUi(1, "Lightning Bolt", "", "", "", "", "R", "", false, false, false, false, false, false, false, false, false, false, "", 0, false, false, false)
        for (c in listOf(card, card.copy(name = "Insectile Aberration", back = true), card.copy(name = "Goblin", token = true, stats = "1/1"), card.copy(name = "Fire"))) {
            val image = CardImages.load(context, c); log("${c.name}: ${image?.width}x${image?.height}"); assertNotNull(c.name, image); Thread.sleep(150)
        }
    }
}
