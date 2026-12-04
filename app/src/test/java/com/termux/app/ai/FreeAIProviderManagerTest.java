package com.termux.app.ai;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.termux.app.assistant.PersonalAssistantManager;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/** Unit tests for Free AI Provider presets, env exports, and mobile 9Router commands. */
public class FreeAIProviderManagerTest {

    @Test
    public void presetsIncludeExpectedFreeProvidersAnd9Router() {
        List<String> ids = new ArrayList<>();
        for (FreeAIProviderManager.ProviderPreset p : FreeAIProviderManager.PRESETS) {
            ids.add(p.id);
        }
        assertTrue(ids.contains("none"));
        assertTrue(ids.contains("9router"));
        assertTrue(ids.contains("opencode_free"));
        assertTrue(ids.contains("groq"));
        assertTrue(ids.contains("gemini"));
        assertTrue(ids.contains("openrouter"));
        assertTrue(ids.contains("cerebras"));
        assertTrue(ids.contains("nvidia"));
        assertTrue(ids.contains("github_models"));
        assertTrue(ids.contains("mistral"));
        assertTrue(ids.contains("ollama"));
        assertTrue(ids.contains("custom"));

        FreeAIProviderManager.ProviderPreset router = FreeAIProviderManager.findPreset("9router");
        assertEquals("http://127.0.0.1:20128/v1", router.defaultBaseUrl);
        assertEquals("sk_9router", router.defaultApiKey);
        assertFalse(router.suggestedModels.isEmpty());
    }

    @Test
    public void portValidationClampsInvalidValues() {
        assertEquals(20128, FreeAIProviderManager.validatePort(0));
        assertEquals(20128, FreeAIProviderManager.validatePort(80));
        assertEquals(20128, FreeAIProviderManager.validatePort(70000));
        assertEquals(21000, FreeAIProviderManager.validatePort(21000));
    }

    @Test
    public void envExportsGenerateCorrectVariablesPerProvider() {
        assertEquals("", FreeAIProviderManager.buildEnvExports("none", "k", "u", "m", 20128));

        String router = FreeAIProviderManager.buildEnvExports(
                "9router", "", "", "kr/claude-sonnet-4.5", 20128);
        assertTrue(router.contains("OPENAI_BASE_URL='http://127.0.0.1:20128/v1'"));
        assertTrue(router.contains("ANTHROPIC_BASE_URL='http://127.0.0.1:20128/v1'"));
        assertTrue(router.contains("OPENAI_API_KEY='sk_9router'"));
        assertTrue(router.contains("ANTHROPIC_AUTH_TOKEN='sk_9router'"));
        assertTrue(router.contains("ANTHROPIC_MODEL='kr/claude-sonnet-4.5'"));

        String groq = FreeAIProviderManager.buildEnvExports(
                "groq", "gsk_123", "", "llama-3.3-70b-versatile", 20128);
        assertTrue(groq.contains("GROQ_API_KEY='gsk_123'"));
        assertTrue(groq.contains("OPENAI_API_KEY='gsk_123'"));
        assertTrue(groq.contains("OPENAI_BASE_URL='https://api.groq.com/openai/v1'"));

        String gemini = FreeAIProviderManager.buildEnvExports(
                "gemini", "AIza_xyz", "", "gemini-2.5-flash", 20128);
        assertTrue(gemini.contains("GEMINI_API_KEY='AIza_xyz'"));
        assertTrue(gemini.contains("GOOGLE_API_KEY='AIza_xyz'"));
        assertTrue(gemini.contains("https://generativelanguage.googleapis.com/v1beta/openai/"));

        String nvidia = FreeAIProviderManager.buildEnvExports(
                "nvidia", "nvapi-1", "", "deepseek-ai/deepseek-r1", 20128);
        assertTrue(nvidia.contains("NVIDIA_API_KEY='nvapi-1'"));
        assertTrue(nvidia.contains("https://integrate.api.nvidia.com/v1"));
    }

    @Test
    public void mobile9RouterCommandsIncludeHeadlessAndHeapGuards() {
        String install = FreeAIProviderManager.buildInstall9RouterCommand();
        assertTrue(install.contains("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1"));
        assertTrue(install.contains("setup_24.x"));
        assertTrue(install.contains("tar -xzf /tmp/9router-latest.tgz"));
        assertTrue(install.contains(".next-cli-build/BUILD_ID"));
        assertTrue(install.contains("command -v 9router"));

        String start = FreeAIProviderManager.buildStart9RouterCommand(20128);
        assertTrue(start.contains("HOSTNAME=127.0.0.1"));
        assertTrue(start.contains("PORT=20128"));
        assertTrue(start.contains("--max-old-space-size=512"));
        assertTrue(start.contains("custom-server.js"));

        String stop = FreeAIProviderManager.buildStop9RouterCommand(20128);
        assertTrue(stop.contains("9router.pid"));
    }

    @Test
    public void personalAssistantSupportsNewFreeProviders() {
        assertEquals("http://127.0.0.1:20128/v1",
                PersonalAssistantManager.defaultBaseUrlForProvider("9router"));
        assertEquals("https://api.cerebras.ai/v1",
                PersonalAssistantManager.defaultBaseUrlForProvider("cerebras"));
        assertEquals("https://integrate.api.nvidia.com/v1",
                PersonalAssistantManager.defaultBaseUrlForProvider("nvidia"));
        assertNotNull(PersonalAssistantManager.suggestedModelsForProvider("9router"));

        PersonalAssistantManager.AssistantConfig cfg = new PersonalAssistantManager.AssistantConfig();
        cfg.provider = "9router";
        cfg.apiKey = "sk_9router";
        cfg.modelName = "kr/claude-sonnet-4.5";
        String env = PersonalAssistantManager.buildEnvExportPrefix(cfg, 0, "");
        assertTrue(env.contains("OPENAI_BASE_URL='http://127.0.0.1:20128/v1'"));
        assertTrue(env.contains("ANTHROPIC_BASE_URL='http://127.0.0.1:20128/v1'"));
    }
}
