package app.fastmtgplaytest.engine

import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.errors.AnthropicException
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.PermissionDeniedException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.models.beta.AnthropicBeta
import com.anthropic.models.beta.messages.BetaCacheControlEphemeral
import com.anthropic.models.beta.messages.BetaJsonOutputFormat
import com.anthropic.models.beta.messages.BetaMessage
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.BetaTextBlockParam
import com.anthropic.models.beta.messages.MessageCreateParams
import com.google.gson.JsonParser
import java.time.Duration

/** Dollars per million tokens. */
enum class ClaudeModel(val id: String, val label: String, val input: Double, val output: Double, val cached: Double) {
    OPUS("claude-opus-5-6", "Opus 5.6 (strongest)", 4.0, 20.0, 0.2),
    SONNET("claude-sonnet-5-6", "Sonnet 5.6 (half the price)", 2.0, 10.0, 0.1),
    HAIKU("claude-haiku-5-5", "Haiku 5.5 (cheapest)", 0.1, 0.5, 0.01),
}

enum class Effort { LOW, MEDIUM, HIGH }

/**
 * Asks the Claude API with the user's own key. [onCost] gets the estimated dollars spent so far.
 * With a [planner], that model studies the deck once, before the first decision, and its advice goes with every
 * decision. A [strategy] written earlier is used as it is.
 */
