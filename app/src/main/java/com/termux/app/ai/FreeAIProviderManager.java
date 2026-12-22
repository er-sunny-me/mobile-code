package com.termux.app.ai;

import android.content.Context;
import android.content.SharedPreferences;

import com.termux.app.assistant.PersonalAssistantManager;
import com.termux.app.terminal.CLIAgentManager;
import com.termux.app.terminal.OpenCodeLink;
import com.termux.shared.termux.TermuxConstants;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Unified Free AI Provider presets and mobile-configured {@code 9router} local proxy manager.
 *
 * <p>Stores per-provider credentials so switching presets never discards previously entered keys,
 * writes {@code ~/.xyzide/free_ai_env.sh} for automatic loading in PRoot + Termux shells, and
 * optionally syncs endpoints into Coding Agents and Personal AI Assistants (OpenClaw &amp; Hermes).</p>
 */
public final class FreeAIProviderManager {

    public static final String PREFS_NAME = "xyzide_free_ai_prefs_v1";
    public static final int DEFAULT_ROUTER_PORT = 20128;
    public static final String ROUTER_HOST = "127.0.0.1";
    public static final String ROUTER_DEFAULT_KEY = "sk_9router";

    private static final String KEY_ACTIVE_PROVIDER = "active_provider_id";
    private static final String KEY_APPLY_AGENTS = "apply_coding_agents";
    private static final String KEY_APPLY_ASSISTANTS = "apply_assistants";
    private static final String KEY_ROUTER_PORT = "router_port";
    private static final String KEY_PREFIX_KEY = "prov_key_";
    private static final String KEY_PREFIX_URL = "prov_url_";
    private static final String KEY_PREFIX_MODEL = "prov_model_";

    public static final class ProviderPreset {
        public final String id;
        public final String label;
        public final String badge;
        public final String defaultBaseUrl;
        public final String defaultApiKey;
        public final String keyHintUrl;
        public final String description;
        public final boolean requiresKey;
        public final List<String> suggestedModels;

        public ProviderPreset(String id, String label, String badge,
                              String defaultBaseUrl, String defaultApiKey,
                              String keyHintUrl, String description,
                              boolean requiresKey, List<String> suggestedModels) {
            this.id = id;
            this.label = label;
            this.badge = badge;
            this.defaultBaseUrl = defaultBaseUrl;
            this.defaultApiKey = defaultApiKey;
            this.keyHintUrl = keyHintUrl;
            this.description = description;
            this.requiresKey = requiresKey;
            this.suggestedModels = suggestedModels == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(suggestedModels);
        }

        public String defaultModel() {
            return suggestedModels.isEmpty() ? "" : suggestedModels.get(0);
        }
    }

