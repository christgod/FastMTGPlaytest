package app.fastmtgplaytest.engine

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress

/** Runs against a local stand-in for the API: no key, no cost. */
class ClaudeBrainTest {
    private val requests = mutableListOf<Pair<JsonObject, Map<String, String>>>()
    private val answers = ArrayDeque<Pair<Int, String>>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            requests += JsonParser.parseString(ex.requestBody.reader().readText()).asJsonObject to ex.requestHeaders.mapKeys { it.key.lowercase() }.mapValues { it.value.joinToString() }
            val (status, body) = answers.removeFirst()
            ex.responseHeaders.add("content-type", "application/json"); ex.responseHeaders.add("x-should-retry", "false")
            ex.sendResponseHeaders(status, body.toByteArray().size.toLong()); ex.responseBody.use { it.write(body.toByteArray()) }
        }
        start()
    }
    @After fun stop() = server.stop(0)

    private fun message(text: String, stop: String = "end_turn") = 200 to """{"id":"msg_1","type":"message","role":"assistant","model":"claude-opus-5-6","stop_reason":"$stop","stop_sequence":null,
        "content":[{"type":"thinking","thinking":"","signature":"x"},{"type":"text","text":${com.google.gson.Gson().toJson(text)}}],
        "usage":{"input_tokens":1000,"output_tokens":100,"cache_read_input_tokens":10000,"cache_creation_input_tokens":0}}"""

    private val question = Question("4 Shock", "Turn 3.", "Choose one action.", listOf("Cast Shock", "Play Mountain"), 0, 2)
    private var cost = 0.0
    private fun brain(model: ClaudeModel = ClaudeModel.OPUS) = ClaudeBrain("test-key", model, Effort.LOW, "http://127.0.0.1:${server.address.port}") { cost = it }

    @Test fun sendsAndReads() {
        answers += message("""{"choices":[1,0],"plan":"burn","say":"Hi"}""")
        assertEquals(Decision(listOf(1, 0), "burn", "Hi"), brain().decide(question))
        val (body, headers) = requests.single()
        assertEquals("claude-opus-5-6", body["model"].asString)
        assertEquals("low", body["output_config"].asJsonObject["effort"].asString)
        assertEquals("json_schema", body["output_config"].asJsonObject["format"].asJsonObject["type"].asString)
        assertEquals("default", body["fallbacks"].asString)
        assertTrue("server-side-fallback-2026-07-01" in headers.getValue("anthropic-beta"))
        assertNotNull(body["system"].asJsonArray[1].asJsonObject["cache_control"])
        assertTrue("$headers", "test-key" in headers.toString())
        assertEquals((1000 * 4 + 10000 * .2 + 100 * 20) / 1e6, cost, 1e-9)
    }

    @Test fun haikuHasNoFallbacks() {
        answers += message("""{"choices":[],"plan":"","say":""}""")
        brain(ClaudeModel.HAIKU).decide(question)
        assertNull(requests.single().first["fallbacks"])
    }

    @Test fun studiesTheDeckOnce() {
        answers += message("Burn them."); repeat(2) { answers += message("""{"choices":[0],"plan":"","say":""}""") }
        val brain = ClaudeBrain("test-key", ClaudeModel.HAIKU, Effort.MEDIUM, "http://127.0.0.1:${server.address.port}", planner = ClaudeModel.OPUS) { cost = it }
        repeat(2) { brain.decide(question) }
        assertEquals("Burn them.", brain.strategy)
        val bodies = requests.map { it.first }
        assertEquals(listOf("claude-opus-5-6", "claude-haiku-5-5", "claude-haiku-5-5"), bodies.map { it["model"].asString })
        assertTrue("4 Shock" in bodies[0]["messages"].toString())
        assertNull(bodies[0]["output_config"].asJsonObject["format"])
        for (b in bodies.drop(1)) assertTrue(b["system"].asJsonArray[1].asJsonObject["text"].asString.let { "4 Shock" in it && it.endsWith("Burn them.") })
        assertEquals((1000 * 4 + 10000 * .2 + 100 * 20 + 2 * (1000 * .1 + 10000 * .01 + 100 * .5)) / 1e6, cost, 1e-9)
    }

    @Test fun retriesUnreadableAnswersOnce() {
        answers += message("""{"choices":[1""", "max_tokens"); answers += message("""{"choices":[1],"plan":"","say":""}""")
        assertEquals(listOf(1), brain().decide(question).choices)
    }

    @Test fun explainsErrors() {
        fun messageOf(answer: Pair<Int, String>) = assertThrows(BrainException::class.java) { answers += answer; brain().decide(question) }.message!!
        fun error(type: String) = """{"type":"error","error":{"type":"$type","message":"details"}}"""
        assertTrue("API key" in messageOf(401 to error("authentication_error")))
        assertTrue("rate limit" in messageOf(429 to error("rate_limit_error")))
        assertTrue("details" in messageOf(400 to error("invalid_request_error")))
        assertTrue("declined" in messageOf(message("", "refusal")))
        server.stop(0)
        assertTrue("connection" in assertThrows(BrainException::class.java) { brain().decide(question) }.message!!)
    }
}