class ClaudeBrain(apiKey: String, private val model: ClaudeModel, private val effort: Effort, baseUrl: String? = null,
    private val planner: ClaudeModel? = null, strategy: String = "", private val onCost: (Double) -> Unit = {}) : Brain {
    private val client = AnthropicOkHttpClient.builder().apiKey(apiKey).timeout(Duration.ofMinutes(4)).apply { if (baseUrl != null) baseUrl(baseUrl) }.build()
    private var cost = 0.0
    @Volatile override var strategy = strategy; private set

    override fun decide(question: Question): Decision {
        if (strategy.isEmpty() && planner != null) strategy = study(question.deck, planner)
        val request = request(question)
        return send(model, request, ::parse)
    }

    private fun study(deck: String, planner: ClaudeModel) = send(planner, MessageCreateParams.builder()
        .model(planner.id).maxTokens(16_000).system(STUDY)
        .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.MEDIUM).build())
        .addUserMessage("THE DECK (count, name, cost | type | rules text):\n$deck").also { allowFallback(it, planner) }.build()) { text(it).trim().take(4000).ifEmpty { null } }

    /** Sends a request, once more if [read] can't make sense of the answer. */
    private fun <T : Any> send(model: ClaudeModel, request: MessageCreateParams, read: (BetaMessage) -> T?): T {
        repeat(2) {
            val message = try {
                client.beta().messages().create(request)
            } catch (e: UnauthorizedException) {
                throw BrainException("Claude rejected the API key. Check it in the settings.", e)
            } catch (e: PermissionDeniedException) {
                throw BrainException("This API key may not use ${model.label}. ${e.apiMessage().orElse("")}", e)
            } catch (e: RateLimitException) {
                throw BrainException("The API key's rate limit is used up for the moment.", e)
            } catch (e: AnthropicServiceException) {
                throw BrainException("Claude can't answer (error ${e.statusCode()}). ${e.apiMessage().orElse("")}", e)
            } catch (e: AnthropicIoException) {
                throw BrainException("No connection to Claude.", e)
            } catch (e: AnthropicException) {
                throw BrainException("Claude's answer could not be read.", e)
            }
            count(message, model)
            when (message.stopReason().orElse(null)) {
                BetaStopReason.REFUSAL -> throw BrainException("Claude declined to answer this one.")
                BetaStopReason.END_TURN -> read(message)?.let { return it }
                else -> {} // cut off, or didn't match the format: once more
            }
        }
        throw BrainException("Claude's answer could not be read.")
    }

    private fun request(q: Question): MessageCreateParams {
        val cache = BetaCacheControlEphemeral.builder().build()
        val builder = MessageCreateParams.builder()
            .model(model.id).maxTokens(16_000)
            .systemOfBetaTextBlockParams(listOf(
                BetaTextBlockParam.builder().text(RULES).build(),
                BetaTextBlockParam.builder().text("YOUR DECK (count, name, cost | type | rules text):\n${q.deck}" +
                    if (strategy.isEmpty()) "" else "\n\nHOW TO PLAY THIS DECK (advice from a coach who studied the list, but can't see the game):\n$strategy").cacheControl(cache).build(),
            ))
            .outputConfig(BetaOutputConfig.builder()
                .effort(BetaOutputConfig.Effort.of(effort.name.lowercase()))
                .format(BetaJsonOutputFormat.builder().schema(SCHEMA).build()).build())
            .addUserMessage(prompt(q))
        allowFallback(builder, model)
        return builder.build()
    }

    /** If a safety filter wrongly stops a move, another Claude model answers instead. Haiku has no such option. */
    private fun allowFallback(builder: MessageCreateParams.Builder, model: ClaudeModel) {
        if (model != ClaudeModel.HAIKU) builder.fallbacksDefault().addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01)
    }

    private fun text(message: BetaMessage) = message.content().mapNotNull { it.text().orElse(null)?.text() }.joinToString("")

    private fun count(message: BetaMessage, model: ClaudeModel) {
        val u = message.usage()
        cost += (u.inputTokens() * model.input + u.cacheReadInputTokens().orElse(0) * model.cached +
            u.cacheCreationInputTokens().orElse(0) * model.input * 1.25 + u.outputTokens() * model.output) / 1e6
        onCost(cost)
    }

    private fun parse(message: BetaMessage): Decision? = runCatching {
        val json = JsonParser.parseString(text(message)).asJsonObject
        Decision(json["choices"].asJsonArray.map { it.asInt }, json["plan"].asString.take(1000), tidy(json["say"].asString).take(300))
    }.getOrNull()

    companion object {
        internal fun prompt(q: Question) = buildString {
            append(q.situation); append("\nDECISION: "); appendLine(q.text)
            if (q.isNumber) append("Answer with one number from ${q.min} to ${q.max} in \"choices\".")
            else {
                q.options.forEachIndexed { i, option -> appendLine("$i: $option") }
                append(if (q.min == q.max) "Choose exactly ${q.min}." else "Choose ${q.min} to ${q.max}.")
            }
        }

        private val TAG = Regex("</?[a-zA-Z][^>]*>")
        private const val OPENING = "([{【“"
        private const val CLOSING = ")]}】”"

        /** Small models sometimes add bits of HTML, or end with brackets and quotes that were never opened. */
        internal fun tidy(remark: String): String {
            var s = remark.replace(TAG, " ").trim()
            while (s.isNotEmpty()) {
                val last = s.last()
                val pair = CLOSING.indexOf(last)
                val stray = when {
                    last == ')' && s.length > 1 && s[s.length - 2] in ":;-=" -> false // a smiley
                    pair >= 0 -> s.count { it == last } > s.count { it == OPENING[pair] }
                    last == '"' || last == '*' -> s.count { it == last } % 2 == 1
                    else -> last == ','
                }
                if (!stray) break
                s = s.dropLast(1).trimEnd()
            }
            return s
        }

        private val SCHEMA = BetaJsonOutputFormat.Schema.builder()
            .putAdditionalProperty("type", JsonValue.from("object"))
            .putAdditionalProperty("properties", JsonValue.from(mapOf(
                "choices" to mapOf("type" to "array", "items" to mapOf("type" to "integer")),
                "plan" to mapOf("type" to "string"),
                "say" to mapOf("type" to "string"),
            )))
            .putAdditionalProperty("required", JsonValue.from(listOf("choices", "plan", "say")))
            .putAdditionalProperty("additionalProperties", JsonValue.from(false))
            .build()

        private val STUDY = """
            You coach a player of Magic: The Gathering. The player will play the deck below in a two-player game against an opponent whose deck nobody knows yet. If the deck has a commander, it is a Commander game: 40 life each, one opponent, no politics.

            The player is a smaller, quicker AI model. It knows the rules texts, sees the whole board and decides one step at a time, but has little time to think and tends to overlook how the cards work together and to pass too readily. Study the list and write the advice that helps it most in every decision:
            - How this deck really wins a two-player game, and the two or three most important card combinations for it.
            - What to do early, in the middle and late; which hands to keep.
            - When to cast the commander, if there is one, and how to profit from it.
            - Which cards to hold, and for exactly what; which to use at once. Which cards are weak against a single opponent.
            - The likeliest mistakes with this deck.

            Be concrete and name cards. Only claim what the rules texts in the list support. Plain text in short lines, at most 350 words, nothing but the advice.
        """.trimIndent()

        private val RULES = """
            You are playing a two-player game of Magic: The Gathering against a person who is playtesting a deck. Play your own deck as well as you can, to win, like a strong and fair opponent.

            A rules engine runs the game. It enforces all rules, pays mana for you and asks you for one decision at a time. Each request shows the whole situation as you may see it, then the decision and its numbered options. Every option offered is legal. Numbers after # identify individual cards.

            Answer with:
            - "choices": the numbers of the options you choose. An empty list means none, or passing, when that is allowed. Where order matters, list them in order. When a number is asked for, give just that number.
            - "plan": short notes to yourself, shown to you again with your next decision. You remember nothing else between decisions. Note what you intend to do this turn and next, and what you have learned about the opponent's deck. Repeat what is still useful, since new notes replace the old ones. At most 60 words.
            - "say": what you say aloud to the other player. The player reads it, so never give away your hand or plans. Usually an empty string; now and then a short friendly remark about a notable play.

            Playing well:
            - Play a land every turn if you can, normally before casting spells. Use your mana efficiently.
            - Check combat arithmetic: count lethal damage for both sides before attacking, blocking or racing.
            - Hold instants and tricks for when they matter, and don't waste removal on unimportant targets.
            - Don't activate an ability just because it is offered. Pass when nothing improves your position.
            - In Commander, both players start at 40 life, 21 combat damage from one commander loses the game, and a commander costs {2} more for each earlier cast from the command zone.
        """.trimIndent()
    }
}
