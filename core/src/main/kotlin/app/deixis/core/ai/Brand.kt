package app.deixis.core.ai

/** Чья нейросеть отвечает: определяется по названию модели, затем по адресу. Значок свой (буква и цвет), без логотипов фирм. */
data class Brand(val name: String, val letter: Char, val rgb: Int)

object Brands {
    private val byModel = listOf(
        "claude" to Brand("Claude", 'C', 0xD97757), "gemini" to Brand("Gemini", 'G', 0x4285F4), "gpt" to Brand("ChatGPT", 'G', 0x10A37F),
        "grok" to Brand("Grok", 'X', 0x8A8A8A), "deepseek" to Brand("DeepSeek", 'D', 0x4D6BFE), "mistral" to Brand("Mistral", 'M', 0xFA520F),
        "llama" to Brand("Llama", 'L', 0x0668E1), "qwen" to Brand("Qwen", 'Q', 0x7B5CFA),
    )
    private val byHost = listOf(
        "anthropic" to byModel[0].second, "googleapis" to byModel[1].second, "openai" to byModel[2].second,
        "x.ai" to byModel[3].second, "deepseek" to byModel[4].second, "mistral" to byModel[5].second,
    )

    fun of(model: String, url: String): Brand {
        val m = model.lowercase()
        // У OpenRouter название вида «фирма/модель»: берётся модель после косой черты, иначе вся строка.
        val tail = m.substringAfterLast('/')
        byModel.firstOrNull { tail.contains(it.first) || (it.first == "gpt" && Regex("^o[1-4]\\b").containsMatchIn(tail)) }?.let { return it.second }
        val host = url.lowercase().substringAfter("://").substringBefore('/')
        byHost.firstOrNull { host.contains(it.first) }?.let { return it.second }
        val site = host.removePrefix("api.").substringBefore('.').ifEmpty { "AI" }
        return Brand(site.replaceFirstChar { it.uppercase() }, site.first().uppercaseChar(), 0x6B7280)
    }
}
