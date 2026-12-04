package app.deixis.core.ai

import kotlin.test.Test
import kotlin.test.assertEquals

class BrandTest {
    @Test fun modelWins() {
        assertEquals("Claude", Brands.of("claude-sonnet-5-5", "https://openrouter.ai/api/v1").name)
        assertEquals("ChatGPT", Brands.of("openai/gpt-5", "https://openrouter.ai/api/v1").name)
        assertEquals("ChatGPT", Brands.of("o3", "https://api.openai.com/v1").name)
    }
    @Test fun hostThenSite() {
        assertEquals("Mistral", Brands.of("my-model", "https://api.mistral.ai/v1").name)
        assertEquals("Example", Brands.of("x1", "https://api.example.com/v1").name)
    }
}
