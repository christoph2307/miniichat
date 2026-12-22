package com.miniichat.data

import com.miniichat.util.tr
import kotlinx.serialization.Serializable

@Serializable
data class ProviderConfig(
    val id: String,
    val name: String,
    val baseUrl: String,
    val apiKey: String,
    val models: List<String> = emptyList(),
    val customHeaders: Map<String, String> = emptyMap(),
    val extraBody: Map<String, String> = emptyMap(),
    /** Models that answered HTTP 400 to a temperature: never send it to them again. */
    val noTemperatureModels: List<String> = emptyList(),
    val createdAt: Long = System.currentTimeMillis()
)

object ProviderPresets {
    data class Preset(
        val name: String,
        val baseUrl: String,
        val sampleModel: String,
        val hint: String
    )

    val all: List<Preset> get() = listOf(
        Preset("OpenAI", "https://api.openai.com/v1", "gpt-4o-mini",
            tr("Official OpenAI API", "Offizielle OpenAI-API")),
        Preset("OpenRouter", "https://openrouter.ai/api/v1", "openrouter/auto",
            tr("Aggregator for OpenAI / Anthropic / Gemini / open-source", "Sammelanbieter für OpenAI / Anthropic / Gemini / Open Source")),
        Preset("DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat",
            "DeepSeek-V3 / R1"),
        Preset("Groq", "https://api.groq.com/openai/v1", "llama-3.1-70b-versatile",
            tr("Fast inference, free tier", "Schnelle Antworten, kostenlose Stufe")),
        Preset("Mistral", "https://api.mistral.ai/v1", "mistral-small-latest",
            tr("Mistral models", "Mistral-Modelle")),
        Preset("Together AI", "https://api.together.xyz/v1",
            "meta-llama/Meta-Llama-3.1-70B-Instruct-Turbo",
            tr("Open-source models hosting", "Hosting für Open-Source-Modelle")),
        Preset("Gemini (OpenAI shim)",
            "https://generativelanguage.googleapis.com/v1beta/openai",
            "gemini-1.5-flash",
            tr("Google Gemini via OpenAI-compatible endpoint", "Google Gemini über OpenAI-kompatible Schnittstelle")),
        Preset("SiliconFlow",
            "https://api.siliconflow.cn/v1",
            "Qwen/Qwen2.5-7B-Instruct",
            tr("国内聚合，速度快", "Sammelanbieter in China, schnell")),
        Preset(tr("Ollama (local)", "Ollama (lokal)"), "http://10.0.2.2:11434/v1", "llama3.2",
            tr("Local Ollama via emulator (10.0.2.2)", "Lokales Ollama über den Emulator (10.0.2.2)")),
        Preset(tr("LM Studio (local)", "LM Studio (lokal)"), "http://10.0.2.2:1234/v1", "local-model",
            tr("Local LM Studio via emulator", "Lokales LM Studio über den Emulator")),
        Preset(tr("Custom", "Eigener"), "https://", "",
            tr("Any OpenAI-compatible endpoint", "Jede OpenAI-kompatible Schnittstelle")),
    )
}
