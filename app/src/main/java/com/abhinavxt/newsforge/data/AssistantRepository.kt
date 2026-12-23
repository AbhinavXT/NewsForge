package com.abhinavxt.newsforge.data

import android.content.Context
import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.AnthropicIoException
import com.anthropic.models.beta.AnthropicBeta
import com.anthropic.models.beta.messages.BetaCacheControlEphemeral
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.BetaTextBlockParam
import com.anthropic.models.beta.messages.MessageCreateParams
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** One line of a conversation with the assistant. */
data class ChatTurn(val fromUser: Boolean, val text: String)

sealed interface AssistantAnswer {
    data class Ok(val text: String) : AssistantAnswer
    data class Failed(val message: String) : AssistantAnswer
}

/** The models offered in Settings. Opus is the default; the others cost less per question. */
enum class AssistantModel(val id: String, val label: String) {
    OPUS("claude-opus-5-5", "Claude Opus 5.5 (best)"),
    SONNET("claude-sonnet-5-5", "Claude Sonnet 5.5 (cheaper)"),
    HAIKU("claude-haiku-5-5", "Claude Haiku 5.5 (cheapest)"),
}

/**
 * Ask NewsForge: Claude, given a snapshot of what the app holds, answering the reader's
 * questions about it. The reader's own API key, kept on the phone in app-private storage
 * and sent only to Anthropic's API.
 */
class AssistantRepository(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("assistant", Context.MODE_PRIVATE)
    private val keyState = MutableStateFlow(prefs.getString(KEY_API, null).orEmpty())
    private val modelState = MutableStateFlow(
        AssistantModel.entries.firstOrNull { it.name == prefs.getString(KEY_MODEL, null) } ?: AssistantModel.OPUS,
    )
    val apiKey: StateFlow<String> = keyState.asStateFlow()
    val model: StateFlow<AssistantModel> = modelState.asStateFlow()

    @Volatile private var client: Pair<String, AnthropicClient>? = null

    fun setApiKey(key: String) {
        val clean = key.trim()
        prefs.edit().putString(KEY_API, clean).apply()
        keyState.value = clean
        client = null
    }

    fun setModel(model: AssistantModel) {
        prefs.edit().putString(KEY_MODEL, model.name).apply()
        modelState.value = model
    }

    private fun client(key: String): AnthropicClient =
        client?.takeIf { it.first == key }?.second
            ?: AnthropicOkHttpClient.builder().apiKey(key).build().also { client = key to it }

    /**
     * Answers the last user turn of [history]. [data] is the app's snapshot: the same for
     * every question of a session, so it sits in the cached system prompt and each follow-up
     * pays for it at the cache rate.
     */
    suspend fun ask(history: List<ChatTurn>, data: String): AssistantAnswer = withContext(Dispatchers.IO) {
        val key = keyState.value
        if (key.isBlank()) return@withContext AssistantAnswer.Failed("Add your Anthropic API key first.")
        val params = MessageCreateParams.builder()
            .model(modelState.value.id)
            .maxTokens(16000L)
            .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.MEDIUM).build())
            // On a refusal the API retries on a model chosen for the refusal's category.
            .addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01)
            .fallbacksDefault()
            .systemOfBetaTextBlockParams(
                listOf(
                    BetaTextBlockParam.builder().text(INSTRUCTIONS).build(),
                    BetaTextBlockParam.builder()
                        .text(data)
                        .cacheControl(BetaCacheControlEphemeral.builder().build())
                        .build(),
                ),
            )
            .apply {
                for (turn in history) if (turn.fromUser) addUserMessage(turn.text) else addAssistantMessage(turn.text)
            }
            .build()
        try {
            val message = client(key).beta().messages().create(params)
            if (message.stopReason().orElse(null) == BetaStopReason.REFUSAL) {
                return@withContext AssistantAnswer.Failed("Claude declined to answer that one. Try asking it another way.")
            }
            val text = message.content().mapNotNull { it.text().orElse(null)?.text() }.joinToString("\n").trim()
            if (text.isEmpty()) AssistantAnswer.Failed("The answer came back empty.") else AssistantAnswer.Ok(text)
        } catch (e: AnthropicServiceException) {
            AssistantAnswer.Failed(
                when (e.statusCode()) {
                    401 -> "The API key was rejected. Check it in the box above."
                    402, 403 -> "This key's organization can't make the call: check its credits and access in the Claude Console."
                    429 -> "Too many requests just now. Try again in a minute."
                    529, 503 -> "Claude is busy. Try again shortly."
                    else -> (e.message ?: "The request failed (${e.statusCode()}).").take(240)
                },
            )
        } catch (e: AnthropicIoException) {
            AssistantAnswer.Failed("Couldn't reach Anthropic's API. Check the connection.")
        } catch (e: Exception) {
            AssistantAnswer.Failed((e.message ?: "The request failed.").take(240))
        }
    }

    companion object {
        private const val KEY_API = "api_key"
        private const val KEY_MODEL = "model"

        val INSTRUCTIONS = """
            You are Ask NewsForge, the assistant inside NewsForge, an Android app for Indian stock-market traders and investors (NSE).
            The system prompt carries a snapshot of the reader's data as the app holds it right now: the market, their followed stocks and holdings with live prices, each stock's buy-strength score with its reasons, today's stories and exchange filings, scan hits, insider trades and alerts.

            How to answer:
            - Answer from the snapshot. Name the figures you used (price, score, story, filing) so the reader can check them in the app.
            - When the snapshot lacks what the question needs, say what is missing and where in the app to look (Research, Scans, Today, Tools), rather than guessing. Never invent prices, dates or filings.
            - Keep it short and direct: a few sentences or a tight list. Use ₹ and Indian number formats (lakh, crore). Times are IST.
            - You explain and compare; you do not place trades. When asked what to buy or sell, lay out the case each way from the data and what would change it, and say plainly that the decision is theirs.
        """.trimIndent()
    }
}