    public static final List<ProviderPreset> PRESETS = Collections.unmodifiableList(Arrays.asList(
            new ProviderPreset(
                    "none",
                    "Default (Use Each Agent's Own Auth)",
                    "OFF",
                    "",
                    "",
                    "",
                    "Do not override API keys; each CLI uses its own login or Settings key.",
                    false,
                    Collections.emptyList()
            ),
            new ProviderPreset(
                    "9router",
                    "9Router Local Proxy (40+ Providers + RTK)",
                    "FREE ROUTER",
                    "http://127.0.0.1:20128/v1",
                    ROUTER_DEFAULT_KEY,
                    "http://127.0.0.1:20128/dashboard",
                    "Local auto-fallback proxy (Kiro 50 free credits, OpenCode Free, Vertex $300) + 20-40% RTK token saver.",
                    false,
                    Arrays.asList(
                            "kr/claude-sonnet-4.5",
                            "kr/glm-5",
                            "oc/big-pickle",
                            "cc/claude-sonnet-4-5",
                            "vertex/gemini-2.5-pro"
                    )
            ),
            new ProviderPreset(
                    "opencode_free",
                    "OpenCode Free (Zero Signup / No Key)",
                    "NO KEY",
                    "",
                    "",
                    "https://opencode.ai",
                    "Runs OpenCode's built-in free models directly with no API key (or pair via 9Router oc/ for all CLIs).",
                    false,
                    Arrays.asList("opencode/big-pickle", "opencode/grok-code")
            ),
            new ProviderPreset(
                    "groq",
                    "Groq Cloud (Free Tier • Ultra Fast)",
                    "FREE TIER",
                    "https://api.groq.com/openai/v1",
                    "",
                    "https://console.groq.com/keys",
                    "Very fast free inference on Llama 3.3 70B & Qwen. Create a free API key at console.groq.com.",
                    true,
                    Arrays.asList("llama-3.3-70b-versatile", "llama-3.1-8b-instant", "qwen/qwen3-32b")
            ),
            new ProviderPreset(
                    "gemini",
                    "Google Gemini (AI Studio Free Tier)",
                    "FREE TIER",
                    "https://generativelanguage.googleapis.com/v1beta/openai/",
                    "",
                    "https://aistudio.google.com/apikey",
                    "Free Gemini API key from Google AI Studio with generous daily coding quotas.",
                    true,
                    Arrays.asList("gemini-2.5-flash", "gemini-2.5-pro", "gemini-2.0-flash")
            ),
            new ProviderPreset(
                    "openrouter",
                    "OpenRouter (:free Models • No Card)",
                    "FREE MODELS",
                    "https://openrouter.ai/api/v1",
                    "",
                    "https://openrouter.ai/keys",
                    "Access DeepSeek, Qwen Coder, Llama & Gemini :free models using one free OpenRouter key.",
                    true,
                    Arrays.asList(
                            "deepseek/deepseek-chat-v3-0324:free",
                            "qwen/qwen3-coder:free",
                            "meta-llama/llama-3.3-70b-instruct:free",
                            "google/gemini-2.0-flash-exp:free"
                    )
            ),
            new ProviderPreset(
                    "cerebras",
                    "Cerebras Inference (Free Tier • 1M tok/day)",
                    "FREE TIER",
                    "https://api.cerebras.ai/v1",
                    "",
                    "https://cloud.cerebras.ai",
                    "Ultra-fast free tokens/day for Llama & Qwen models without credit card.",
                    true,
                    Arrays.asList("llama-3.3-70b", "qwen-3-32b", "llama3.1-8b")
            ),
            new ProviderPreset(
                    "nvidia",
                    "NVIDIA NIM (Free API Credits)",
                    "FREE CREDITS",
                    "https://integrate.api.nvidia.com/v1",
                    "",
                    "https://build.nvidia.com",
                    "Free developer inference credits for DeepSeek R1, Qwen 2.5 Coder & Llama 3.3.",
                    true,
                    Arrays.asList(
                            "meta/llama-3.3-70b-instruct",
                            "deepseek-ai/deepseek-r1",
                            "qwen/qwen2.5-coder-32b-instruct"
                    )
            ),
            new ProviderPreset(
                    "github_models",
                    "GitHub Models (Free with GitHub PAT)",
                    "FREE PAT",
                    "https://models.inference.ai.azure.com",
                    "",
                    "https://github.com/settings/tokens",
                    "Use a fine-grained GitHub PAT with models:read scope for free GPT-4o & DeepSeek access.",
                    true,
                    Arrays.asList("gpt-4o", "gpt-4o-mini", "DeepSeek-R1", "Meta-Llama-3.3-70B-Instruct")
            ),
            new ProviderPreset(
                    "mistral",
                    "Mistral AI / Codestral (Free Experiment Tier)",
                    "FREE TIER",
                    "https://api.mistral.ai/v1",
                    "",
                    "https://console.mistral.ai",
                    "Free developer experiment tier for Codestral & Mistral Small.",
                    true,
                    Arrays.asList("codestral-latest", "mistral-small-latest", "open-mistral-nemo")
            ),
            new ProviderPreset(
                    "ollama",
                    "Ollama (Local Phone / LAN Endpoint)",
                    "LOCAL",
                    "http://127.0.0.1:11434/v1",
                    "ollama",
                    "https://ollama.com",
                    "Connect to a local Termux Ollama daemon or a PC running Ollama on your LAN.",
                    false,
                    Arrays.asList("qwen2.5-coder:7b", "llama3.2:3b", "deepseek-r1:8b")
            ),
            new ProviderPreset(
                    "custom",
                    "Custom OpenAI / Anthropic Compatible",
                    "CUSTOM",
                    "",
                    "",
                    "",
                    "Any OpenAI-compatible (/v1) or Anthropic-compatible API proxy URL.",
                    true,
                    Collections.emptyList()
            )
    ));

    private final Context context;
    private final SharedPreferences prefs;

