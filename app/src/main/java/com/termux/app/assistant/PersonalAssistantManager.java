package com.termux.app.assistant;

import android.content.Context;
import android.content.SharedPreferences;

import com.termux.app.terminal.CLIAgentManager;
import com.termux.app.terminal.OpenCodeLink;
import com.termux.shared.termux.TermuxConstants;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Core configuration, engine registry, prompt generator, and launcher for Personal AI Assistants
 * (OpenClaw, Hermes Agent, Node/custom personal assistants) kept separate from coding agents.
 */
public class PersonalAssistantManager {

    public static final String PREFS_NAME = "personal_assistant_prefs_v1";
    private static final String KEY_ACTIVE_ASSISTANT = "active_assistant_id";
    private static final String KEY_HAS_EXPLICIT_DEFAULT = "has_explicit_default_v1";
    private static final String KEY_CUSTOM_ASSISTANTS_JSON = "custom_assistants_v1";

    private static final String KEY_DISPLAY_NAME = "cfg_display_name";
    private static final String KEY_PROVIDER = "cfg_provider";
    private static final String KEY_MODEL = "cfg_model";
    private static final String KEY_API_KEY = "cfg_api_key";
    private static final String KEY_LANGUAGE = "cfg_language";
    private static final String KEY_TONE = "cfg_tone";
    private static final String KEY_SHOW_IN_SPINNER = "cfg_show_in_spinner";
    private static final String KEY_SYSTEM_PROMPT = "cfg_system_prompt";
    private static final String KEY_CUSTOM_BASE_URL = "cfg_custom_base_url";
    private static final String KEY_TEMPERATURE = "cfg_temperature";
    private static final String KEY_MAX_TOKENS = "cfg_max_tokens";
    private static final String KEY_MAX_STEPS = "cfg_max_steps";
    private static final String KEY_GATEWAY_PORT = "cfg_gateway_port";
    private static final String KEY_BG_DAEMON = "cfg_bg_daemon";
    private static final String KEY_WAKE_LOCK = "cfg_wake_lock";
    private static final String KEY_CONFIRM_RISKY = "cfg_confirm_risky";
    private static final String KEY_MEMORY_ENABLED = "cfg_memory_enabled";
    private static final String KEY_HEARTBEAT_MINUTES = "cfg_heartbeat_minutes";
    private static final String KEY_WORKSPACE_PATH = "cfg_workspace_path";
    private static final String KEY_EXTRA_FLAGS = "cfg_extra_flags";
    private static final String KEY_EXTRA_ENV = "cfg_extra_env";
    private static final String KEY_CUSTOM_ASSISTANTS_MTIME = "custom_assistants_mtime_v1";
    private static final String KEY_CONFIG_DISK_MTIME = "config_disk_mtime_v1";

    private static final String ASSIST_CLI_VERSION = "4";

    public static class AssistantEngine {
        public final String id;
        public final String name;
        public final String emoji;
        public final String description;
        public final String binaryName;
        public final String installCommand;
        public final String startCommand;
        public final String gatewayStartCommand;
        public final String setupCommand;
        public final boolean isCustom;

        public AssistantEngine(String id, String name, String emoji, String description,
                               String binaryName, String installCommand, String startCommand,
                               String gatewayStartCommand, String setupCommand, boolean isCustom) {
            this.id = id;
            this.name = name;
            this.emoji = emoji;
            this.description = description;
            this.binaryName = binaryName;
            this.installCommand = installCommand;
            this.startCommand = startCommand;
            this.gatewayStartCommand = gatewayStartCommand;
            this.setupCommand = setupCommand;
            this.isCustom = isCustom;
        }
    }

    public static class AssistantConfig {
        public String displayName = "Personal Assistant";
        public String provider = "openai"; // openai, anthropic, gemini, openrouter, groq, ollama, custom
        public String modelName = "gpt-4o";
        public String apiKey = "";
        public String language = "auto"; // auto, hinglish, english, hindi
        public String tone = "friendly"; // friendly, executive, detailed
        public boolean showInTerminalSelector = false;

        // Advanced
        public String systemPrompt = "";
        public String customBaseUrl = "";
        public float temperature = 0.7f;
        public int maxTokens = 4096;
        public int maxToolSteps = 15;
        public int gatewayPort = 18789;
        public boolean backgroundDaemon = false;
        public boolean wakeLock = false;
        public boolean confirmRiskyActions = true;
        public boolean memoryEnabled = true;
        public int heartbeatMinutes = 0;
        public String workspacePath = "";
        public String extraFlags = "";
        public String extraEnvVars = "";
    }

    public static final AssistantEngine[] BUILT_IN_ENGINES = {
            new AssistantEngine(
                    "openclaw",
                    "OpenClaw",
                    "🦞",
                    "Autonomous personal AI assistant with local gateway, skills, and multi-channel tools",
                    "openclaw",
                    "{ curl -fsSL https://openclaw.ai/install.sh | bash -s -- --no-onboard; } || npm install -g openclaw@latest --allow-scripts=openclaw || npm install -g openclaw@latest",
                    "openclaw config set gateway.mode local >/dev/null 2>&1 || true; if (exec 3<>/dev/tcp/127.0.0.1/{port}) 2>/dev/null; then openclaw tui; else openclaw chat || openclaw tui --local; fi",
                    "openclaw config set gateway.mode local >/dev/null 2>&1 || true; openclaw gateway run --port {port} --allow-unconfigured",
                    "openclaw setup",
                    false
            ),
            new AssistantEngine(
                    "hermes",
                    "Hermes Agent",
                    "🧠",
                    "Nous Research Hermes personal AI agent with persistent memory & cron automation",
                    "hermes",
                    // The upstream bootstrap requires git and otherwise starts heavyweight,
                    // interactive browser/computer-use setup. Keep the mobile install focused
                    // on the CLI; prepareCustomInstallCommand provisions git/curl per distro.
                    "for p in \"$HOME\"/.hermes/tools/python-*-bionic; do [ -e \"$p\" ] || continue; if compgen -G \"$p/data/data/com.termux/files/usr/bin/python3.*\" >/dev/null; then rm -rf -- \"$p\"; fi; done; git --version && curl -fsSL https://raw.githubusercontent.com/NousResearch/hermes-agent/main/scripts/install.sh | bash -s -- --non-interactive --skip-browser --skip-computer-use --verbose",
                    "hermes",
                    "hermes gateway",
                    "hermes setup",
                    false
            ),
            new AssistantEngine(
                    "nod",
                    "Nod (n8n-io/nod)",
                    "🌐",
                    "n8n open-source personal AI agent with browser & trust guardrails (github.com/n8n-io/nod)",
                    "nod",
                    "if [ -d \"$HOME/nod/.git\" ]; then git -C \"$HOME/nod\" pull --ff-only || true; "
                            + "else git clone --depth 1 https://github.com/n8n-io/nod.git \"$HOME/nod\"; fi "
                            + "&& cd \"$HOME/nod\" "
                            + "&& (command -v pnpm >/dev/null 2>&1 || npm install -g pnpm) "
                            + "&& pnpm install "
                            + "&& mkdir -p ~/.local/bin "
                            + "&& printf '#!/usr/bin/env bash\\ncd \"$HOME/nod\" && exec pnpm start \"$@\"\\n' > ~/.local/bin/nod "
                            + "&& chmod +x ~/.local/bin/nod",
                    "nod",
                    "nod",
                    "cd \"$HOME/nod\" && pnpm start",
                    false
            ),
            new AssistantEngine(
                    "rakazo",
                    "Rakazo",
                    "🛰️",
                    "Self-hosted AI teammate & autonomous bot CLI (github.com/elie222/rakazo)",
                    "rakazo",
                    "if [ -d \"$HOME/rakazo/.git\" ]; then git -C \"$HOME/rakazo\" pull --ff-only || true; "
                            + "else git clone --depth 1 https://github.com/elie222/rakazo.git \"$HOME/rakazo\"; fi "
                            + "&& cd \"$HOME/rakazo\" "
                            + "&& (command -v pnpm >/dev/null 2>&1 || npm install -g pnpm) "
                            + "&& pnpm install "
                            + "&& mkdir -p ~/.local/bin "
                            + "&& printf '#!/usr/bin/env bash\\ncd \"$HOME/rakazo\" && exec pnpm dev \"$@\"\\n' > ~/.local/bin/rakazo "
                            + "&& chmod +x ~/.local/bin/rakazo",
                    "rakazo",
                    "rakazo",
                    "cd \"$HOME/rakazo\" && pnpm dev",
                    false
            ),
            new AssistantEngine(
                    "openmausbot",
                    "OpenMausBot",
                    "🐭",
                    "Local-first multi-bot personal AI agent for Claude/Codex/Ollama (github.com/milind-soni/OpenMausBot)",
                    "openmausbot",
                    "if [ -d \"$HOME/openmausbot/.git\" ]; then git -C \"$HOME/openmausbot\" pull --ff-only || true; "
                            + "else git clone --depth 1 https://github.com/milind-soni/OpenMausBot.git \"$HOME/openmausbot\"; fi "
                            + "&& cd \"$HOME/openmausbot\" "
                            + "&& (command -v pnpm >/dev/null 2>&1 || npm install -g pnpm) "
                            + "&& pnpm install "
                            + "&& mkdir -p ~/.local/bin "
                            + "&& printf '#!/usr/bin/env bash\\ncd \"$HOME/openmausbot\" && exec pnpm dev \"$@\"\\n' > ~/.local/bin/openmausbot "
                            + "&& chmod +x ~/.local/bin/openmausbot",
                    "openmausbot",
                    "openmausbot",
                    "cd \"$HOME/openmausbot\" && pnpm dev",
                    false
            ),
            new AssistantEngine(
                    "openhuman",
                    "OpenHuman",
                    "🧬",
                    "Open-source local-first AI assistant & harness (github.com/tinyhumansai/openhuman)",
                    "openhuman",
                    "curl -fsSL https://raw.githubusercontent.com/tinyhumansai/openhuman/main/scripts/install.sh | bash",
                    "openhuman",
                    "openhuman",
                    "openhuman",
                    false
            )
    };