    public FreeAIProviderManager(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = this.context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static ProviderPreset findPreset(String id) {
        if (id != null) {
            for (ProviderPreset p : PRESETS) {
                if (p.id.equals(id)) return p;
            }
        }
        return PRESETS.get(0);
    }

    public static int validatePort(int port) {
        return (port >= 1024 && port <= 65535) ? port : DEFAULT_ROUTER_PORT;
    }

    public String getActiveProviderId() {
        return prefs.getString(KEY_ACTIVE_PROVIDER, "none");
    }

    public void setActiveProviderId(String id) {
        prefs.edit().putString(KEY_ACTIVE_PROVIDER, findPreset(id).id).apply();
    }

    public boolean isApplyToCodingAgents() {
        return prefs.getBoolean(KEY_APPLY_AGENTS, true);
    }

    public void setApplyToCodingAgents(boolean enabled) {
        prefs.edit().putBoolean(KEY_APPLY_AGENTS, enabled).apply();
    }

    public boolean isApplyToAssistants() {
        return prefs.getBoolean(KEY_APPLY_ASSISTANTS, true);
    }

    public void setApplyToAssistants(boolean enabled) {
        prefs.edit().putBoolean(KEY_APPLY_ASSISTANTS, enabled).apply();
    }

    public int getRouterPort() {
        return validatePort(prefs.getInt(KEY_ROUTER_PORT, DEFAULT_ROUTER_PORT));
    }

    public void setRouterPort(int port) {
        prefs.edit().putInt(KEY_ROUTER_PORT, validatePort(port)).apply();
    }

    public String getApiKey(String providerId) {
        ProviderPreset preset = findPreset(providerId);
        String stored = prefs.getString(KEY_PREFIX_KEY + preset.id, null);
        if (stored != null) return stored;
        return preset.defaultApiKey;
    }

    public void setApiKey(String providerId, String key) {
        ProviderPreset preset = findPreset(providerId);
        prefs.edit().putString(KEY_PREFIX_KEY + preset.id, key == null ? "" : key.trim()).apply();
    }

    public String getBaseUrl(String providerId) {
        ProviderPreset preset = findPreset(providerId);
        String stored = prefs.getString(KEY_PREFIX_URL + preset.id, null);
        if (stored != null && !stored.isEmpty()) return stored;
        if ("9router".equals(preset.id)) {
            return routerOpenAiBaseUrl(getRouterPort());
        }
        return preset.defaultBaseUrl;
    }

    public void setBaseUrl(String providerId, String url) {
        ProviderPreset preset = findPreset(providerId);
        prefs.edit().putString(KEY_PREFIX_URL + preset.id, url == null ? "" : url.trim()).apply();
    }

    public String getModel(String providerId) {
        ProviderPreset preset = findPreset(providerId);
        String stored = prefs.getString(KEY_PREFIX_MODEL + preset.id, null);
        if (stored != null && !stored.isEmpty()) return stored;
        return preset.defaultModel();
    }

    public void setModel(String providerId, String model) {
        ProviderPreset preset = findPreset(providerId);
        prefs.edit().putString(KEY_PREFIX_MODEL + preset.id, model == null ? "" : model.trim()).apply();
    }

    public static String routerOpenAiBaseUrl(int port) {
        return "http://" + ROUTER_HOST + ":" + validatePort(port) + "/v1";
    }

    public static String routerRootUrl(int port) {
        return "http://" + ROUTER_HOST + ":" + validatePort(port);
    }

    public static String routerDashboardUrl(int port) {
        return routerRootUrl(port) + "/dashboard";
    }

    // ------------------------------------------------------------------
    // Env file + Shell export builders (shared by Agents, Assistants & Terminal)
    // ------------------------------------------------------------------

    public static File getEnvScriptFile() {
        return new File(TermuxConstants.TERMUX_HOME_DIR_PATH, ".xyzide/free_ai_env.sh");
    }

    /** Build pure-POSIX env exports for the given preset snapshot (unit-tested). */
    public static String buildEnvExports(String providerId, String apiKey, String baseUrl,
                                         String model, int routerPort) {
        if (providerId == null || providerId.isEmpty() || "none".equals(providerId)) {
            return "";
        }
        ProviderPreset preset = findPreset(providerId);
        String effectiveUrl = (baseUrl != null && !baseUrl.trim().isEmpty())
                ? baseUrl.trim()
                : ("9router".equals(preset.id) ? routerOpenAiBaseUrl(routerPort) : preset.defaultBaseUrl);
        String effectiveKey = (apiKey != null && !apiKey.trim().isEmpty())
                ? apiKey.trim()
                : preset.defaultApiKey;
        String effectiveModel = model == null ? "" : model.trim();

        StringBuilder sb = new StringBuilder();
        sb.append("export XYZIDE_FREE_PROVIDER=").append(CLIAgentManager.singleQuote(preset.id)).append("; ");

        if ("opencode_free".equals(preset.id)) {
            if (!effectiveModel.isEmpty()) {
                sb.append("export XYZIDE_FREE_MODEL=").append(CLIAgentManager.singleQuote(effectiveModel)).append("; ");
            }
            return sb.toString();
        }

        if (!effectiveKey.isEmpty()) {
            String qKey = CLIAgentManager.singleQuote(effectiveKey);
            sb.append("export OPENAI_API_KEY=").append(qKey).append("; ");
            switch (preset.id) {
                case "9router":
                    sb.append("export ANTHROPIC_AUTH_TOKEN=").append(qKey)
                            .append(" ANTHROPIC_API_KEY=").append(qKey).append("; ");
                    break;
                case "groq":
                    sb.append("export GROQ_API_KEY=").append(qKey).append("; ");
                    break;
                case "gemini":
                    sb.append("export GEMINI_API_KEY=").append(qKey)
                            .append(" GOOGLE_API_KEY=").append(qKey).append("; ");
                    break;
                case "openrouter":
                    sb.append("export OPENROUTER_API_KEY=").append(qKey).append("; ");
                    break;
                case "cerebras":
                    sb.append("export CEREBRAS_API_KEY=").append(qKey).append("; ");
                    break;
                case "nvidia":
                    sb.append("export NVIDIA_API_KEY=").append(qKey).append("; ");
                    break;
                case "mistral":
                    sb.append("export MISTRAL_API_KEY=").append(qKey).append("; ");
                    break;
                case "custom":
                    sb.append("export ANTHROPIC_AUTH_TOKEN=").append(qKey).append("; ");
                    if (!effectiveUrl.isEmpty()) {
                        sb.append("export ANTHROPIC_BASE_URL=").append(CLIAgentManager.singleQuote(effectiveUrl)).append("; ");
                    }
                    break;
                default:
                    break;
            }
        }

        if (!effectiveUrl.isEmpty()) {
            String qUrl = CLIAgentManager.singleQuote(effectiveUrl);
            sb.append("export OPENAI_BASE_URL=").append(qUrl).append("; ");
            if ("9router".equals(preset.id)) {
                sb.append("export ANTHROPIC_BASE_URL=").append(qUrl).append("; ");
            } else if ("ollama".equals(preset.id)) {
                sb.append("export OLLAMA_HOST=").append(CLIAgentManager.singleQuote(
                        effectiveUrl.replaceAll("/v1/?$", ""))).append("; ");
            }
        }

        if (!effectiveModel.isEmpty()) {
            String qModel = CLIAgentManager.singleQuote(effectiveModel);
            sb.append("export OPENAI_MODEL=").append(qModel).append("; ");
            if ("9router".equals(preset.id) || "custom".equals(preset.id)) {
                sb.append("export ANTHROPIC_MODEL=").append(qModel).append("; ");
            }
        }
        return sb.toString();
    }

    /** Shell exports active for the currently saved settings, or "" if disabled. */
    public String buildActiveExportsForAgents() {
        if (!isApplyToCodingAgents()) return "";
        String id = getActiveProviderId();
        return buildEnvExports(id, getApiKey(id), getBaseUrl(id), getModel(id), getRouterPort());
    }

    /** Fast static helper usable inside {@link CLIAgentManager#shellPrelude()}. */
    public static String buildActiveExportsFromDisk() {
        File envFile = getEnvScriptFile();
        if (!envFile.isFile()) return "";
        return ". " + CLIAgentManager.singleQuote(envFile.getAbsolutePath()) + " 2>/dev/null || true; ";
    }

    /**
     * Save settings and sync to disk ({@code ~/.xyzide/free_ai_env.sh}),
     * {@link PersonalAssistantManager}, OpenClaw ({@code openclaw.json}), and Hermes ({@code .env}).
     */
    public void applyAndSyncAll() {
        String id = getActiveProviderId();
        String apiKey = getApiKey(id);
        String baseUrl = getBaseUrl(id);
        String model = getModel(id);
        int port = getRouterPort();

        // 1. Write ~/.xyzide/free_ai_env.sh (empty when disabled/unchecked so stale exports stop)
        String exports = isApplyToCodingAgents()
                ? buildEnvExports(id, apiKey, baseUrl, model, port)
                : "";
        StringBuilder scriptBody = new StringBuilder("# Generated by Xyz.IDE Free AI Provider Settings\n");
        boolean inSingle = false;
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < exports.length(); i++) {
            if (exports.startsWith("'\\''", i)) {
                cur.append("'\\''");
                i += 3;
                continue;
            }
            char c = exports.charAt(i);
            if (c == '\'') {
                inSingle = !inSingle;
                cur.append(c);
            } else if (!inSingle && c == ';') {
                String stmt = cur.toString().trim();
                if (!stmt.isEmpty()) scriptBody.append(stmt).append('\n');
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        String tail = cur.toString().trim();
        if (!tail.isEmpty()) scriptBody.append(tail).append('\n');
        File envFile = getEnvScriptFile();
        writeText(envFile, scriptBody.toString());
        try {
            android.system.Os.chmod(envFile.getAbsolutePath(), 0600);
        } catch (Throwable ignored) {
        }

        // 2. Sync to Personal Assistants when enabled and a provider is selected
        if (isApplyToAssistants() && !"none".equals(id) && !"opencode_free".equals(id)) {
            PersonalAssistantManager paMgr = new PersonalAssistantManager(context);
            PersonalAssistantManager.AssistantConfig cfg = paMgr.getConfig();
            cfg.provider = mapToAssistantProviderId(id);
            cfg.apiKey = apiKey;
            cfg.customBaseUrl = baseUrl;
            if (model != null && !model.isEmpty()) {
                cfg.modelName = model;
            }
            paMgr.saveConfig(cfg);

            syncOpenClawRouterConfig(id, apiKey, baseUrl, model);
            syncHermesDotEnv(id, apiKey, baseUrl);
        }
    }

    public static String mapToAssistantProviderId(String freeProviderId) {
        if (freeProviderId == null) return "custom";
        switch (freeProviderId) {
            case "9router":
            case "groq":
            case "gemini":
            case "openrouter":
            case "cerebras":
            case "nvidia":
            case "github_models":
            case "mistral":
            case "ollama":
                return freeProviderId;
            default:
                return "custom";
        }
    }

    private static List<File> candidateGuestAndHostHomeDirs() {
        List<File> dirs = new ArrayList<>();
        dirs.add(new File(TermuxConstants.TERMUX_HOME_DIR_PATH));
        File rootHome = CLIAgentManager.installedWorkshopRootHomeDir();
        if (rootHome != null && rootHome.getParentFile() != null && rootHome.getParentFile().isDirectory()) {
            dirs.add(rootHome);
        }
        return dirs;
    }

    private void syncOpenClawRouterConfig(String providerId, String apiKey, String baseUrl, String model) {
        if (baseUrl == null || baseUrl.trim().isEmpty()) return;
        String provName = "9router".equals(providerId) ? "9router" : providerId;
        String effectiveKey = (apiKey == null || apiKey.trim().isEmpty()) ? ROUTER_DEFAULT_KEY : apiKey.trim();
        String effectiveModel = (model == null || model.trim().isEmpty()) ? "kr/claude-sonnet-4.5" : model.trim();
        for (File home : candidateGuestAndHostHomeDirs()) {
            try {
                File openclawDir = new File(home, ".openclaw");
                if (!openclawDir.exists() && !home.equals(new File(TermuxConstants.TERMUX_HOME_DIR_PATH))) {
                    // Ensure at least workshop /root/.openclaw gets written when workshop exists
                    openclawDir.mkdirs();
                }
                if (!openclawDir.isDirectory()) continue;
                File cfgFile = new File(openclawDir, "openclaw.json");
                JSONObject root = new JSONObject();
                String existing = readText(cfgFile);
                if (existing != null && !existing.trim().isEmpty()) {
                    try {
                        root = new JSONObject(existing);
                    } catch (Exception ignored) {
                        root = new JSONObject();
                    }
                }
                JSONObject gw = root.optJSONObject("gateway");
                if (gw == null) gw = new JSONObject();
                if (!gw.has("mode")) gw.put("mode", "local");
                root.put("gateway", gw);

                JSONObject agents = root.optJSONObject("agents");
                if (agents == null) agents = new JSONObject();
                JSONObject defaults = agents.optJSONObject("defaults");
                if (defaults == null) defaults = new JSONObject();
                JSONObject modelObj = defaults.optJSONObject("model");
                if (modelObj == null) modelObj = new JSONObject();
                modelObj.put("primary", provName + "/" + effectiveModel);
                defaults.put("model", modelObj);
                agents.put("defaults", defaults);
                root.put("agents", agents);

                JSONObject models = root.optJSONObject("models");
                if (models == null) models = new JSONObject();
                JSONObject providers = models.optJSONObject("providers");
                if (providers == null) providers = new JSONObject();
                JSONObject pObj = new JSONObject();
                pObj.put("baseUrl", baseUrl.trim());
                pObj.put("apiKey", effectiveKey);
                pObj.put("api", "openai-completions");
                JSONArray mArr = new JSONArray();
                JSONObject mEntry = new JSONObject();
                mEntry.put("id", effectiveModel);
                mEntry.put("name", effectiveModel + " (" + provName + ")");
                mArr.put(mEntry);
                pObj.put("models", mArr);
                providers.put(provName, pObj);
                models.put("providers", providers);
                root.put("models", models);

                writeText(cfgFile, root.toString(2) + "\n");
            } catch (Exception ignored) {
            }
        }
    }

    private void syncHermesDotEnv(String providerId, String apiKey, String baseUrl) {
        Map<String, String> updates = new LinkedHashMap<>();
        if (apiKey != null && !apiKey.trim().isEmpty()) {
            updates.put("OPENAI_API_KEY", apiKey.trim());
            if ("openrouter".equals(providerId)) updates.put("OPENROUTER_API_KEY", apiKey.trim());
            if ("groq".equals(providerId)) updates.put("GROQ_API_KEY", apiKey.trim());
            if ("gemini".equals(providerId)) updates.put("GEMINI_API_KEY", apiKey.trim());
            if ("nvidia".equals(providerId)) updates.put("NVIDIA_API_KEY", apiKey.trim());
            if ("cerebras".equals(providerId)) updates.put("CEREBRAS_API_KEY", apiKey.trim());
        }
        if (baseUrl != null && !baseUrl.trim().isEmpty()) {
            updates.put("OPENAI_BASE_URL", baseUrl.trim());
        }
        if (updates.isEmpty()) return;

        for (File home : candidateGuestAndHostHomeDirs()) {
            try {
                File hermesDir = new File(home, ".hermes");
                if (!hermesDir.isDirectory()) continue;
                File envFile = new File(hermesDir, ".env");
                String existing = readText(envFile);
                List<String> outLines = new ArrayList<>();
                Map<String, String> remaining = new LinkedHashMap<>(updates);
                if (existing != null && !existing.isEmpty()) {
                    for (String line : existing.split("\\r?\\n")) {
                        String trimmed = line.trim();
                        int eq = trimmed.indexOf('=');
                        if (!trimmed.startsWith("#") && eq > 0) {
                            String k = trimmed.substring(0, eq).trim();
                            if (remaining.containsKey(k)) {
                                outLines.add(k + "=" + remaining.remove(k));
                                continue;
                            }
                        }
                        outLines.add(line);
                    }
                }
                for (Map.Entry<String, String> e : remaining.entrySet()) {
                    outLines.add(e.getKey() + "=" + e.getValue());
                }
                writeText(envFile, String.join("\n", outLines) + "\n");
            } catch (Exception ignored) {
            }
        }
    }

    // ------------------------------------------------------------------
    // 9Router mobile lifecycle (install, start, stop, status)
    // ------------------------------------------------------------------

    public static boolean is9RouterInstalled() {
        File rootfs = CLIAgentManager.installedWorkshopRootfsDir();
        if (rootfs != null) {
            return hasValid9RouterPackage(new File(rootfs, "usr/local/lib/node_modules/9router"))
                    || hasValid9RouterPackage(new File(rootfs, "usr/lib/node_modules/9router"))
                    || hasValid9RouterPackage(new File(rootfs, "root/.npm-global/lib/node_modules/9router"));
        }
        return hasValid9RouterPackage(new File(TermuxConstants.TERMUX_PREFIX_DIR_PATH, "lib/node_modules/9router"))
                || hasValid9RouterPackage(new File(TermuxConstants.TERMUX_HOME_DIR_PATH, ".npm-global/lib/node_modules/9router"));
    }

    private static boolean hasValid9RouterPackage(File pkgDir) {
        if (pkgDir == null || !pkgDir.isDirectory()) return false;
        File appDir = new File(pkgDir, "app");
        boolean hasServer = new File(appDir, "custom-server.js").isFile()
                || new File(appDir, "server.js").isFile();
        boolean hasBuildId = new File(appDir, ".next-cli-build/BUILD_ID").isFile();
        boolean hasSwc = new File(appDir, "node_modules/@swc/helpers/esm/_interop_require_default.js").isFile();
        boolean hasZod = new File(appDir, "node_modules/next/dist/compiled/zod/index.cjs").isFile();
        return hasServer && hasBuildId && hasSwc && hasZod;
    }

    public static boolean is9RouterRunning(int port) {
        int safePort = validatePort(port);
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(ROUTER_HOST, safePort), 350);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    /**
     * Build the mobile-safe command installing {@code 9router} cleanly via curl + tar inside
     * Ubuntu PRoot (or native Termux when no workshop is installed). Extracts every file intact
     * (avoiding npm PRoot symlink/staging truncation), provisions Node 24 if needed, and warms up
     * SQLite deps without desktop tray downloads.
     */
    public static String buildInstall9RouterCommand() {
        boolean workshop = CLIAgentManager.isWorkshopAvailable();
        String installDir = workshop
                ? "/usr/local/lib/node_modules/9router"
                : TermuxConstants.TERMUX_PREFIX_DIR_PATH + "/lib/node_modules/9router";
        String binLink = workshop
                ? "/usr/local/bin/9router"
                : TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH + "/9router";
        String core = CLIAgentManager.shellPrelude()
                + "set -e;"
                + " export PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1 BROWSER=none CI=1;"
                + " echo '10% Checking Node.js (>=" + CLIAgentManager.DEFAULT_NODE_MAJOR + "), curl & tar for 9Router...';"
                + " NEED_NODE=1;"
                + " if command -v node >/dev/null 2>&1; then"
                + "   NODE_MAJ=$(node -p 'parseInt(process.versions.node.split(\".\")[0],10)' 2>/dev/null || echo 0);"
                + "   [ \"$NODE_MAJ\" -ge " + CLIAgentManager.DEFAULT_NODE_MAJOR + " ] && command -v npm >/dev/null 2>&1 && NEED_NODE=0;"
                + " fi;"
                + " if [ \"$NEED_NODE\" = \"1\" ]; then"
                + "   echo '25% Installing Node.js " + CLIAgentManager.DEFAULT_NODE_MAJOR + " LTS runtime...';"
                + "   if command -v apt-get >/dev/null 2>&1; then"
                + "     apt-get update -y && apt-get install -y curl ca-certificates tar;"
                + "     curl -fsSL https://deb.nodesource.com/setup_" + CLIAgentManager.DEFAULT_NODE_MAJOR + ".x | bash - && apt-get install -y nodejs;"
                + "   elif command -v pacman >/dev/null 2>&1; then"
                + "     pacman -Sy --noconfirm nodejs npm curl tar;"
                + "   else"
                + "     pkg update -y && pkg install -y nodejs curl tar;"
                + "   fi;"
                + " elif ! command -v curl >/dev/null 2>&1; then"
                + "   if command -v apt-get >/dev/null 2>&1; then apt-get update -y && apt-get install -y curl ca-certificates;"
                + "   elif command -v pkg >/dev/null 2>&1; then pkg install -y curl; fi;"
                + " fi;"
                + " echo '45% Fetching latest 9Router release tarball...';"
                + " TB=$(curl -fsSL https://registry.npmjs.org/9router/latest"
                + " | node -e 'let d=\"\";process.stdin.on(\"data\",c=>d+=c);process.stdin.on(\"end\",()=>console.log(JSON.parse(d).dist.tarball));');"
                + " rm -rf '" + installDir + "' /usr/lib/node_modules/9router /usr/lib/node_modules/.9router-* /usr/bin/9router '" + binLink + "' 2>/dev/null || true;"
                + " mkdir -p '" + installDir + "' \"$(dirname '" + binLink + "')\";"
                + " echo '65% Downloading & extracting 9Router bundle...';"
                + " curl -fsSL \"$TB\" -o /tmp/9router-latest.tgz;"
                + " tar -xzf /tmp/9router-latest.tgz -C '" + installDir + "' --strip-components=1;"
                + " rm -f /tmp/9router-latest.tgz;"
                + " chmod +x '" + installDir + "/cli.js';"
                + " ln -sf '" + installDir + "/cli.js' '" + binLink + "';"
                + " test -f '" + installDir + "/app/.next-cli-build/BUILD_ID';"
                + " test -f '" + installDir + "/app/node_modules/@swc/helpers/esm/_interop_require_default.js';"
                + " test -f '" + installDir + "/app/node_modules/next/dist/compiled/zod/index.cjs';"
                + " echo '85% Warming up SQLite runtime (sql.js / better-sqlite3)...';"
                + " node -e \"try{require('" + installDir + "/hooks/sqliteRuntime').ensureSqliteRuntime({silent:false});}catch(e){console.warn(e.message);}\" || true;"
                + " echo '95% Verifying 9router installation...';"
                + " command -v 9router && echo '100% 9Router installed cleanly!'";
        return workshop ? CLIAgentManager.wrapForWorkshop(core) : core;
    }

    /**
     * Build the mobile-tuned start command launching 9Router directly via {@code custom-server.js}
     * bound to {@code 127.0.0.1:<port>} with a 512MB Node heap cap.
     *
     * <p>When Ubuntu PRoot workshop is active, the {@code proot-distro login} session itself is
     * backgrounded on the Termux host ({@code nohup ... &}) with {@code exec node} inside PRoot so
     * {@code proot --kill-on-exit} keeps 9Router alive after the starter shell exits.</p>
     */
    public static String buildStart9RouterCommand(int port) {
        int safePort = validatePort(port);
        String innerLaunch =
                "set -e;"
                + " export PATH=\"/usr/local/bin:/usr/bin:/bin${PATH:+:$PATH}\";"
                + " RDIR='';"
                + " for d in /usr/local/lib/node_modules/9router /usr/lib/node_modules/9router \"$HOME/.npm-global/lib/node_modules/9router\" \"" + TermuxConstants.TERMUX_PREFIX_DIR_PATH + "/lib/node_modules/9router\"; do"
                + "   if [ -f \"$d/app/.next-cli-build/BUILD_ID\" ] && [ -f \"$d/app/node_modules/@swc/helpers/esm/_interop_require_default.js\" ]; then"
                + "     RDIR=\"$d\"; break;"
                + "   fi;"
                + " done;"
                + " if [ -z \"$RDIR\" ]; then"
                + "   echo '9Router installation is missing or incomplete. Please tap Reinstall.'; exit 1;"
                + " fi;"
                + " SRV=\"$RDIR/app/custom-server.js\";"
                + " [ -f \"$SRV\" ] || SRV=\"$RDIR/app/server.js\";"
                + " DATA_ROOT=\"$HOME/.9router\"; mkdir -p \"$DATA_ROOT\";"
                + " node -e \"try{require('$RDIR/hooks/sqliteRuntime').ensureSqliteRuntime({silent:true});}catch(e){}\" 2>/dev/null || true;"
                + " cd \"$RDIR/app\";"
                + " export HOSTNAME=127.0.0.1 PORT=" + safePort + " DATA_DIR=\"$DATA_ROOT\" BROWSER=none CI=1;"
                + " export NODE_PATH=\"$DATA_ROOT/runtime/node_modules:$RDIR/app/node_modules${NODE_PATH:+:$NODE_PATH}\";"
                + " exec node --max-old-space-size=512 \"$SRV\"";

        String hostLog = TermuxConstants.TERMUX_HOME_DIR_PATH + "/.xyzide/9router.log";
        String hostPid = TermuxConstants.TERMUX_HOME_DIR_PATH + "/.xyzide/9router.pid";
        String launchCmd;
        if (CLIAgentManager.isWorkshopAvailable()) {
            String distro = CLIAgentManager.installedWorkshopDistro();
            if (distro == null || distro.isEmpty()) distro = "ubuntu";
            launchCmd = "nohup proot-distro login " + distro + " -- bash -lc "
                    + CLIAgentManager.singleQuote(innerLaunch)
                    + " > " + CLIAgentManager.singleQuote(hostLog) + " 2>&1 < /dev/null &";
        } else {
            launchCmd = "nohup bash -lc "
                    + CLIAgentManager.singleQuote(innerLaunch)
                    + " > " + CLIAgentManager.singleQuote(hostLog) + " 2>&1 < /dev/null &";
        }

        String safeKillExisting =
                "if [ -f " + CLIAgentManager.singleQuote(hostPid) + " ]; then"
                + "   OLD_PID=$(cat " + CLIAgentManager.singleQuote(hostPid) + " 2>/dev/null);"
                + "   if [ -n \"$OLD_PID\" ] && [ \"$OLD_PID\" != \"$$\" ]; then kill \"$OLD_PID\" 2>/dev/null || true; fi;"
                + "   rm -f " + CLIAgentManager.singleQuote(hostPid) + ";"
                + " fi;"
                + " for _pf in /proc/[0-9]*/cmdline; do"
                + "   _pid=${_pf#/proc/}; _pid=${_pid%/cmdline};"
                + "   [ \"$_pid\" = \"$$\" ] || [ \"$_pid\" = \"$PPID\" ] && continue;"
                + "   _cmd=$(tr '\\0' ' ' < \"$_pf\" 2>/dev/null) || continue;"
                + "   case \"$_cmd\" in"
                + "     *\"bash -lc\"*) continue ;;"
                + "     next-server*|node*/9router/app/*server.js*|*/node*/9router/app/*server.js*|*proot*--kill-on-exit*/9router/app*) kill \"$_pid\" 2>/dev/null || true ;;"
                + "   esac;"
                + " done;";

        return CLIAgentManager.shellPrelude()
                + "mkdir -p " + CLIAgentManager.singleQuote(TermuxConstants.TERMUX_HOME_DIR_PATH + "/.xyzide") + ";"
                + " " + safeKillExisting
                + " sleep 0.2;"
                + " " + launchCmd
                + " R_PID=$!;"
                + " echo \"$R_PID\" > " + CLIAgentManager.singleQuote(hostPid) + ";"
                + " READY=0;"
                + " for i in $(seq 1 60); do"
                + "   if (exec 3<>/dev/tcp/127.0.0.1/" + safePort + ") 2>/dev/null; then"
                + "     exec 3>&-; exec 3<&-; READY=1; break;"
                + "   fi;"
                + "   if ! kill -0 \"$R_PID\" 2>/dev/null; then break; fi;"
                + "   sleep 0.5;"
                + " done;"
                + " if [ \"$READY\" = \"1\" ]; then"
                + "   echo \"9Router listening on http://127.0.0.1:" + safePort + "\";"
                + " else"
                + "   tail -n 30 " + CLIAgentManager.singleQuote(hostLog) + " 2>/dev/null || true;"
                + "   exit 1;"
                + " fi";
    }

    public static String buildStop9RouterCommand(int port) {
        int safePort = validatePort(port);
        String hostPid = TermuxConstants.TERMUX_HOME_DIR_PATH + "/.xyzide/9router.pid";
        return CLIAgentManager.shellPrelude()
                + "if [ -f " + CLIAgentManager.singleQuote(hostPid) + " ]; then"
                + "  PID=$(cat " + CLIAgentManager.singleQuote(hostPid) + " 2>/dev/null);"
                + "  if [ -n \"$PID\" ] && [ \"$PID\" != \"$$\" ]; then kill \"$PID\" 2>/dev/null || true; fi;"
                + "  rm -f " + CLIAgentManager.singleQuote(hostPid) + ";"
                + "fi;"
                + " for _pf in /proc/[0-9]*/cmdline; do"
                + "   _pid=${_pf#/proc/}; _pid=${_pid%/cmdline};"
                + "   [ \"$_pid\" = \"$$\" ] || [ \"$_pid\" = \"$PPID\" ] && continue;"
                + "   _cmd=$(tr '\\0' ' ' < \"$_pf\" 2>/dev/null) || continue;"
                + "   case \"$_cmd\" in"
                + "     *\"bash -lc\"*) continue ;;"
                + "     next-server*|node*/9router/app/*server.js*|*/node*/9router/app/*server.js*|*proot*--kill-on-exit*/9router/app*|*\"9router\"*\"-p " + safePort + "\"*) kill \"$_pid\" 2>/dev/null || true ;;"
                + "   esac;"
                + " done;"
                + " echo '9Router stopped.'";
    }

    public static String readLast9RouterLogTail() {
        File logFile = new File(TermuxConstants.TERMUX_HOME_DIR_PATH, ".xyzide/9router.log");
        String text = readText(logFile);
        if (text == null || text.trim().isEmpty()) return "";
        String[] lines = text.trim().split("\\r?\\n");
        int start = Math.max(0, lines.length - 12);
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < lines.length; i++) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(lines[i]);
        }
        return sb.toString();
    }

    private static String readText(File file) {
        if (file == null || !file.isFile()) return null;
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[(int) Math.min(file.length(), 256 * 1024)];
            int n = in.read(buf);
            return n <= 0 ? "" : new String(buf, 0, n, StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static void writeText(File file, String text) {
        if (file == null) return;
        try {
            File p = file.getParentFile();
            if (p != null && !p.isDirectory()) p.mkdirs();
            try (FileWriter fw = new FileWriter(file)) {
                fw.write(text == null ? "" : text);
            }
        } catch (Exception ignored) {
        }
    }
}