    public static final String[] PROVIDER_IDS = {
            "openai", "anthropic", "gemini", "openrouter", "groq", "ollama",
            "9router", "cerebras", "nvidia", "github_models", "mistral", "custom"
    };

    public static final String[] PROVIDER_LABELS = {
            "OpenAI", "Anthropic (Claude)", "Google Gemini (Free Tier)", "OpenRouter (:free / Paid)",
            "Groq (Free Tier • Fast)", "Ollama (Local)",
            "9Router Proxy (127.0.0.1:20128)", "Cerebras (Free Tier)", "NVIDIA NIM (Free Credits)",
            "GitHub Models (Free PAT)", "Mistral AI (Free Tier)", "Custom OpenAI-Compatible"
    };

    public static final String[] LANGUAGE_IDS = {"auto", "hinglish", "english", "hindi"};
    public static final String[] LANGUAGE_LABELS = {
            "Auto (Match user)", "Hinglish", "English", "Hindi"
    };

    public static final String[] TONE_IDS = {"friendly", "executive", "detailed"};
    public static final String[] TONE_LABELS = {
            "Friendly & Concise", "Proactive Executive", "Detailed & Thorough"
    };

    private final Context context;
    private final SharedPreferences prefs;

    public PersonalAssistantManager(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = this.context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    // ------------------------------------------------------------------
    // Engine catalog + custom assistants
    // ------------------------------------------------------------------

    public List<AssistantEngine> getAllEngines() {
        List<AssistantEngine> all = new ArrayList<>(Arrays.asList(BUILT_IN_ENGINES));
        all.addAll(getCustomEngines());
        return all;
    }

    public List<AssistantEngine> getCustomEngines() {
        List<File> existing = new ArrayList<>();
        long maxMtime = -1L;
        for (File f : CLIAgentManager.getCandidateXyzideFiles("custom_assistants.json")) {
            if (f.isFile()) {
                existing.add(f);
                if (f.lastModified() > maxMtime) maxMtime = f.lastModified();
            }
        }
        if (!existing.isEmpty()) {
            java.util.Collections.sort(existing, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            Map<String, AssistantEngine> merged = new LinkedHashMap<>();
            for (File f : existing) {
                for (AssistantEngine e : parseCustomEngines(readSmallText(f))) {
                    merged.put(e.id, e);
                }
            }
            List<AssistantEngine> diskEngines = new ArrayList<>(merged.values());
            String canonicalDisk = serializeCustomEngines(diskEngines);
            String savedCanonical = prefs.getString(KEY_CUSTOM_ASSISTANTS_JSON, "");
            long savedMtime = prefs.getLong(KEY_CUSTOM_ASSISTANTS_MTIME, -1L);
            if (maxMtime != savedMtime || !canonicalDisk.equals(savedCanonical)) {
                File primary = new File(TermuxConstants.TERMUX_HOME_DIR_PATH, ".xyzide/custom_assistants.json");
                writeSmallText(primary, canonicalDisk);
                for (File f : existing) {
                    if (!f.equals(primary)) writeSmallText(f, canonicalDisk);
                }
                prefs.edit()
                        .putString(KEY_CUSTOM_ASSISTANTS_JSON, canonicalDisk)
                        .putLong(KEY_CUSTOM_ASSISTANTS_MTIME, primary.isFile() ? Math.max(maxMtime, primary.lastModified()) : maxMtime)
                        .apply();
                return diskEngines;
            }
        }
        return parseCustomEngines(prefs.getString(KEY_CUSTOM_ASSISTANTS_JSON, ""));
    }

    public AssistantEngine getActiveEngine() {
        String id = prefs.getString(KEY_ACTIVE_ASSISTANT, BUILT_IN_ENGINES[0].id);
        for (AssistantEngine e : getAllEngines()) {
            if (e.id.equals(id)) return e;
        }
        return BUILT_IN_ENGINES[0];
    }

    public boolean hasExplicitDefault() {
        return prefs.getBoolean(KEY_HAS_EXPLICIT_DEFAULT, false);
    }

    public void setActiveEngine(String id) {
        setActiveEngine(id, true);
    }

    public void setActiveEngine(String id, boolean explicitUserChoice) {
        if (id == null || id.trim().isEmpty()) return;
        SharedPreferences.Editor ed = prefs.edit().putString(KEY_ACTIVE_ASSISTANT, id.trim());
        if (explicitUserChoice) {
            ed.putBoolean(KEY_HAS_EXPLICIT_DEFAULT, true);
        }
        ed.apply();
        syncTerminalRegistrationIfEnabled();
    }

    /**
     * Set {@code id} as active default only if the user has not explicitly chosen a default yet
     * (or if the current default is not installed). Keeps the user's explicit default untouched.
     */
    public void ensureDefaultIfUnset(String id) {
        if (id == null || id.trim().isEmpty()) return;
        if (!hasExplicitDefault() || !isEngineInstalled(getActiveEngine())) {
            setActiveEngine(id, false);
        }
    }

    /**
     * Parse installer stdout/stderr into a monotonic 5..95 progress percentage so the UI
     * shows smooth live progress underneath the card before completing at 100%.
     */
    public static int estimateInstallProgress(String line, int currentPct) {
        int base = Math.max(5, Math.min(95, currentPct));
        if (line == null || line.trim().isEmpty()) return base;
        String lower = line.toLowerCase(Locale.US);
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d{1,3})%").matcher(lower);
        while (m.find()) {
            try {
                int parsed = Integer.parseInt(m.group(1));
                if (parsed > base && parsed <= 95) {
                    return parsed;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        if (lower.contains("apt-get update") || lower.contains("pacman -sy") || lower.contains("preparing")) {
            return Math.max(base, 14);
        }
        if (lower.contains("cloning") || lower.contains("unpacking") || lower.contains("downloading") || lower.contains("fetching")) {
            return Math.max(base, 35);
        }
        if (lower.contains("added") || lower.contains("packages") || lower.contains("progress") || lower.contains("resolving")) {
            return Math.max(base, Math.min(90, base + 6));
        }
        if (lower.contains("installing") || lower.contains("building") || lower.contains("compiling")) {
            return Math.max(base, Math.min(92, base + 5));
        }
        if (lower.contains("installed") || lower.contains("done") || lower.contains("successfully") || lower.contains("chmod")) {
            return Math.max(base, 94);
        }
        return Math.min(92, base + 2);
    }

    public AssistantEngine saveCustomEngine(String existingId, String name, String installCommand,
                                            String startCommand, String binaryName,
                                            String description, String emoji) {
        String cleanName = (name == null || name.trim().isEmpty()) ? "Custom Assistant" : name.trim();
        String cleanInstall = installCommand == null ? "" : installCommand.trim();
        String cleanStart = startCommand == null ? "" : startCommand.trim();
        String cleanBin = (binaryName == null || binaryName.trim().isEmpty())
                ? CLIAgentManager.inferBinaryName(cleanStart) : binaryName.trim();
        String cleanDesc = (description == null || description.trim().isEmpty())
                ? "Custom Personal AI Assistant" : description.trim();
        String cleanEmoji = (emoji == null || emoji.trim().isEmpty()) ? "🤖" : emoji.trim();

        List<AssistantEngine> current = getCustomEngines();
        String id = (existingId != null && !existingId.trim().isEmpty())
                ? existingId.trim() : generateCustomAssistantId(cleanName, current);

        AssistantEngine updated = new AssistantEngine(
                id, cleanName, cleanEmoji, cleanDesc,
                cleanBin, cleanInstall, cleanStart, "", cleanStart, true
        );
        List<AssistantEngine> next = new ArrayList<>();
        boolean replaced = false;
        for (AssistantEngine e : current) {
            if (e.id.equals(id)) {
                next.add(updated);
                replaced = true;
            } else {
                next.add(e);
            }
        }
        if (!replaced) next.add(updated);

        String serialized = serializeCustomEngines(next);
        prefs.edit().putString(KEY_CUSTOM_ASSISTANTS_JSON, serialized).apply();
        writeCustomEnginesToDisk(serialized);
        setActiveEngine(id);
        return updated;
    }

    public boolean deleteCustomEngine(String id) {
        if (id == null || id.trim().isEmpty()) return false;
        List<AssistantEngine> current = getCustomEngines();
        List<AssistantEngine> next = new ArrayList<>();
        boolean removed = false;
        for (AssistantEngine e : current) {
            if (e.id.equals(id)) removed = true;
            else next.add(e);
        }
        if (!removed) return false;
        String serialized = serializeCustomEngines(next);
        prefs.edit().putString(KEY_CUSTOM_ASSISTANTS_JSON, serialized).apply();
        writeCustomEnginesToDisk(serialized);
        if (id.equals(prefs.getString(KEY_ACTIVE_ASSISTANT, ""))) {
            setActiveEngine(BUILT_IN_ENGINES[0].id);
        }
        syncTerminalRegistrationIfEnabled();
        return true;
    }

    private void writeCustomEnginesToDisk(String serialized) {
        long maxMtime = -1L;
        File primary = new File(TermuxConstants.TERMUX_HOME_DIR_PATH, ".xyzide/custom_assistants.json");
        writeSmallText(primary, serialized);
        if (primary.isFile()) maxMtime = primary.lastModified();
        for (File f : CLIAgentManager.getCandidateXyzideFiles("custom_assistants.json")) {
            if (f.isFile() && !f.equals(primary)) {
                writeSmallText(f, serialized);
                if (f.lastModified() > maxMtime) maxMtime = f.lastModified();
            }
        }
        if (maxMtime >= 0) {
            prefs.edit().putLong(KEY_CUSTOM_ASSISTANTS_MTIME, maxMtime).apply();
        }
    }

    public boolean isEngineInstalled(AssistantEngine engine) {
        if (engine == null || engine.binaryName == null || engine.binaryName.isEmpty()) return false;
        CLIAgentManager cli = new CLIAgentManager(context);
        return cli.isBinaryInstalledInRunEnv(engine.binaryName);
    }

    /** Batch-check installed flags for all engines in a single probe pass. */
    public boolean[] getInstalledFlagsBatch(List<AssistantEngine> engines) {
        boolean[] flags = new boolean[engines == null ? 0 : engines.size()];
        if (engines == null || engines.isEmpty()) return flags;
        List<String> bins = new ArrayList<>();
        for (AssistantEngine e : engines) {
            if (e != null && e.binaryName != null && !e.binaryName.isEmpty()) {
                bins.add(e.binaryName);
            }
        }
        java.util.Set<String> found = new CLIAgentManager(context).probeBinariesInRunEnv(bins);
        for (int i = 0; i < engines.size(); i++) {
            AssistantEngine e = engines.get(i);
            flags[i] = e != null && e.binaryName != null && found.contains(e.binaryName.trim());
        }
        return flags;
    }

    static String generateCustomAssistantId(String name, List<AssistantEngine> existing) {
        String slug = (name == null ? "assistant" : name.toLowerCase(Locale.US))
                .replaceAll("[^a-z0-9]+", "_")
                .replaceAll("^_+|_+$", "");
        if (slug.isEmpty()) slug = "assistant";
        String candidate = "pa_" + slug;
        int n = 2;
        while (containsEngineId(existing, candidate)) {
            candidate = "pa_" + slug + "_" + n++;
        }
        return candidate;
    }

    private static boolean containsEngineId(List<AssistantEngine> list, String id) {
        for (AssistantEngine e : BUILT_IN_ENGINES) {
            if (e.id.equals(id)) return true;
        }
        if (list != null) {
            for (AssistantEngine e : list) {
                if (e.id.equals(id)) return true;
            }
        }
        return false;
    }

    public static String serializeCustomEngines(List<AssistantEngine> list) {
        StringBuilder sb = new StringBuilder();
        sb.append('[');
        if (list != null) {
            for (int i = 0; i < list.size(); i++) {
                AssistantEngine e = list.get(i);
                if (i > 0) sb.append(',');
                sb.append('{')
                        .append("\"id\":").append(OpenCodeLink.MiniJson.quote(e.id)).append(',')
                        .append("\"name\":").append(OpenCodeLink.MiniJson.quote(e.name)).append(',')
                        .append("\"emoji\":").append(OpenCodeLink.MiniJson.quote(e.emoji)).append(',')
                        .append("\"description\":").append(OpenCodeLink.MiniJson.quote(e.description)).append(',')
                        .append("\"binaryName\":").append(OpenCodeLink.MiniJson.quote(e.binaryName)).append(',')
                        .append("\"installCommand\":").append(OpenCodeLink.MiniJson.quote(e.installCommand)).append(',')
                        .append("\"startCommand\":").append(OpenCodeLink.MiniJson.quote(e.startCommand))
                        .append('}');
            }
        }
        sb.append(']');
        return sb.toString();
    }

    public static List<AssistantEngine> parseCustomEngines(String json) {
        List<AssistantEngine> result = new ArrayList<>();
        if (json == null || json.trim().isEmpty()) return result;
        try {
            Object parsed = OpenCodeLink.MiniJson.parse(json);
            List<Object> arr = OpenCodeLink.MiniJson.asList(parsed);
            if (arr == null) return result;
            for (Object item : arr) {
                Map<String, Object> m = OpenCodeLink.MiniJson.asMap(item);
                if (m == null) continue;
                String id = OpenCodeLink.MiniJson.str(m, "id");
                String name = OpenCodeLink.MiniJson.str(m, "name");
                if (id == null || id.isEmpty() || name == null || name.isEmpty()) continue;
                String emoji = OpenCodeLink.MiniJson.str(m, "emoji");
                String desc = OpenCodeLink.MiniJson.str(m, "description");
                String bin = OpenCodeLink.MiniJson.str(m, "binaryName");
                String install = OpenCodeLink.MiniJson.str(m, "installCommand");
                String start = OpenCodeLink.MiniJson.str(m, "startCommand");
                if ((bin == null || bin.isEmpty()) && start != null) {
                    bin = CLIAgentManager.inferBinaryName(start);
                }
                result.add(new AssistantEngine(
                        id, name,
                        (emoji == null || emoji.isEmpty()) ? "🤖" : emoji,
                        desc == null ? "Custom Personal AI Assistant" : desc,
                        bin == null ? "" : bin,
                        install == null ? "" : install,
                        start == null ? "" : start,
                        "", start == null ? "" : start, true
                ));
            }
        } catch (Exception ignored) {
        }
        return result;
    }

    // ------------------------------------------------------------------
    // Easy + Advanced Config
    // ------------------------------------------------------------------

    public AssistantConfig getConfig() {
        syncConfigFromDiskIfNewer();
        AssistantConfig cfg = new AssistantConfig();
        cfg.displayName = prefs.getString(KEY_DISPLAY_NAME, "Personal Assistant");
        cfg.provider = prefs.getString(KEY_PROVIDER, "openai");
        cfg.modelName = prefs.getString(KEY_MODEL, defaultModelForProvider(cfg.provider));
        cfg.apiKey = prefs.getString(KEY_API_KEY, "");
        cfg.language = prefs.getString(KEY_LANGUAGE, "auto");
        cfg.tone = prefs.getString(KEY_TONE, "friendly");
        cfg.showInTerminalSelector = prefs.getBoolean(KEY_SHOW_IN_SPINNER, false);

        cfg.systemPrompt = prefs.getString(KEY_SYSTEM_PROMPT, "");
        cfg.customBaseUrl = prefs.getString(KEY_CUSTOM_BASE_URL, "");
        cfg.temperature = prefs.getFloat(KEY_TEMPERATURE, 0.7f);
        cfg.maxTokens = prefs.getInt(KEY_MAX_TOKENS, 4096);
        cfg.maxToolSteps = prefs.getInt(KEY_MAX_STEPS, 15);
        cfg.gatewayPort = prefs.getInt(KEY_GATEWAY_PORT, 18789);
        cfg.backgroundDaemon = prefs.getBoolean(KEY_BG_DAEMON, false);
        cfg.wakeLock = prefs.getBoolean(KEY_WAKE_LOCK, false);
        cfg.confirmRiskyActions = prefs.getBoolean(KEY_CONFIRM_RISKY, true);
        cfg.memoryEnabled = prefs.getBoolean(KEY_MEMORY_ENABLED, true);
        cfg.heartbeatMinutes = prefs.getInt(KEY_HEARTBEAT_MINUTES, 0);
        cfg.workspacePath = prefs.getString(KEY_WORKSPACE_PATH, getDefaultWorkspaceDir().getAbsolutePath());
        cfg.extraFlags = prefs.getString(KEY_EXTRA_FLAGS, "");
        cfg.extraEnvVars = prefs.getString(KEY_EXTRA_ENV, "");
        return cfg;
    }

    public void saveConfig(AssistantConfig cfg) {
        if (cfg == null) return;
        float temp = Math.max(0.0f, Math.min(2.0f, cfg.temperature));
        int tokens = Math.max(128, Math.min(200000, cfg.maxTokens));
        int steps = Math.max(1, Math.min(200, cfg.maxToolSteps));
        int port = (cfg.gatewayPort >= 1024 && cfg.gatewayPort <= 65535) ? cfg.gatewayPort : 18789;
        int heartbeat = Math.max(0, Math.min(1440, cfg.heartbeatMinutes));

        prefs.edit()
                .putString(KEY_DISPLAY_NAME, safeTrim(cfg.displayName, "Personal Assistant"))
                .putString(KEY_PROVIDER, safeTrim(cfg.provider, "openai"))
                .putString(KEY_MODEL, safeTrim(cfg.modelName, defaultModelForProvider(cfg.provider)))
                .putString(KEY_API_KEY, cfg.apiKey == null ? "" : cfg.apiKey.trim())
                .putString(KEY_LANGUAGE, safeTrim(cfg.language, "auto"))
                .putString(KEY_TONE, safeTrim(cfg.tone, "friendly"))
                .putBoolean(KEY_SHOW_IN_SPINNER, cfg.showInTerminalSelector)
                .putString(KEY_SYSTEM_PROMPT, cfg.systemPrompt == null ? "" : cfg.systemPrompt.trim())
                .putString(KEY_CUSTOM_BASE_URL, cfg.customBaseUrl == null ? "" : cfg.customBaseUrl.trim())
                .putFloat(KEY_TEMPERATURE, temp)
                .putInt(KEY_MAX_TOKENS, tokens)
                .putInt(KEY_MAX_STEPS, steps)
                .putInt(KEY_GATEWAY_PORT, port)
                .putBoolean(KEY_BG_DAEMON, cfg.backgroundDaemon)
                .putBoolean(KEY_WAKE_LOCK, cfg.wakeLock)
                .putBoolean(KEY_CONFIRM_RISKY, cfg.confirmRiskyActions)
                .putBoolean(KEY_MEMORY_ENABLED, cfg.memoryEnabled)
                .putInt(KEY_HEARTBEAT_MINUTES, heartbeat)
                .putString(KEY_WORKSPACE_PATH, safeTrim(cfg.workspacePath, getDefaultWorkspaceDir().getAbsolutePath()))
                .putString(KEY_EXTRA_FLAGS, cfg.extraFlags == null ? "" : cfg.extraFlags.trim())
                .putString(KEY_EXTRA_ENV, cfg.extraEnvVars == null ? "" : cfg.extraEnvVars.trim())
                .apply();

        syncAssistantFilesOnDisk();
        syncTerminalRegistrationIfEnabled();
    }

    public void resetDefaults() {
        prefs.edit()
                .remove(KEY_DISPLAY_NAME)
                .remove(KEY_PROVIDER)
                .remove(KEY_MODEL)
                .remove(KEY_LANGUAGE)
                .remove(KEY_TONE)
                .remove(KEY_SYSTEM_PROMPT)
                .remove(KEY_CUSTOM_BASE_URL)
                .remove(KEY_TEMPERATURE)
                .remove(KEY_MAX_TOKENS)
                .remove(KEY_MAX_STEPS)
                .remove(KEY_GATEWAY_PORT)
                .remove(KEY_BG_DAEMON)
                .remove(KEY_WAKE_LOCK)
                .remove(KEY_CONFIRM_RISKY)
                .remove(KEY_MEMORY_ENABLED)
                .remove(KEY_HEARTBEAT_MINUTES)
                .remove(KEY_WORKSPACE_PATH)
                .remove(KEY_EXTRA_FLAGS)
                .remove(KEY_EXTRA_ENV)
                .apply();
        syncAssistantFilesOnDisk();
    }

    public static String defaultModelForProvider(String provider) {
        if (provider == null) return "gpt-4o";
        switch (provider) {
            case "anthropic": return "claude-sonnet-4-5";
            case "gemini": return "gemini-2.5-flash";
            case "openrouter": return "deepseek/deepseek-chat-v3-0324:free";
            case "groq": return "llama-3.3-70b-versatile";
            case "ollama": return "qwen2.5-coder:7b";
            case "9router": return "kr/claude-sonnet-4.5";
            case "cerebras": return "llama-3.3-70b";
            case "nvidia": return "meta/llama-3.3-70b-instruct";
            case "github_models": return "gpt-4o";
            case "mistral": return "codestral-latest";
            default: return "gpt-4o";
        }
    }

    public static String[] suggestedModelsForProvider(String provider) {
        if (provider == null) return new String[]{"gpt-4o", "gpt-4o-mini", "o3-mini"};
        switch (provider) {
            case "anthropic":
                return new String[]{"claude-sonnet-4-5", "claude-3-5-haiku-latest", "claude-opus-4-1"};
            case "gemini":
                return new String[]{"gemini-2.5-flash", "gemini-2.5-pro", "gemini-2.0-flash"};
            case "openrouter":
                return new String[]{"deepseek/deepseek-chat-v3-0324:free", "qwen/qwen3-coder:free", "google/gemini-2.0-flash-exp:free", "anthropic/claude-sonnet-4.5"};
            case "groq":
                return new String[]{"llama-3.3-70b-versatile", "qwen/qwen3-32b", "llama-3.1-8b-instant"};
            case "ollama":
                return new String[]{"qwen2.5-coder:7b", "llama3.2:3b", "deepseek-r1:8b"};
            case "9router":
                return new String[]{"kr/claude-sonnet-4.5", "kr/glm-5", "oc/big-pickle", "vertex/gemini-2.5-pro"};
            case "cerebras":
                return new String[]{"llama-3.3-70b", "qwen-3-32b", "llama3.1-8b"};
            case "nvidia":
                return new String[]{"meta/llama-3.3-70b-instruct", "deepseek-ai/deepseek-r1", "qwen/qwen2.5-coder-32b-instruct"};
            case "github_models":
                return new String[]{"gpt-4o", "gpt-4o-mini", "DeepSeek-R1"};
            case "mistral":
                return new String[]{"codestral-latest", "mistral-small-latest", "open-mistral-nemo"};
            default:
                return new String[]{"gpt-4o", "gpt-4o-mini", "gpt-4.1"};
        }
    }

    public static String defaultBaseUrlForProvider(String provider) {
        if (provider == null) return "";
        switch (provider) {
            case "openrouter": return "https://openrouter.ai/api/v1";
            case "groq": return "https://api.groq.com/openai/v1";
            case "gemini": return "https://generativelanguage.googleapis.com/v1beta/openai/";
            case "ollama": return "http://127.0.0.1:11434/v1";
            case "9router": return "http://127.0.0.1:20128/v1";
            case "cerebras": return "https://api.cerebras.ai/v1";
            case "nvidia": return "https://integrate.api.nvidia.com/v1";
            case "github_models": return "https://models.inference.ai.azure.com";
            case "mistral": return "https://api.mistral.ai/v1";
            default: return "";
        }
    }

    // ------------------------------------------------------------------
    // Disk context, memory, CLI shim, and terminal sync
    // ------------------------------------------------------------------

    public static File getDefaultWorkspaceDir() {
        return new File(TermuxConstants.TERMUX_HOME_DIR_PATH, "assistant-workspace");
    }

    public static File getAssistantContextFile() {
        return new File(TermuxConstants.TERMUX_HOME_DIR_PATH, ".xyzide/assistant_context.md");
    }

    public static File getAssistantMemoryFile() {
        return new File(TermuxConstants.TERMUX_HOME_DIR_PATH, ".xyzide/assistant_memory.md");
    }

    public static File getAssistantConfigFile() {
        return new File(TermuxConstants.TERMUX_HOME_DIR_PATH, ".xyzide/assistant_config.json");
    }

    public String readMemoryText() {
        return readSmallText(getAssistantMemoryFile());
    }

    public void writeMemoryText(String content) {
        writeSmallText(getAssistantMemoryFile(), content == null ? "" : content);
    }

    /** Pull updates written on disk by coding agents via {@code xyzide-assist config set}. */
    public void syncConfigFromDiskIfNewer() {
        File newest = null;
        long maxMtime = -1L;
        for (File f : CLIAgentManager.getCandidateXyzideFiles("assistant_config.json")) {
            if (f.isFile() && f.lastModified() >= maxMtime) {
                maxMtime = f.lastModified();
                newest = f;
            }
        }
        if (newest == null) return;
        long savedMtime = prefs.getLong(KEY_CONFIG_DISK_MTIME, -1L);
        if (maxMtime == savedMtime) return;
        try {
            Map<String, Object> m = OpenCodeLink.MiniJson.asMap(
                    OpenCodeLink.MiniJson.parse(readSmallText(newest)));
            if (m != null) {
                SharedPreferences.Editor ed = prefs.edit();
                String engine = OpenCodeLink.MiniJson.str(m, "activeAssistant");
                if (engine != null && !engine.trim().isEmpty()) ed.putString(KEY_ACTIVE_ASSISTANT, engine.trim());
                String dn = OpenCodeLink.MiniJson.str(m, "displayName");
                if (dn != null && !dn.trim().isEmpty()) ed.putString(KEY_DISPLAY_NAME, dn.trim());
                String prov = OpenCodeLink.MiniJson.str(m, "provider");
                if (prov != null && !prov.trim().isEmpty()) ed.putString(KEY_PROVIDER, prov.trim());
                String model = OpenCodeLink.MiniJson.str(m, "modelName");
                if (model != null && !model.trim().isEmpty()) ed.putString(KEY_MODEL, model.trim());
                String apiKey = OpenCodeLink.MiniJson.str(m, "apiKey");
                if (apiKey != null && !apiKey.trim().isEmpty()) ed.putString(KEY_API_KEY, apiKey.trim());
                String baseUrl = OpenCodeLink.MiniJson.str(m, "customBaseUrl");
                if (baseUrl != null) ed.putString(KEY_CUSTOM_BASE_URL, baseUrl.trim());
                String lang = OpenCodeLink.MiniJson.str(m, "language");
                if (lang != null && !lang.trim().isEmpty()) ed.putString(KEY_LANGUAGE, lang.trim());
                String tone = OpenCodeLink.MiniJson.str(m, "tone");
                if (tone != null && !tone.trim().isEmpty()) ed.putString(KEY_TONE, tone.trim());
                String prompt = OpenCodeLink.MiniJson.str(m, "systemPrompt");
                if (prompt != null) ed.putString(KEY_SYSTEM_PROMPT, prompt.trim());
                String ws = OpenCodeLink.MiniJson.str(m, "workspacePath");
                if (ws != null && !ws.trim().isEmpty()) ed.putString(KEY_WORKSPACE_PATH, ws.trim());
                if (m.get("gatewayPort") instanceof Number) {
                    ed.putInt(KEY_GATEWAY_PORT, ((Number) m.get("gatewayPort")).intValue());
                }
                if (m.get("memoryEnabled") instanceof Boolean) {
                    ed.putBoolean(KEY_MEMORY_ENABLED, (Boolean) m.get("memoryEnabled"));
                }
                if (m.get("showInTerminalSelector") instanceof Boolean) {
                    ed.putBoolean(KEY_SHOW_IN_SPINNER, (Boolean) m.get("showInTerminalSelector"));
                }
                ed.putLong(KEY_CONFIG_DISK_MTIME, maxMtime);
                ed.apply();
            }
        } catch (Exception ignored) {
        }
    }

    public void syncAssistantFilesOnDisk() {
        AssistantConfig cfg = getConfig();
        AssistantPermissionManager permMgr = new AssistantPermissionManager(context);
        permMgr.syncPolicyFile();

        File ws = new File(cfg.workspacePath == null || cfg.workspacePath.isEmpty()
                ? getDefaultWorkspaceDir().getAbsolutePath() : cfg.workspacePath);
        if (!ws.exists()) ws.mkdirs();

        String md = buildSystemInstructionsMarkdown(cfg, permMgr.getAllModes());
        writeSmallText(getAssistantContextFile(), md);
        writeSmallText(new File(ws, "SOUL.md"), md);
        String cfgJson = serializeConfigJson(cfg);
        File cfgFile = getAssistantConfigFile();
        writeSmallText(cfgFile, cfgJson);
        for (File mirror : CLIAgentManager.getCandidateXyzideFiles("assistant_config.json")) {
            if (!mirror.equals(cfgFile) && mirror.isFile()) {
                writeSmallText(mirror, cfgJson);
            }
        }
        if (cfgFile.isFile()) {
            prefs.edit().putLong(KEY_CONFIG_DISK_MTIME, cfgFile.lastModified()).apply();
        }
        ensureAssistCliInstalled();
    }

    public void syncTerminalRegistrationIfEnabled() {
        // Keep Coding Agents and Personal AI Assistants strictly separate:
        // purge any legacy custom_assistant_* entries from Coding Agents.
        CLIAgentManager cli = new CLIAgentManager(context);
        for (AssistantEngine e : getAllEngines()) {
            cli.deleteCustomAgent("custom_assistant_" + e.id);
        }
    }

    public static String serializeConfigJson(AssistantConfig cfg) {
        return "{"
                + "\"displayName\":" + OpenCodeLink.MiniJson.quote(cfg.displayName) + ","
                + "\"provider\":" + OpenCodeLink.MiniJson.quote(cfg.provider) + ","
                + "\"modelName\":" + OpenCodeLink.MiniJson.quote(cfg.modelName) + ","
                + "\"language\":" + OpenCodeLink.MiniJson.quote(cfg.language) + ","
                + "\"tone\":" + OpenCodeLink.MiniJson.quote(cfg.tone) + ","
                + "\"temperature\":" + String.format(Locale.US, "%.2f", cfg.temperature) + ","
                + "\"maxTokens\":" + cfg.maxTokens + ","
                + "\"maxToolSteps\":" + cfg.maxToolSteps + ","
                + "\"gatewayPort\":" + cfg.gatewayPort + ","
                + "\"memoryEnabled\":" + cfg.memoryEnabled + ","
                + "\"confirmRiskyActions\":" + cfg.confirmRiskyActions + ","
                + "\"heartbeatMinutes\":" + cfg.heartbeatMinutes + ","
                + "\"workspacePath\":" + OpenCodeLink.MiniJson.quote(cfg.workspacePath)
                + "}";
    }

    public static String buildSystemInstructionsMarkdown(
            AssistantConfig cfg,
            Map<AssistantPermissionManager.CapabilityScope, AssistantPermissionManager.AccessMode> modes) {
        StringBuilder sb = new StringBuilder();
        sb.append("# Personal AI Assistant: ").append(cfg.displayName).append("\n\n");
        sb.append("- **Language Preference**: ").append(cfg.language).append("\n");
        sb.append("- **Tone / Style**: ").append(cfg.tone).append("\n");
        sb.append("- **Memory Enabled**: ").append(cfg.memoryEnabled).append("\n");
        if (cfg.heartbeatMinutes > 0) {
            sb.append("- **Heartbeat Check-in**: every ").append(cfg.heartbeatMinutes).append(" minutes\n");
        }
        sb.append("\n## Two-Machine Setup & Smart Task Splitting (Android + Virtual Linux)\n");
        sb.append("You operate across **two cooperating environments** on the user's phone — ALWAYS split work across them intelligently:\n");
        sb.append("1. **Virtual Linux (`$XYZIDE_MACHINE_LINUX`, this PRoot Ubuntu/Arch shell)**: Use for coding, builds, git, package installs, servers, data processing, scripts, and **all background tasks** (run long tasks asynchronously with `xyzide-assist bg run --name <job> --notify \"<cmd>\"` so the terminal stays responsive and notifies Android on completion).\n");
        sb.append("2. **Android Phone (`$XYZIDE_MACHINE_MOBILE`, host mobile OS)**: Use via `xyzide-assist` whenever the user asks for mobile/device actions: opening installed Android apps (`apps` / `launch-app`), checking battery/device/active app (`device`), reading/tapping/typing/scrolling UI (`screen` / `tap` / `type` / `scroll` / `nav`), posting notifications (`notify`), setting alarms (`alarm`), clipboard (`clipboard`), or opening URLs in phone browser (`open`).\n");
        sb.append("- **Hybrid Requests**: Split seamlessly — launch background/coding/heavy steps in Virtual Linux (`bg run --notify`) while performing immediate mobile app/UI/notification actions on Android.\n");
        sb.append("\n## Android Permission Policy (MUST OBEY)\n");
        if (modes != null) {
            for (AssistantPermissionManager.CapabilityScope s : AssistantPermissionManager.CapabilityScope.values()) {
                AssistantPermissionManager.AccessMode m = modes.get(s);
                if (m == null) m = s.balancedDefault;
                sb.append("- `").append(s.key).append("` (").append(s.title).append("): **")
                        .append(m.label.toUpperCase(Locale.US)).append("**\n");
            }
        }
        sb.append("\n## Device Bridge & Linux Background CLI (`xyzide-assist`)\n");
        sb.append("Use `xyzide-assist` in your shell to control Android & manage background Linux tasks (enforced by Permission Manager):\n");
        sb.append("- `xyzide-assist status` / `xyzide-assist device` — bridge health, battery, active Android app & Linux status\n");
        sb.append("- `xyzide-assist apps [filter]` — list installed launchable Android apps\n");
        sb.append("- `xyzide-assist launch-app \"AppName\"` — open a local Android app\n");
        sb.append("- `xyzide-assist call \"198\"` — call or dial a phone number on Android\n");
        sb.append("- `xyzide-assist screen` / `tap --text \"Button\"` / `type \"text\"` / `scroll down|up` / `nav back|home` — phone control (if Accessibility Allowed)\n");
        sb.append("- `xyzide-assist notify --title \"Title\" --body \"Message\"` — post Android notification\n");
        sb.append("- `xyzide-assist api battery-status|wifi-connectioninfo|volume|toast|vibrate|torch` — approved Termux:API-compatible phone actions; for example `api toast \"Done\"`, `api volume --stream music --volume 6`, or `api torch on`\n");
        sb.append("- `xyzide-assist clipboard get` / `xyzide-assist clipboard set \"text\"` — Android clipboard\n");
        sb.append("- `xyzide-assist open \"https://...\"` — open URL or Android URI\n");
        sb.append("- `xyzide-assist alarm --hour 7 --min 30 --label \"Wake up\"` — set device alarm\n");
        sb.append("- `xyzide-assist memory add \"note\"` / `xyzide-assist memory list` — personal memory\n");
        sb.append("- `xyzide-assist bg run [--name job] [--notify] \"<linux cmd>\"` | `bg list` | `bg logs <job>` | `bg stop <job>` — run background tasks in Virtual Linux\n");
        sb.append("- `xyzide-assist permissions` — view live capability modes\n");
        sb.append("\n## Cross-Configuring Coding Agents (`xyzide-agent`)\n");
        sb.append("As a Personal AI Assistant, you can ALSO install, register, enable, or select Coding Agents:\n");
        sb.append("- `xyzide-agent list` — list custom/registered coding agents\n");
        sb.append("- `xyzide-agent install --name \"Agent Name\" --install \"<cmd>\" --start \"<cmd>\" --bin \"<bin>\"`\n");
        sb.append("- `xyzide-agent register --name \"Agent Name\" --start \"<cmd>\" --bin \"<bin>\"`\n");
        sb.append("- `xyzide-agent enable <id>` / `xyzide-agent disable <id>` / `xyzide-agent select <id>`\n");
        if (cfg.systemPrompt != null && !cfg.systemPrompt.trim().isEmpty()) {
            sb.append("\n## Custom User Instructions\n").append(cfg.systemPrompt.trim()).append("\n");
        }
        return sb.toString();
    }

    /**
     * Build exported shell variables for provider keys, model, base URL, assistant config,
     * and the local Android bridge token (pure & unit-testable).
     */
    public static String buildEnvExportPrefix(AssistantConfig cfg, int bridgePort, String bridgeToken) {
        StringBuilder sb = new StringBuilder();
        if (cfg == null) return "";
        if (cfg.apiKey != null && !cfg.apiKey.isEmpty()) {
            String qKey = CLIAgentManager.singleQuote(cfg.apiKey);
            switch (cfg.provider == null ? "" : cfg.provider) {
                case "anthropic":
                    sb.append("export ANTHROPIC_API_KEY=").append(qKey).append("; ");
                    break;
                case "gemini":
                    sb.append("export GEMINI_API_KEY=").append(qKey)
                            .append(" GOOGLE_API_KEY=").append(qKey).append("; ");
                    break;
                case "openrouter":
                    sb.append("export OPENROUTER_API_KEY=").append(qKey)
                            .append(" OPENAI_API_KEY=").append(qKey).append("; ");
                    break;
                case "groq":
                    sb.append("export GROQ_API_KEY=").append(qKey)
                            .append(" OPENAI_API_KEY=").append(qKey).append("; ");
                    break;
                case "cerebras":
                    sb.append("export CEREBRAS_API_KEY=").append(qKey)
                            .append(" OPENAI_API_KEY=").append(qKey).append("; ");
                    break;
                case "nvidia":
                    sb.append("export NVIDIA_API_KEY=").append(qKey)
                            .append(" OPENAI_API_KEY=").append(qKey).append("; ");
                    break;
                case "mistral":
                    sb.append("export MISTRAL_API_KEY=").append(qKey)
                            .append(" OPENAI_API_KEY=").append(qKey).append("; ");
                    break;
                case "9router":
                    sb.append("export OPENAI_API_KEY=").append(qKey)
                            .append(" ANTHROPIC_AUTH_TOKEN=").append(qKey)
                            .append(" ANTHROPIC_API_KEY=").append(qKey).append("; ");
                    break;
                default:
                    sb.append("export OPENAI_API_KEY=").append(qKey).append("; ");
                    break;
            }
        }
        String baseUrl = (cfg.customBaseUrl != null && !cfg.customBaseUrl.isEmpty())
                ? cfg.customBaseUrl : defaultBaseUrlForProvider(cfg.provider);
        if (baseUrl != null && !baseUrl.isEmpty()) {
            String qUrl = CLIAgentManager.singleQuote(baseUrl);
            sb.append("export OPENAI_BASE_URL=").append(qUrl);
            if ("ollama".equals(cfg.provider)) {
                sb.append(" OLLAMA_HOST=").append(qUrl.replace("/v1", ""));
            } else if ("9router".equals(cfg.provider)) {
                sb.append(" ANTHROPIC_BASE_URL=").append(qUrl);
            }
            sb.append("; ");
        }
        if (cfg.modelName != null && !cfg.modelName.isEmpty()) {
            sb.append("export XYZIDE_ASSISTANT_MODEL=").append(CLIAgentManager.singleQuote(cfg.modelName)).append("; ");
        }
        sb.append("export XYZIDE_ASSISTANT_NAME=").append(CLIAgentManager.singleQuote(cfg.displayName))
                .append(" XYZIDE_ASSISTANT_LANG=").append(CLIAgentManager.singleQuote(cfg.language))
                .append(" XYZIDE_ASSISTANT_PORT=").append(cfg.gatewayPort)
                .append(" XYZIDE_DUAL_MACHINE=1")
                .append(" XYZIDE_MACHINE_MOBILE='android'")
                .append(" XYZIDE_MACHINE_LINUX='proot-linux'")
                .append("; ");
        if (bridgePort > 0 && bridgeToken != null && !bridgeToken.isEmpty()) {
            sb.append("export XYZIDE_ASSIST_URL=").append(CLIAgentManager.singleQuote("http://127.0.0.1:" + bridgePort))
                    .append(" XYZIDE_ASSIST_TOKEN=").append(CLIAgentManager.singleQuote(bridgeToken))
                    .append("; ");
        }
        if (cfg.extraEnvVars != null && !cfg.extraEnvVars.trim().isEmpty()) {
            String[] lines = cfg.extraEnvVars.split("\\r?\\n");
            for (String line : lines) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                int eq = trimmed.indexOf('=');
                if (eq <= 0) continue;
                String k = trimmed.substring(0, eq).trim();
                String v = trimmed.substring(eq + 1).trim();
                if (k.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                    sb.append("export ").append(k).append('=').append(CLIAgentManager.singleQuote(v)).append("; ");
                }
            }
        }
        return sb.toString();
    }

    public static String buildRawStartCommand(AssistantEngine engine, AssistantConfig cfg, String prompt) {
        String base = (engine == null || engine.startCommand == null || engine.startCommand.trim().isEmpty())
                ? "bash" : engine.startCommand.trim();
        if (cfg != null && cfg.extraFlags != null && !cfg.extraFlags.trim().isEmpty()) {
            base = base + " " + cfg.extraFlags.trim();
        }
        if (prompt != null && !prompt.trim().isEmpty()) {
            String cleanPrompt = CLIAgentManager.singleQuote(prompt.trim());
            if ("openclaw".equals(engine != null ? engine.id : "")) {
                return "openclaw agent --local -m " + cleanPrompt + " || openclaw agent -m " + cleanPrompt + " || " + base;
            }
            return base + " -p " + cleanPrompt;
        }
        return base;
    }

    public String buildInstallCommand(AssistantEngine engine) {
        String raw = engine == null ? "" : engine.installCommand;
        if (raw == null || raw.trim().isEmpty()) {
            return "echo 'No install command configured.'";
        }
        // Do NOT wrapForWorkshop here: AgentRunner.run() and SetupWizardActivity already wrap once.
        return CLIAgentManager.shellPrelude() + CLIAgentManager.prepareCustomInstallCommand(raw);
    }

    public String buildLaunchCommand(AssistantEngine engine, String prompt, boolean gatewayMode) {
        syncAssistantFilesOnDisk();
        AssistantConfig cfg = getConfig();
        String ws = (cfg.workspacePath == null || cfg.workspacePath.isEmpty())
                ? getDefaultWorkspaceDir().getAbsolutePath() : cfg.workspacePath;

        String rawStart;
        if (gatewayMode && engine != null && engine.gatewayStartCommand != null && !engine.gatewayStartCommand.isEmpty()) {
            rawStart = engine.gatewayStartCommand.replace("{port}", String.valueOf(cfg.gatewayPort));
        } else {
            rawStart = buildRawStartCommand(engine, cfg, prompt)
                    .replace("{port}", String.valueOf(cfg.gatewayPort));
        }

        String envPrefix = buildEnvExportPrefix(cfg,
                AssistantBridgeServer.getActivePort(), AssistantBridgeServer.getActiveToken());
        // Terminal sessions already run inside the selected PRoot distro. Keep launches
        // lean: the installer prelude performs package setup and writes xdg-open helpers,
        // neither of which should run again every time an assistant is opened.
        return "export PATH=\"$HOME/.local/bin:$HOME/.opencode/bin:$HOME/.grok/bin:$HOME/.npm-global/bin:$PATH\"; "
                + CLIAgentManager.cdWorkspaceShell(ws)
                + envPrefix
                + rawStart;
    }

    public void ensureAssistCliInstalled() {
        String script = buildAssistCliScript();
        List<File> targets = new ArrayList<>();
        File prefixBin = new File(TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH);
        if (prefixBin.isDirectory()) targets.add(new File(prefixBin, "xyzide-assist"));
        File homeDir = new File(TermuxConstants.TERMUX_HOME_DIR_PATH);
        if (homeDir.isDirectory()) targets.add(new File(homeDir, ".local/bin/xyzide-assist"));
        for (String distro : CLIAgentManager.WORKSHOP_DISTRO_CHOICES) {
            for (String rootfsPath : new String[]{
                    CLIAgentManager.containerRootfsPath(distro),
                    CLIAgentManager.legacyRootfsPath(distro)}) {
                File rootfs = new File(rootfsPath);
                if (!rootfs.isDirectory()) continue;
                targets.add(new File(rootfs, "root/.local/bin/xyzide-assist"));
                File usrLocalBin = new File(rootfs, "usr/local/bin");
                if (usrLocalBin.isDirectory()) targets.add(new File(usrLocalBin, "xyzide-assist"));
            }
        }
        for (File target : targets) {
            try {
                File parent = target.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                try (FileOutputStream fos = new FileOutputStream(target)) {
                    fos.write(script.getBytes(StandardCharsets.UTF_8));
                }
                target.setExecutable(true, false);
            } catch (Exception ignored) {
            }
        }
    }

    /** Generate the bash helper {@code xyzide-assist} callable inside Termux & PRoot distros. */
    public static String buildAssistCliScript() {
        String bridgeFile = new File(TermuxConstants.TERMUX_HOME_DIR_PATH, ".xyzide/assistant_bridge.json").getAbsolutePath();
        String permFile = AssistantPermissionManager.getPolicyFile().getAbsolutePath();
        String memFile = getAssistantMemoryFile().getAbsolutePath();
        String cfgFile = getAssistantConfigFile().getAbsolutePath();
        String customFile = new File(TermuxConstants.TERMUX_HOME_DIR_PATH, ".xyzide/custom_assistants.json").getAbsolutePath();
        return "#!/usr/bin/env bash\n"
                + "# Xyz.IDE xyzide-assist v" + ASSIST_CLI_VERSION + "\n"
                + "set -e\n"
                + "BRIDGE_FILE=\"${XYZIDE_BRIDGE_FILE:-" + bridgeFile + "}\"\n"
                + "PERM_FILE=\"" + permFile + "\"\n"
                + "MEM_FILE=\"" + memFile + "\"\n"
                + "CFG_FILE=\"${XYZIDE_ASSIST_CFG:-" + cfgFile + "}\"\n"
                + "CUSTOM_PA_FILE=\"${XYZIDE_ASSIST_CUSTOM:-" + customFile + "}\"\n"
                + "load_bridge() {\n"
                + "  if [ -n \"$XYZIDE_ASSIST_URL\" ] && [ -n \"$XYZIDE_ASSIST_TOKEN\" ]; then return 0; fi\n"
                + "  local bf=\"\"\n"
                + "  for cand in \"$BRIDGE_FILE\" \"$HOME/.xyzide/assistant_bridge.json\"; do\n"
                + "    if [ -f \"$cand\" ]; then bf=\"$cand\"; break; fi\n"
                + "  done\n"
                + "  if [ -n \"$bf\" ]; then\n"
                + "    local p t\n"
                + "    p=$(grep -oE '\"port\"[[:space:]]*:[[:space:]]*[0-9]+' \"$bf\" | grep -oE '[0-9]+' | head -n1 || true)\n"
                + "    t=$(grep -oE '\"token\"[[:space:]]*:[[:space:]]*\"[^\"]+\"' \"$bf\" | sed -E 's/.*\"([^\"]+)\"$/\\1/' | head -n1 || true)\n"
                + "    [ -n \"$p\" ] && export XYZIDE_ASSIST_URL=\"http://127.0.0.1:$p\"\n"
                + "    [ -n \"$t\" ] && export XYZIDE_ASSIST_TOKEN=\"$t\"\n"
                + "  fi\n"
                + "}\n"
                + "call_bridge() {\n"
                + "  local method=\"$1\" path=\"$2\" body=\"$3\"\n"
                + "  load_bridge\n"
                + "  if [ -z \"$XYZIDE_ASSIST_URL\" ]; then\n"
                + "    echo 'Error: Xyz.IDE bridge is not running (open Terminal or Personal Assistant first).' >&2\n"
                + "    exit 1\n"
                + "  fi\n"
                + "  if command -v curl >/dev/null 2>&1; then\n"
                + "    local tmp code=0\n"
                + "    tmp=$(mktemp 2>/dev/null || printf '/tmp/xyz_assist_%s' \"$$\")\n"
                + "    if [ \"$method\" = \"GET\" ]; then\n"
                + "      code=$(curl -sS -o \"$tmp\" -w '%{http_code}' -H \"X-XYZIDE-Token: $XYZIDE_ASSIST_TOKEN\" \"$XYZIDE_ASSIST_URL$path\") || true\n"
                + "    else\n"
                + "      code=$(curl -sS -o \"$tmp\" -w '%{http_code}' -X \"$method\" -H \"X-XYZIDE-Token: $XYZIDE_ASSIST_TOKEN\" -H \"Content-Type: application/json\" -d \"$body\" \"$XYZIDE_ASSIST_URL$path\") || true\n"
                + "    fi\n"
                + "    [ -f \"$tmp\" ] && cat \"$tmp\"; rm -f \"$tmp\" 2>/dev/null || true\n"
                + "    case \"$code\" in 2*) return 0 ;; *) echo \" [HTTP $code]\" >&2; return 1 ;; esac\n"
                + "  elif command -v python3 >/dev/null 2>&1; then\n"
                + "    python3 - \"$method\" \"$XYZIDE_ASSIST_URL$path\" \"$XYZIDE_ASSIST_TOKEN\" \"$body\" <<'PY'\n"
                + "import sys, urllib.request, urllib.error\n"
                + "m, url, tok, body = sys.argv[1:5]\n"
                + "data = None if m == 'GET' else body.encode('utf-8')\n"
                + "hdrs = {'X-XYZIDE-Token': tok}\n"
                + "if data is not None: hdrs['Content-Type'] = 'application/json'\n"
                + "req = urllib.request.Request(url, data=data, headers=hdrs, method=m)\n"
                + "try:\n"
                + "    with urllib.request.urlopen(req, timeout=8) as r:\n"
                + "        sys.stdout.write(r.read().decode('utf-8', 'replace'))\n"
                + "except urllib.error.HTTPError as e:\n"
                + "    sys.stderr.write(e.read().decode('utf-8', 'replace') + '\\n'); sys.exit(1)\n"
                + "PY\n"
                + "  else\n"
                + "    echo 'Error: curl or python3 required to talk to Android bridge.' >&2; exit 1\n"
                + "  fi\n"
                + "}\n"
                + "json_esc() { printf '%s' \"$1\" | sed 's/\\\\/\\\\\\\\/g; s/\"/\\\\\"/g; s/$/\\\\n/' | tr -d '\\n' | sed 's/\\\\n$//'; }\n"
                + "cmd=\"${1:-help}\"; shift || true\n"
                + "case \"$cmd\" in\n"
                + "  status) call_bridge GET /health || true ; echo '' ;;\n"
                + "  device) call_bridge GET /device ; echo '' ;;\n"
                + "  apps)\n"
                + "    q=$(printf '%s' \"$*\" | sed 's/ /%20/g')\n"
                + "    if [ -n \"$q\" ]; then call_bridge GET \"/apps?q=$q\"; else call_bridge GET /apps; fi ; echo '' ;;\n"
                + "  engines)\n"
                + "    echo 'Built-in Personal Assistants: openclaw, hermes, nod, rakazo, openmausbot, openhuman'\n"
                + "    if [ -f \"$CUSTOM_PA_FILE\" ]; then cat \"$CUSTOM_PA_FILE\"; echo ''; fi ;;\n"
                + "  register-engine|install-engine)\n"
                + "    name=\"\" start=\"\" install_cmd=\"\" bin=\"\" desc=\"Custom Personal AI Assistant\" emoji=\"🤖\"\n"
                + "    while [ $# -gt 0 ]; do case \"$1\" in --name) name=\"$2\"; shift 2;; --start) start=\"$2\"; shift 2;; --install) install_cmd=\"$2\"; shift 2;; --bin) bin=\"$2\"; shift 2;; --desc) desc=\"$2\"; shift 2;; --emoji) emoji=\"$2\"; shift 2;; *) shift;; esac; done\n"
                + "    [ -n \"$name\" ] && [ -n \"$start\" ] || { echo 'Usage: xyzide-assist install-engine --name Name --install Cmd --start Cmd [--bin Bin]' >&2; exit 1; }\n"
                + "    if [ \"$cmd\" = \"install-engine\" ] && [ -n \"$install_cmd\" ]; then eval \"$install_cmd\"; fi\n"
                + "    mkdir -p \"$(dirname \"$CUSTOM_PA_FILE\")\"; [ -f \"$CUSTOM_PA_FILE\" ] || printf '[]' > \"$CUSTOM_PA_FILE\"\n"
                + "    python3 - \"$CUSTOM_PA_FILE\" \"$name\" \"$start\" \"$install_cmd\" \"$bin\" \"$desc\" \"$emoji\" <<'PY'\n"
                + "import json, re, sys\n"
                + "path, name, start, inst, binary, desc, emoji = sys.argv[1:8]\n"
                + "try: data = json.load(open(path, 'r', encoding='utf-8'))\n"
                + "except Exception: data = []\n"
                + "slug = re.sub(r'[^a-z0-9]+', '_', name.lower()).strip('_') or 'assistant'\n"
                + "cid = 'pa_' + slug\n"
                + "item = next((x for x in data if x.get('id') == cid or x.get('name','').lower() == name.lower()), None)\n"
                + "if item is None: item = {'id': cid}; data.append(item)\n"
                + "if not binary: binary = start.split()[0]\n"
                + "item.update({'name': name, 'emoji': emoji, 'description': desc, 'binaryName': binary, 'installCommand': inst, 'startCommand': start})\n"
                + "json.dump(data, open(path, 'w', encoding='utf-8'), ensure_ascii=False)\n"
                + "print('Registered assistant:', item['id'])\n"
                + "PY\n"
                + "    ;;\n"
                + "  config)\n"
                + "    sub=\"${1:-get}\"; [ $# -gt 0 ] && shift || true\n"
                + "    mkdir -p \"$(dirname \"$CFG_FILE\")\"; [ -f \"$CFG_FILE\" ] || printf '{}' > \"$CFG_FILE\"\n"
                + "    if [ \"$sub\" = \"get\" ]; then cat \"$CFG_FILE\"; echo '';\n"
                + "    elif [ \"$sub\" = \"set\" ]; then\n"
                + "      python3 - \"$CFG_FILE\" \"$@\" <<'PY'\n"
                + "import json, sys\n"
                + "path = sys.argv[1]; args = sys.argv[2:]\n"
                + "try: cfg = json.load(open(path, 'r', encoding='utf-8'))\n"
                + "except Exception: cfg = {}\n"
                + "i = 0\n"
                + "keymap = {'--engine':'activeAssistant','--name':'displayName','--provider':'provider','--model':'modelName','--key':'apiKey','--base-url':'customBaseUrl','--lang':'language','--tone':'tone','--prompt':'systemPrompt','--workspace':'workspacePath'}\n"
                + "while i + 1 < len(args):\n"
                + "    k, v = args[i], args[i+1]; i += 2\n"
                + "    if k in keymap: cfg[keymap[k]] = v\n"
                + "    elif k == '--port': cfg['gatewayPort'] = int(v)\n"
                + "    elif k == '--show-in-terminal': cfg['showInTerminalSelector'] = (v.lower() == 'true')\n"
                + "    elif k == '--memory': cfg['memoryEnabled'] = (v.lower() == 'true')\n"
                + "json.dump(cfg, open(path, 'w', encoding='utf-8'), ensure_ascii=False)\n"
                + "print('Updated assistant config:', path)\n"
                + "PY\n"
                + "    fi ;;\n"
                + "  permissions)\n"
                + "    sub=\"${1:-get}\"; [ $# -gt 0 ] && shift || true\n"
                + "    if [ \"$sub\" = \"set\" ]; then\n"
                + "      mkdir -p \"$(dirname \"$PERM_FILE\")\"; [ -f \"$PERM_FILE\" ] || printf '{\"profile\":\"balanced\",\"scopes\":{}}' > \"$PERM_FILE\"\n"
                + "      python3 - \"$PERM_FILE\" \"$@\" <<'PY'\n"
                + "import json, sys\n"
                + "path, args = sys.argv[1], sys.argv[2:]\n"
                + "try: d = json.load(open(path, 'r', encoding='utf-8'))\n"
                + "except Exception: d = {'profile':'balanced','scopes':{}}\n"
                + "scopes = d.setdefault('scopes', {})\n"
                + "all_s = ['shell','files','browser','intents','notifications','clipboard','memory','accessibility','background']\n"
                + "i = 0; req_scope = None; req_mode = None\n"
                + "while i + 1 < len(args):\n"
                + "    k, v = args[i], args[i+1]; i += 2\n"
                + "    if k == '--preset':\n"
                + "        d['profile'] = v\n"
                + "        for s in all_s:\n"
                + "            if v == 'power': scopes[s] = 'allow'\n"
                + "            elif v == 'safe': scopes[s] = 'allow' if s in ('browser','memory') else ('ask' if s == 'notifications' else 'deny')\n"
                + "            else: scopes[s] = 'allow' if s in ('browser','notifications','memory') else ('deny' if s == 'background' else 'ask')\n"
                + "    elif k == '--scope': req_scope = v\n"
                + "    elif k == '--mode': req_mode = v\n"
                + "if req_scope and req_mode: scopes[req_scope] = req_mode\n"
                + "json.dump(d, open(path, 'w', encoding='utf-8'), ensure_ascii=False)\n"
                + "print('Updated permissions:', path)\n"
                + "PY\n"
                + "    else\n"
                + "      cat \"$PERM_FILE\" 2>/dev/null || call_bridge GET /permissions ; echo ''\n"
                + "    fi ;;\n"
                + "  notify)\n"
                + "    title=\"Assistant\" body=\"\"\n"
                + "    while [ $# -gt 0 ]; do case \"$1\" in --title) title=\"$2\"; shift 2;; --body) body=\"$2\"; shift 2;; *) body=\"$body $1\"; shift;; esac; done\n"
                + "    call_bridge POST /notify \"{\\\"title\\\":\\\"$(json_esc \"$title\")\\\",\\\"body\\\":\\\"$(json_esc \"$body\")\\\"}\"\n"
                + "    echo '' ;;\n"
                + "  api)\n"
                + "    action=\"${1:-}\"; [ $# -gt 0 ] && shift || true\n"
                + "    case \"$action\" in\n"
                + "      battery-status|wifi-connectioninfo) body=\"{\\\"action\\\":\\\"$action\\\"}\" ;;\n"
                + "      toast) body=\"{\\\"action\\\":\\\"toast\\\",\\\"message\\\":\\\"$(json_esc \"$*\")\\\"}\" ;;\n"
                + "      vibrate) body=\"{\\\"action\\\":\\\"vibrate\\\",\\\"duration\\\":${1:-300}}\" ;;\n"
                + "      torch)\n"
                + "        case \"${1:-off}\" in on|true|1) enabled=true ;; off|false|0) enabled=false ;; *) echo 'Usage: xyzide-assist api torch on|off' >&2; exit 1 ;; esac\n"
                + "        body=\"{\\\"action\\\":\\\"torch\\\",\\\"enabled\\\":$enabled}\" ;;\n"
                + "      volume)\n"
                + "        stream=music value=\"\"\n"
                + "        while [ $# -gt 0 ]; do case \"$1\" in --stream) stream=\"$2\"; shift 2;; --volume) value=\"$2\"; shift 2;; *) echo 'Usage: xyzide-assist api volume [--stream music] [--volume 0..max]' >&2; exit 1;; esac; done\n"
                + "        body=\"{\\\"action\\\":\\\"volume\\\",\\\"stream\\\":\\\"$(json_esc \"$stream\")\\\"\"; [ -n \"$value\" ] && body=\"$body,\\\"volume\\\":$value\"; body=\"$body}\" ;;\n"
                + "      *) echo 'Usage: xyzide-assist api <battery-status|wifi-connectioninfo|toast|vibrate|volume|torch>' >&2; exit 1 ;;\n"
                + "    esac\n"
                + "    call_bridge POST /termux-api \"$body\"; echo '' ;;\n"
                + "  clipboard)\n"
                + "    sub=\"${1:-get}\"; shift || true\n"
                + "    if [ \"$sub\" = \"get\" ]; then call_bridge GET /clipboard; echo '';\n"
                + "    else call_bridge POST /clipboard \"{\\\"text\\\":\\\"$(json_esc \"$*\")\\\"}\"; echo ''; fi ;;\n"
                + "  open)\n"
                + "    call_bridge POST /open \"{\\\"url\\\":\\\"$(json_esc \"$1\")\\\"}\"; echo '' ;;\n"
                + "  launch-app)\n"
                + "    call_bridge POST /launch-app \"{\\\"target\\\":\\\"$(json_esc \"$*\")\\\"}\"; echo '' ;;\n"
                + "  call)\n"
                + "    call_bridge POST /call \"{\\\"number\\\":\\\"$(json_esc \"$*\")\\\"}\"; echo '' ;;\n"
                + "  screen)\n"
                + "    call_bridge GET /screen ; echo '' ;;\n"
                + "  tap)\n"
                + "    t=\"\" x=-1 y=-1\n"
                + "    while [ $# -gt 0 ]; do case \"$1\" in --text) t=\"$2\"; shift 2;; --x) x=\"$2\"; shift 2;; --y) y=\"$2\"; shift 2;; *) t=\"$*\"; break;; esac; done\n"
                + "    call_bridge POST /tap \"{\\\"text\\\":\\\"$(json_esc \"$t\")\\\",\\\"x\\\":$x,\\\"y\\\":$y}\"; echo '' ;;\n"
                + "  type)\n"
                + "    call_bridge POST /type \"{\\\"text\\\":\\\"$(json_esc \"$*\")\\\"}\"; echo '' ;;\n"
                + "  scroll)\n"
                + "    call_bridge POST /scroll \"{\\\"direction\\\":\\\"$(json_esc \"${1:-down}\")\\\"}\"; echo '' ;;\n"
                + "  nav)\n"
                + "    call_bridge POST /global \"{\\\"action\\\":\\\"$(json_esc \"$1\")\\\"}\"; echo '' ;;\n"
                + "  bg)\n"
                + "    JOBS_DIR=\"${XYZIDE_JOBS_DIR:-$HOME/.xyzide/jobs}\"; mkdir -p \"$JOBS_DIR\"\n"
                + "    sub=\"${1:-list}\"; [ $# -gt 0 ] && shift || true\n"
                + "    case \"$sub\" in\n"
                + "      run)\n"
                + "        jname=\"\" notify=0\n"
                + "        while [ $# -gt 0 ]; do case \"$1\" in --name) jname=\"$2\"; shift 2;; --notify) notify=1; shift;; *) break;; esac; done\n"
                + "        [ $# -gt 0 ] || { echo 'Usage: xyzide-assist bg run [--name job] [--notify] \"<linux command>\"' >&2; exit 1; }\n"
                + "        jcmd=\"$*\"\n"
                + "        [ -n \"$jname\" ] || jname=\"job_$(date +%s)_$$\"\n"
                + "        slug=$(printf '%s' \"$jname\" | tr '[:upper:] ' '[:lower:]_' | sed 's/[^a-z0-9_-]/_/g')\n"
                + "        logf=\"$JOBS_DIR/$slug.log\" pidf=\"$JOBS_DIR/$slug.pid\" runf=\"$JOBS_DIR/$slug.sh\"\n"
                + "        {\n"
                + "          echo '#!/usr/bin/env bash'\n"
                + "          printf 'cd %q 2>/dev/null || true\\n' \"$(pwd)\"\n"
                + "          printf '%s\\n' \"$jcmd\"\n"
                + "          echo 'rc=$?'\n"
                + "          printf 'echo \"[EXIT:$rc]\"\\n'\n"
                + "          if [ \"$notify\" -eq 1 ]; then\n"
                + "            printf '\"%s\" notify --title \"Linux Job Done\" --body \"%s finished (exit $rc)\" >/dev/null 2>&1 || true\\n' \"$0\" \"$slug\"\n"
                + "          fi\n"
                + "        } > \"$runf\" && chmod +x \"$runf\"\n"
                + "        nohup bash \"$runf\" > \"$logf\" 2>&1 </dev/null &\n"
                + "        echo $! > \"$pidf\"\n"
                + "        echo \"Started Linux background job '$slug' (pid=$(cat \"$pidf\"), log=$logf)\"\n"
                + "        ;;\n"
                + "      list)\n"
                + "        for pf in \"$JOBS_DIR\"/*.pid; do\n"
                + "          [ -f \"$pf\" ] || continue\n"
                + "          b=$(basename \"$pf\" .pid); pid=$(cat \"$pf\" 2>/dev/null || true)\n"
                + "          st=\"done\"; [ -n \"$pid\" ] && kill -0 \"$pid\" 2>/dev/null && st=\"running\"\n"
                + "          echo \"- $b: pid=$pid status=$st log=$JOBS_DIR/$b.log\"\n"
                + "        done\n"
                + "        ;;\n"
                + "      logs)\n"
                + "        b=$(printf '%s' \"${1:-}\" | sed 's/[^a-zA-Z0-9_-]//g'); n=\"${2:-80}\"; [ -n \"$b\" ] && [ -f \"$JOBS_DIR/$b.log\" ] && tail -n \"$n\" \"$JOBS_DIR/$b.log\" || echo 'Log not found.'\n"
                + "        ;;\n"
                + "      stop)\n"
                + "        b=$(printf '%s' \"${1:-}\" | sed 's/[^a-zA-Z0-9_-]//g'); pid=$([ -n \"$b\" ] && cat \"$JOBS_DIR/$b.pid\" 2>/dev/null || true)\n"
                + "        [ -n \"$pid\" ] && kill \"$pid\" 2>/dev/null && echo \"Stopped $b ($pid)\" || echo \"Not running: $b\"\n"
                + "        ;;\n"
                + "      *) echo 'Usage: xyzide-assist bg <run|list|logs|stop>' ;;\n"
                + "    esac ;;\n"
                + "  alarm)\n"
                + "    h=8 m=0 lbl=\"Assistant Alarm\"\n"
                + "    while [ $# -gt 0 ]; do case \"$1\" in --hour) h=\"$2\"; shift 2;; --min) m=\"$2\"; shift 2;; --label) lbl=\"$2\"; shift 2;; *) shift;; esac; done\n"
                + "    call_bridge POST /alarm \"{\\\"hour\\\":$h,\\\"min\\\":$m,\\\"label\\\":\\\"$(json_esc \"$lbl\")\\\"}\"; echo '' ;;\n"
                + "  memory)\n"
                + "    sub=\"${1:-list}\"; shift || true\n"
                + "    mkdir -p \"$(dirname \"$MEM_FILE\")\"; touch \"$MEM_FILE\"\n"
                + "    if [ \"$sub\" = \"add\" ]; then printf -- '- %s\\n' \"$*\" >> \"$MEM_FILE\"; echo 'Saved to memory.';\n"
                + "    else cat \"$MEM_FILE\"; fi ;;\n"
                + "  *)\n"
                + "    echo 'Usage: xyzide-assist <status|device|apps|launch-app|call|screen|tap|type|scroll|nav|notify|api|clipboard|open|alarm|memory|bg|engines|config|permissions>' ;;\n"
                + "esac\n";
    }

    private static String safeTrim(String v, String fallback) {
        if (v == null || v.trim().isEmpty()) return fallback;
        return v.trim();
    }

    static String readSmallText(File f) {
        if (f == null || !f.isFile()) return "";
        try (FileInputStream fis = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) > 0 && out.size() < 256 * 1024) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    private static void writeSmallText(File f, String text) {
        if (f == null) return;
        try {
            File p = f.getParentFile();
            if (p != null && !p.exists()) p.mkdirs();
            try (FileOutputStream fos = new FileOutputStream(f)) {
                fos.write((text == null ? "" : text).getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        }
    }
}
