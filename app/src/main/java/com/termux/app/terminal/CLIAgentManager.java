package com.termux.app.terminal;

import android.content.Context;
import android.content.SharedPreferences;

import com.termux.app.RepoCompatInstaller;
import com.termux.shared.termux.TermuxConstants;

import android.os.Handler;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * CLI Agent Manager — Manages launching and monitoring CLI-based AI coding agents
 * (Claude Code, Antigravity, Codex, etc.) as background Termux sessions.
 *
 * <p>Two ways to drive an agent:</p>
 * <ul>
 *   <li><b>Interactive</b> — {@link #buildLaunchCommand} types the agent's TUI into a real
 *       terminal session. Used by the terminal screen.</li>
 *   <li><b>GUI</b> — {@link #buildGuiPromptCommand} runs the agent non-interactively with a
 *       prompt so its output can be captured and rendered as chat. Used by Agent Chat.</li>
 * </ul>
 */
public class CLIAgentManager {

    private static final String PREFS_NAME = "cli_agent_prefs";
    private static final String KEY_SELECTED_AGENT = "selected_agent";
    private static final String KEY_CUSTOM_COMMAND = "custom_agent_command";
    private static final String KEY_GUI_COMMAND_PREFIX = "gui_command_";
    /** How long a shell probe of installed binaries stays valid. */
    private static final long PROBE_CACHE_TTL_MS = 5000;

    /** Hard cap for one probe process (install check or live-model query). */
    private static final long PROBE_TIMEOUT_MS = 30000;

    private final Context context;
    private final SharedPreferences prefs;

    private java.util.Map<String, FoundBinary> probeCache;
    private long probeCacheTime;

    /**
     * Represents a CLI coding agent that can be installed and run in the terminal.
     */
    public static class CLIAgent {
        public final String id;
        public final String name;
        public final String description;
        public final String binaryName;        // e.g. "claude", "aider"
        public final String installCommand;     // pip/npm install command
        public final String runCommandTemplate; // interactive command, may contain {prompt}/{workspace}
        /**
         * Non-interactive command used by the Agent Chat GUI. Must print the agent's answer to
         * stdout and exit. {@code {prompt}} is replaced with the user's prompt. An empty value
         * means "this agent has no known GUI mode" — the GUI opens the terminal instead.
         */
        public final String guiPromptTemplate;
        public final String iconEmoji;
        public final boolean isCustomAgent;

        public CLIAgent(String id, String name, String description, String binaryName,
                        String installCommand, String runCommandTemplate, String iconEmoji) {
            this(id, name, description, binaryName, installCommand, runCommandTemplate, "", iconEmoji, false);
        }

        public CLIAgent(String id, String name, String description, String binaryName,
                        String installCommand, String runCommandTemplate,
                        String guiPromptTemplate, String iconEmoji) {
            this(id, name, description, binaryName, installCommand, runCommandTemplate, guiPromptTemplate, iconEmoji, false);
        }

        public CLIAgent(String id, String name, String description, String binaryName,
                        String installCommand, String runCommandTemplate,
                        String guiPromptTemplate, String iconEmoji, boolean isCustomAgent) {
            this.id = id;
            this.name = name;
            this.description = description;
            this.binaryName = binaryName;
            this.installCommand = installCommand;
            this.runCommandTemplate = runCommandTemplate;
            this.guiPromptTemplate = guiPromptTemplate == null ? "" : guiPromptTemplate;
            this.iconEmoji = iconEmoji;
            this.isCustomAgent = isCustomAgent;
        }
    }

    /** All supported CLI agents */
    public static final CLIAgent[] AGENTS = {
        new CLIAgent(
            "claude_code",
            "Claude Code",
            "Anthropic's agentic coding CLI. Writes, edits, and debugs code autonomously.",
            "claude",
            CLIAgentManager.buildEnsureNodeLtsCommand() + "; if ! command -v claude &> /dev/null; then npm install -g @anthropic-ai/claude-code; fi",
            "claude",
            "claude -p \"{prompt}\" --dangerously-skip-permissions",
            "🟠"
        ),
        new CLIAgent(
            "antigravity",
            "Antigravity CLI",
            "Google DeepMind's advanced agentic coding assistant.",
            "agy",
            "if ! command -v agy &> /dev/null; then if ! curl --version >/dev/null 2>&1; then apt-get update && apt-get install -y curl ca-certificates || pkg install -y curl; fi; curl -fsSL https://antigravity.google/cli/install.sh | bash; { [ -x \"$HOME/.local/bin/agy\" ] && ln -sf \"$HOME/.local/bin/agy\" /usr/local/bin/agy 2>/dev/null; } || true; grep -qF '$HOME/.local/bin' ~/.bashrc 2>/dev/null || echo 'export PATH=\"$HOME/.local/bin:$PATH\"' >> ~/.bashrc; fi; export PATH=\"$HOME/.local/bin:" + TermuxConstants.TERMUX_HOME_DIR_PATH + "/.local/bin:/root/.local/bin:/usr/local/bin:$PATH\"; hash -r 2>/dev/null || true; command -v agy && agy --version || echo 'NOTE: installed but not on PATH yet — restart the terminal (exec $SHELL -l) or run: export PATH=\"$HOME/.local/bin:$PATH\"'",
            "export PATH=\"$HOME/.local/bin:$PATH\" && agy",
            "export PATH=\"$HOME/.local/bin:$PATH\" && agy -p \"{prompt}\" --dangerously-skip-permissions",
            "🔵"
        ),
        new CLIAgent(
            "codex",
            "Codex CLI",
            "OpenAI's lightweight coding agent for the terminal.",
            "codex",
            CLIAgentManager.buildEnsureNodeLtsCommand() + "; if ! command -v codex &> /dev/null; then npm install -g @openai/codex; fi",
            "codex",
            "codex exec \"{prompt}\" --dangerously-bypass-approvals-and-sandbox",
            "⚪"
        ),
        new CLIAgent(
            "kiro",
            "Kiro CLI",
            "Agentic terminal IDE for spec-driven workflows.",
            "kiro-cli",
            "if ! command -v kiro-cli &> /dev/null; then if ! curl --version >/dev/null 2>&1; then apt-get update && apt-get install -y curl ca-certificates || pkg install -y curl; fi; curl -fsSL https://cli.kiro.dev/install | bash; { [ -x \"$HOME/.local/bin/kiro-cli\" ] && ln -sf \"$HOME/.local/bin/kiro-cli\" /usr/local/bin/kiro-cli 2>/dev/null; } || true; grep -qF '$HOME/.local/bin' ~/.bashrc 2>/dev/null || echo 'export PATH=\"$HOME/.local/bin:$PATH\"' >> ~/.bashrc; fi",
            "export PATH=\"$HOME/.local/bin:$PATH\" && kiro-cli",
            "export PATH=\"$HOME/.local/bin:$PATH\" && kiro-cli chat \"{prompt}\" --trust-all-tools",
            "🟢"
        ),
        new CLIAgent(
            "kilo",
            "Kilo CLI",
            "Multi-model vendor-neutral AI coding assistant.",
            "kilo",
            CLIAgentManager.buildEnsureNodeLtsCommand() + "; if ! command -v kilo &> /dev/null; then npm install -g @kilocode/cli; fi",
            "export PATH=\"$HOME/.local/bin:$PATH\" && kilo",
            "export PATH=\"$HOME/.local/bin:$PATH\" && kilo run \"{prompt}\"",
            "🟣"
        ),
        new CLIAgent(
            "opencode",
            "OpenCode CLI",
            "Extensible Go-based AI coding TUI with plugins.",
            "opencode",
            "if ! command -v opencode &> /dev/null && [ ! -x \"$HOME/.opencode/bin/opencode\" ]; then if ! curl --version >/dev/null 2>&1; then apt-get update && apt-get install -y curl ca-certificates || pkg install -y curl; fi; curl -fsSL https://opencode.ai/install | bash; { [ -x \"$HOME/.opencode/bin/opencode\" ] && ln -sf \"$HOME/.opencode/bin/opencode\" /usr/local/bin/opencode 2>/dev/null; } || true; grep -qF '$HOME/.opencode/bin' ~/.bashrc 2>/dev/null || echo 'export PATH=\"$HOME/.opencode/bin:$PATH\"' >> ~/.bashrc; fi; export PATH=\"$HOME/.opencode/bin:" + TermuxConstants.TERMUX_HOME_DIR_PATH + "/.opencode/bin:/root/.opencode/bin:/usr/local/bin:$PATH\"; hash -r 2>/dev/null || true; command -v opencode && opencode --version || { [ -x \"$HOME/.opencode/bin/opencode\" ] && \"$HOME/.opencode/bin/opencode\" --version || echo 'NOTE: installed but not on PATH yet — restart the terminal (exec $SHELL -l) or run: export PATH=\"$HOME/.opencode/bin:$PATH\"'; }",
            "export PATH=\"$HOME/.opencode/bin:$PATH\" && opencode",
            "export PATH=\"$HOME/.opencode/bin:$PATH\" && opencode run \"{prompt}\"",
            "🟡"
        ),
        new CLIAgent(
            "grok",
            "Grok CLI",
            "xAI's Grok coding assistant for the terminal.",
            "grok",
            "if ! command -v grok &> /dev/null; then if ! curl --version >/dev/null 2>&1; then apt-get update && apt-get install -y curl ca-certificates || pkg install -y curl; fi; curl -fsSL https://x.ai/cli/install.sh | bash; { [ -x \"$HOME/.grok/bin/grok\" ] && ln -sf \"$HOME/.grok/bin/grok\" /usr/local/bin/grok 2>/dev/null; } || true; grep -qF '$HOME/.grok/bin' ~/.bashrc 2>/dev/null || echo 'export PATH=\"$HOME/.grok/bin:$PATH\"' >> ~/.bashrc; fi",
            "export PATH=\"$HOME/.grok/bin:$PATH\" && grok",
            "export PATH=\"$HOME/.grok/bin:$PATH\" && grok -p \"{prompt}\"",
            "⚫"
        ),
        new CLIAgent(
            "github_copilot",
            "GitHub Copilot CLI",
            "GitHub's AI coding assistant for the terminal.",
            "copilot",
            "echo 'Installing GitHub Copilot...'; " + CLIAgentManager.buildEnsureNodeLtsCommand() + "; if ! command -v copilot &> /dev/null; then npm install -g @github/copilot || { echo 'Installation failed. Press enter to exit.'; read; }; fi",
            "npx -y @github/copilot",
            "npx -y @github/copilot -p \"{prompt}\" --allow-all-tools",
            "🐙"
        ),
        new CLIAgent(
            "custom",
            "Custom Agent",
            "Run any CLI agent command you want. Full control.",
            "",
            "",
            "{custom_command}",
            "{custom_command}",
            "⚙️"
        )
    };

    public boolean isAgentEnabled(String agentId) {
        syncAgentStateOverridesFromDisk();
        // No agent is enabled by default until installed or explicitly enabled by the user.
        return prefs.getBoolean("agent_enabled_" + agentId, false);
    }

    public void setAgentEnabled(String agentId, boolean enabled) {
        prefs.edit().putBoolean("agent_enabled_" + agentId, enabled).apply();
    }

    public CLIAgentManager(Context context) {
        this.context = context;
        this.prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        ensureAgentCliToolInstalled();
    }

    /**
     * Get all available agents with their install status.
     *
     * <p>{@code installed} means the binary is in the environment agents actually run in
     * (the workshop when present, else native Termux). {@code installedElsewhere} covers the
     * classic "install hai phir bhi install bol raha" trap: the binary exists, but in the
     * OTHER environment (e.g. installed natively before the Ubuntu workshop existed, or the
     * phone ships the new proot-distro layout) — the dashboard then offers Reinstall instead
     * of pretending nothing is there.</p>
     */
    public List<AgentStatus> getAgentStatuses() {
        java.util.Map<String, FoundBinary> detailed = probeDetailed();
        boolean workshop = isWorkshopAvailable();
        List<AgentStatus> statuses = new ArrayList<>();
        for (CLIAgent agent : getAllAgents()) {
            if (agent.id.equals("custom")) {
                statuses.add(new AgentStatus(agent, true, false, null));
                continue;
            }
            FoundBinary found = (agent.binaryName == null || agent.binaryName.isEmpty())
                    ? null : detailed.get(agent.binaryName);
            boolean inRunEnv = found != null && (workshop ? found.inWorkshop : found.inTermux);
            boolean elsewhere = found != null && (workshop
                    ? (found.inTermux && !found.inWorkshop)
                    : (found.inWorkshop && !found.inTermux));
            if (inRunEnv && !prefs.contains("agent_enabled_" + agent.id)) {
                setAgentEnabled(agent.id, true);
            }
            statuses.add(new AgentStatus(agent, inRunEnv, elsewhere,
                    found == null ? null : found.path));
        }
        return statuses;
    }

    /** True when the agent's binary is on PATH in the environment the app runs agents in. */
    public boolean isAgentInstalled(CLIAgent agent) {
        if (agent.binaryName == null || agent.binaryName.isEmpty()) return false;
        FoundBinary found = probeDetailed().get(agent.binaryName);
        if (found != null) {
            return isWorkshopAvailable() ? found.inWorkshop : found.inTermux;
        }
        return isBinaryInstalledInRunEnv(agent.binaryName);
    }

    /**
     * Check whether an arbitrary CLI binary (e.g. a Personal AI Assistant engine like
     * {@code openclaw}, {@code hermes}, {@code nod}, {@code rakazo}, {@code openmausbot},
     * {@code openhuman}, or a custom binary) exists in the active run environment
     * (installed PRoot workshop rootfs when present, otherwise native Termux).
     */
    public boolean isBinaryInstalledInRunEnv(String binaryName) {
        if (binaryName == null || binaryName.trim().isEmpty()) return false;
        String cleanBin = binaryName.trim();
        java.util.Set<String> installed = probeBinariesInRunEnv(java.util.Collections.singletonList(cleanBin));
        return installed.contains(cleanBin);
    }

    /**
     * Batch-check whether any of {@code binaryNames} exist in the active run environment
     * (one fast filesystem pass + at most one shell probe for missing names).
     */
    public java.util.Set<String> probeBinariesInRunEnv(List<String> binaryNames) {
        java.util.Set<String> result = new java.util.HashSet<>();
        if (binaryNames == null || binaryNames.isEmpty()) return result;

        java.util.List<CLIAgent> probeAgents = new ArrayList<>();
        java.util.LinkedHashSet<String> cleanSet = new java.util.LinkedHashSet<>();
        for (String raw : binaryNames) {
            if (raw == null) continue;
            String b = raw.trim();
            if (!b.isEmpty() && cleanSet.add(b)) {
                probeAgents.add(new CLIAgent(b, b, "", b, "", b, "", "🤖", true));
            }
        }
        if (cleanSet.isEmpty()) return result;

        java.util.Map<String, FoundBinary> direct = new java.util.HashMap<>();
        probeFilesystemDirectly(direct, probeAgents);
        boolean workshop = isWorkshopAvailable();
        StringBuilder remaining = new StringBuilder();
        for (String b : cleanSet) {
            FoundBinary fsFound = direct.get(b);
            if (fsFound != null && (workshop ? fsFound.inWorkshop : fsFound.inTermux)) {
                result.add(b);
            } else if (b.matches("[A-Za-z0-9._+-]+")) {
                if (remaining.length() > 0) remaining.append(' ');
                remaining.append(b);
            }
        }
        if (remaining.length() == 0) return result;

        String script = buildProbeScript(remaining.toString());
        java.util.Map<String, FoundBinary> shellFound = new java.util.HashMap<>();
        if (workshop) {
            String installed = installedWorkshopDistro();
            String wrapped = wrapForWorkshop(script,
                    installed != null ? installed : getWorkshopDistro(context));
            parseProbeOutput(runProbeScript(wrapped), true, shellFound);
            for (String b : cleanSet) {
                FoundBinary sb = shellFound.get(b);
                if (sb != null && sb.inWorkshop) result.add(b);
            }
        } else {
            parseProbeOutput(runProbeScript(script), false, shellFound);
            for (String b : cleanSet) {
                FoundBinary sb = shellFound.get(b);
                if (sb != null && sb.inTermux) result.add(b);
            }
        }
        return result;
    }

    /** True when the binary exists only in the environment agents do NOT run in. */
    public boolean isAgentInstalledElsewhere(CLIAgent agent) {
        if (agent.binaryName == null || agent.binaryName.isEmpty()) return false;
        FoundBinary found = probeDetailed().get(agent.binaryName);
        if (found == null) return false;
        return isWorkshopAvailable() ? (found.inTermux && !found.inWorkshop) : false;
    }

    /** Drop the cached install state so the next check re-reads the environment. */
    public synchronized void invalidateInstallCache() {
        probeCache = null;
    }

    /** Where a binary was seen. Workshop paths win for display (that is the run env). */
    static class FoundBinary {
        boolean inWorkshop;
        boolean inTermux;
        String path;
    }

    /** Shell script printing one {@code binary=path} line per detected agent binary. */
    static String buildProbeScript(String names) {
        String binDirs = "\"$HOME/.local/bin\" \"$HOME/.hermes/bin\" \"$HOME/.openclaw/bin\" \"$HOME/.cargo/bin\""
                + " \"$HOME/.opencode/bin\" \"$HOME/.grok/bin\""
                + " \"$HOME/.npm-global/bin\" \"/home/linuxbrew/.linuxbrew/bin\" \"$HOME/.linuxbrew/bin\""
                + " \"/usr/local/bin\" \"/usr/bin\""
                + " \"" + TermuxConstants.TERMUX_HOME_DIR_PATH + "/.local/bin\""
                + " \"" + TermuxConstants.TERMUX_HOME_DIR_PATH + "/.hermes/bin\""
                + " \"" + TermuxConstants.TERMUX_HOME_DIR_PATH + "/.openclaw/bin\""
                + " \"" + TermuxConstants.TERMUX_HOME_DIR_PATH + "/.cargo/bin\""
                + " \"" + TermuxConstants.TERMUX_HOME_DIR_PATH + "/.opencode/bin\""
                + " \"" + TermuxConstants.TERMUX_HOME_DIR_PATH + "/.grok/bin\""
                + " \"" + TermuxConstants.TERMUX_HOME_DIR_PATH + "/.npm-global/bin\""
                + " \"/root/.local/bin\" \"/root/.hermes/bin\" \"/root/.openclaw/bin\" \"/root/.cargo/bin\""
                + " \"/root/.opencode/bin\" \"/root/.grok/bin\" \"/root/.npm-global/bin\" \"/root/.linuxbrew/bin\"";
        return "export PATH=\"$HOME/.local/bin:$HOME/.hermes/bin:$HOME/.openclaw/bin:$HOME/.cargo/bin:$HOME/.opencode/bin:$HOME/.grok/bin:$HOME/.npm-global/bin"
                + ":/home/linuxbrew/.linuxbrew/bin:$HOME/.linuxbrew/bin:/usr/local/bin"
                + ":" + TermuxConstants.TERMUX_HOME_DIR_PATH + "/.local/bin"
                + ":" + TermuxConstants.TERMUX_HOME_DIR_PATH + "/.opencode/bin"
                + ":" + TermuxConstants.TERMUX_HOME_DIR_PATH + "/.grok/bin"
                + ":" + TermuxConstants.TERMUX_HOME_DIR_PATH + "/.npm-global/bin"
                + ":/root/.local/bin:/root/.hermes/bin:/root/.openclaw/bin:/root/.cargo/bin:/root/.opencode/bin:/root/.grok/bin:/root/.npm-global/bin:/root/.linuxbrew/bin:$PATH\" 2>/dev/null || true;"
                + " for b in " + names + "; do"
                + " p=$(command -v \"$b\" 2>/dev/null);"
                + " if [ -n \"$p\" ]; then echo \"$b=$p\"; continue; fi;"
                + " for d in " + binDirs + "; do"
                + " if [ -x \"$d/$b\" ]; then echo \"$b=$d/$b\"; break; fi; done; done";
    }

    /** Fold one probe run's {@code binary=path} lines into the shared map. */
    static void parseProbeOutput(String output, boolean inWorkshop,
                                 java.util.Map<String, FoundBinary> into) {
        if (output == null) return;
        for (String rawLine : output.split("\n")) {
            String line = rawLine.trim();
            if (line.isEmpty()) continue;
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            String name = line.substring(0, eq).trim();
            String path = line.substring(eq + 1).trim();
            if (name.isEmpty() || path.isEmpty()) continue;
            FoundBinary found = into.get(name);
            if (found == null) {
                found = new FoundBinary();
                into.put(name, found);
            }
            if (inWorkshop) {
                found.inWorkshop = true;
                found.path = path;
            } else {
                found.inTermux = true;
                if (found.path == null) found.path = path;
            }
        }
    }

    /**
     * Direct filesystem probe for known agent binary locations.
     * Checks both the workshop rootfs (Ubuntu/Debian/Alpine) and native Termux home/usr paths.
     * This is instant (no subshell fork/exec) and resilient against missing environment variables.
     */
    static void probeFilesystemDirectly(java.util.Map<String, FoundBinary> into) {
        probeFilesystemDirectly(into, Arrays.asList(AGENTS));
    }

    static void probeFilesystemDirectly(java.util.Map<String, FoundBinary> into, List<CLIAgent> agents) {
        if (agents == null) return;
        String[] workshopSubdirs = {
            "root/.local/bin",
            "root/.hermes/bin",
            "root/.openclaw/bin",
            "root/.cargo/bin",
            "root/.opencode/bin",
            "root/.grok/bin",
            "root/.npm-global/bin",
            "root/.linuxbrew/bin",
            "home/linuxbrew/.linuxbrew/bin",
            "usr/local/bin",
            "usr/bin",
            "bin"
        };
        String[] termuxDirs = {
            TermuxConstants.TERMUX_HOME_DIR_PATH + "/.local/bin",
            TermuxConstants.TERMUX_HOME_DIR_PATH + "/.hermes/bin",
            TermuxConstants.TERMUX_HOME_DIR_PATH + "/.openclaw/bin",
            TermuxConstants.TERMUX_HOME_DIR_PATH + "/.cargo/bin",
            TermuxConstants.TERMUX_HOME_DIR_PATH + "/.opencode/bin",
            TermuxConstants.TERMUX_HOME_DIR_PATH + "/.grok/bin",
            TermuxConstants.TERMUX_HOME_DIR_PATH + "/.npm-global/bin",
            TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH,
            TermuxConstants.TERMUX_PREFIX_DIR_PATH + "/bin"
        };

        // 1. Check workshop rootfs paths
        for (String distro : WORKSHOP_DISTRO_CHOICES) {
            String[] rootfsCandidates = {
                containerRootfsPath(distro),
                legacyRootfsPath(distro)
            };
            for (String rootfsPath : rootfsCandidates) {
                File rootfsDir = new File(rootfsPath);
                if (!rootfsDir.isDirectory()) continue;
                for (CLIAgent agent : agents) {
                    if (agent.binaryName == null || agent.binaryName.isEmpty()) continue;
                    for (String subdir : workshopSubdirs) {
                        File binaryFile = new File(rootfsDir, subdir + "/" + agent.binaryName);
                        if (binaryFile.isFile()) {
                            FoundBinary found = into.get(agent.binaryName);
                            if (found == null) {
                                found = new FoundBinary();
                                into.put(agent.binaryName, found);
                            }
                            found.inWorkshop = true;
                            if (found.path == null) {
                                found.path = "/" + subdir + "/" + agent.binaryName;
                            }
                            break;
                        }
                    }
                }
            }
        }

        // 2. Check native Termux paths
        for (CLIAgent agent : agents) {
            if (agent.binaryName == null || agent.binaryName.isEmpty()) continue;
            for (String dir : termuxDirs) {
                File binaryFile = new File(dir, agent.binaryName);
                if (binaryFile.isFile()) {
                    FoundBinary found = into.get(agent.binaryName);
                    if (found == null) {
                        found = new FoundBinary();
                        into.put(agent.binaryName, found);
                    }
                    found.inTermux = true;
                    if (found.path == null) {
                        found.path = binaryFile.getAbsolutePath();
                    }
                    break;
                }
            }
        }
    }

    /**
     * Ask the shell which agent binaries exist — one process per environment instead of one
     * per agent. BOTH native Termux and (when present) the workshop rootfs are probed, because
     * that is where the app's terminal opens and therefore where the install flow puts
     * binaries — but users also install things by hand in the other one.
     *
     * <p>The probe exports every installer bin dir before calling {@code command -v} and also
     * checks the files directly. A bare {@code command -v} misses curl-installed agents
     * (agy, kiro-cli → {@code ~/.local/bin}, opencode → {@code ~/.opencode/bin},
     * grok → {@code ~/.grok/bin}) whose dirs are only added to PATH via {@code ~/.bashrc},
     * which a fresh non-interactive shell may not have sourced yet. That mismatch made the
     * dashboard say "NOT INSTALLED" right after a successful install.
     */
    private synchronized java.util.Map<String, FoundBinary> probeDetailed() {
        long now = System.currentTimeMillis();
        if (probeCache != null && now - probeCacheTime < PROBE_CACHE_TTL_MS) {
            return probeCache;
        }

        List<CLIAgent> allAgents = getAllAgents();
        java.util.Map<String, FoundBinary> found = new java.util.HashMap<>();
        // Fast direct filesystem probe first
        probeFilesystemDirectly(found, allAgents);

        StringBuilder names = new StringBuilder();
        for (CLIAgent agent : allAgents) {
            if (agent.binaryName == null || agent.binaryName.isEmpty()) continue;
            if (names.length() > 0) names.append(' ');
            names.append(agent.binaryName);
        }

        if (names.length() > 0) {
            String script = buildProbeScript(names.toString());
            // Native Termux first — always available.
            parseProbeOutput(runProbeScript(script), false, found);
            // Then the workshop (the run env) when it exists.
            if (isWorkshopAvailable()) {
                String installed = installedWorkshopDistro();
                String wrapped = wrapForWorkshop(script,
                        installed != null ? installed : getWorkshopDistro(context));
                parseProbeOutput(runProbeScript(wrapped), true, found);
            }
        }

        probeCache = Collections.unmodifiableMap(found);
        probeCacheTime = now;
        return probeCache;
    }

    /** Backwards-compatible run-env binary set (kept for callers/tests). */
    private synchronized Set<String> probeInstalledBinaries() {
        boolean workshop = isWorkshopAvailable();
        Set<String> out = new HashSet<>();
        for (java.util.Map.Entry<String, FoundBinary> entry : probeDetailed().entrySet()) {
            FoundBinary found = entry.getValue();
            if (workshop ? found.inWorkshop : found.inTermux) out.add(entry.getKey());
        }
        return Collections.unmodifiableSet(out);
    }

    /** Run a probe script through the native Termux shell and return its stdout. */
    private String runProbeScript(String command) {
        Process process = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(
                    TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH + "/bash", "-lc", command);
            File dir = new File(TermuxConstants.TERMUX_HOME_DIR_PATH);
            if (!dir.isDirectory()) dir.mkdirs();
            if (!dir.isDirectory()) {
                dir = new File(TermuxConstants.TERMUX_PREFIX_DIR_PATH);
            }
            pb.directory(dir);
            applyTermuxHostEnv(pb.environment());
            pb.environment().put("PATH", TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH + "/"
                    + ":" + TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH + "/applets"
                    + ":" + TermuxConstants.TERMUX_HOME_DIR_PATH + "/.local/bin"
                    + ":" + System.getenv("PATH"));
            pb.environment().put("LD_LIBRARY_PATH", TermuxConstants.TERMUX_PREFIX_DIR_PATH + "/lib");
            pb.environment().put("TERM", "xterm-256color");
            pb.environment().put("LANG", "en_US.UTF-8");
            pb.redirectErrorStream(true);
            process = pb.start();
            // Watchdog: a probe target that waits on the network or an auth
            // prompt would otherwise block the caller forever (the live-model
            // fetch used to hang silently and never deliver results). Kill the
            // process after the timeout; the read loop then ends at EOF and
            // whatever output was gathered is returned.
            final Process running = process;
            Thread watchdog = new Thread(() -> {
                try {
                    Thread.sleep(PROBE_TIMEOUT_MS);
                } catch (InterruptedException e) {
                    return;
                }
                try {
                    running.destroy();
                } catch (Exception ignored) {
                }
            }, "probe-watchdog");
            watchdog.setDaemon(true);
            watchdog.start();
            BufferedReader reader =
                    new BufferedReader(new InputStreamReader(process.getInputStream()));
            StringBuilder output = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                if (output.length() < 512 * 1024) {
                    output.append(line).append('\n');
                }
            }
            process.waitFor();
            watchdog.interrupt();
            return output.toString();
        } catch (Exception ignored) {
            // Treat an unreadable environment as "nothing installed".
            return "";
        } finally {
            if (process != null) process.destroy();
        }
    }

    // ------------------------------------------------------------------
    // Environment
    // ------------------------------------------------------------------

    /** Distros the setup wizard offers. Ubuntu is bundled in the APK. */
    public static final String[] WORKSHOP_DISTRO_CHOICES = {"ubuntu", "debian", "alpine", "archlinux"};

    private static final String DEFAULT_WORKSHOP_DISTRO = "ubuntu";
    private static final String PREFS_WORKSHOP = "ZeroCodePrefs";
    private static final String KEY_WORKSHOP_DISTRO = "workshop_distro";

    private static String workshopDistroBase() {
        return TermuxConstants.TERMUX_PREFIX_DIR_PATH + "/var/lib/proot-distro/";
    }

    /** Legacy layout (old bash proot-distro): installed-rootfs/&lt;name&gt;. */
    public static String legacyRootfsPath(String distro) {
        return workshopDistroBase() + "installed-rootfs/" + distro;
    }

    /** New layout (Python proot-distro): containers/&lt;name&gt;/rootfs. */
    public static String containerRootfsPath(String distro) {
        return workshopDistroBase() + "containers/" + distro + "/rootfs";
    }

    /** The user's chosen distro, or "ubuntu" before first setup. */
    public static String getWorkshopDistro(Context context) {
        try {
            String distro = context.getSharedPreferences(PREFS_WORKSHOP, Context.MODE_PRIVATE)
                    .getString(KEY_WORKSHOP_DISTRO, DEFAULT_WORKSHOP_DISTRO);
            for (String choice : WORKSHOP_DISTRO_CHOICES) {
                if (choice.equals(distro)) return distro;
            }
        } catch (Exception ignored) {
        }
        return DEFAULT_WORKSHOP_DISTRO;
    }

    public static void setWorkshopDistro(Context context, String distro) {
        context.getSharedPreferences(PREFS_WORKSHOP, Context.MODE_PRIVATE)
                .edit().putString(KEY_WORKSHOP_DISTRO, distro).apply();
    }

    /**
     * True when the workshop rootfs the app's terminal opens in is installed. Checks the
     * selected distro in both the new ({@code containers/<name>/rootfs}) and legacy
     * ({@code installed-rootfs/<name>}) proot-distro layouts, plus the legacy ubuntu path
     * so installs from before the setup wizard still count.
     */
    public static boolean isWorkshopAvailable() {
        if (!new File(TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH + "/proot-distro").exists()) {
            return false;
        }
        if (new File(containerRootfsPath(DEFAULT_WORKSHOP_DISTRO)).exists()
                || new File(legacyRootfsPath(DEFAULT_WORKSHOP_DISTRO)).exists()) {
            return true;
        }
        for (String distro : WORKSHOP_DISTRO_CHOICES) {
            if (new File(containerRootfsPath(distro)).exists()
                    || new File(legacyRootfsPath(distro)).exists()) {
                return true;
            }
        }
        return false;
    }

    /** The installed distro, or null when none is installed yet. */
    public static String installedWorkshopDistro() {
        for (String distro : WORKSHOP_DISTRO_CHOICES) {
            if (new File(containerRootfsPath(distro)).exists()
                    || new File(legacyRootfsPath(distro)).exists()) {
                return distro;
            }
        }
        return null;
    }

    /**
     * Return the {@code /root} directory inside the installed workshop container
     * ({@code containers/<distro>/rootfs/root} or {@code installed-rootfs/<distro>/root}),
     * or null when no workshop distro is installed yet.
     */
    public static File installedWorkshopRootHomeDir() {
        File rootfs = installedWorkshopRootfsDir();
        return rootfs == null ? null : new File(rootfs, "root");
    }

    /** Return the root directory of the installed workshop distro, or null if absent. */
    public static File installedWorkshopRootfsDir() {
        String distro = installedWorkshopDistro();
        if (distro == null) return null;
        return rootfsDirForDistro(distro);
    }

    private static File rootfsDirForDistro(String distro) {
        if (distro == null || distro.isEmpty()) return null;
        File container = new File(containerRootfsPath(distro));
        if (container.isDirectory()) return container;
        File legacy = new File(legacyRootfsPath(distro));
        if (legacy.isDirectory()) return legacy;
        return null;
    }

    public static final String GUEST_PROFILE_START = "# >>> XYZIDE PROOT ENV >>>";
    public static final String GUEST_PROFILE_END = "# <<< XYZIDE PROOT ENV <<<";

    /**
     * Build the POSIX shell snippet installed into the workshop container's profile/bashrc:
     * unsets host Termux Bionic env vars, removes host Termux bin dirs from PATH (so host Bionic
     * binaries like {@code curl} do not fail with "required file not found" inside glibc PRoot),
     * puts all agent bin dirs on PATH, and auto-provisions native {@code curl} on first use.
     */
    public static String buildGuestShellProfileSnippet() {
        String hostBin = TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH;
        String envFile = com.termux.app.ai.FreeAIProviderManager.getEnvScriptFile().getAbsolutePath();
        return GUEST_PROFILE_START + "\n"
                + "if [ -n \"$PROOT_TMP_DIR\" ]; then\n"
                + "  unset TERMUX_VERSION PREFIX LD_LIBRARY_PATH LD_PRELOAD PYTHONHOME PYTHONPATH\n"
                + "  _xyz_clean_path=\"\"\n"
                + "  _xyz_old_ifs=\"$IFS\"; IFS=':'\n"
                + "  for _xyz_p in $PATH; do\n"
                + "    case \"$_xyz_p\" in\n"
                + "      " + hostBin + "*|/data/data/*/files/usr/bin*) ;;\n"
                + "      \"\") ;;\n"
                + "      *) _xyz_clean_path=\"${_xyz_clean_path:+$_xyz_clean_path:}$_xyz_p\" ;;\n"
                + "    esac\n"
                + "  done\n"
                + "  IFS=\"$_xyz_old_ifs\"\n"
                + "  export PATH=\"$HOME/.local/bin:$HOME/.hermes/bin:$HOME/.openclaw/bin:$HOME/.opencode/bin:$HOME/.grok/bin:$HOME/.npm-global/bin:$HOME/.cargo/bin:/root/.local/bin:/root/.hermes/bin:/root/.openclaw/bin:/root/.opencode/bin:/root/.grok/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin${_xyz_clean_path:+:$_xyz_clean_path}\"\n"
                + "  export XYZIDE_DUAL_MACHINE=1 XYZIDE_MACHINE_MOBILE='android' XYZIDE_MACHINE_LINUX='proot-linux'\n"
                + "  [ -f " + singleQuote(envFile) + " ] && . " + singleQuote(envFile) + " 2>/dev/null || true\n"
                + "  if [ ! -x /usr/bin/curl ] && [ ! -x /bin/curl ] && command -v apt-get >/dev/null 2>&1; then\n"
                + "    curl() { echo '[Xyz.IDE] Installing Ubuntu curl & ca-certificates...' >&2; apt-get update -y && apt-get install -y curl ca-certificates && unset -f curl && command curl \"$@\"; }\n"
                + "  fi\n"
                + "fi\n"
                + GUEST_PROFILE_END;
    }

    /**
     * Write the PRoot guest shell profile into {@code /etc/profile.d/xyzide.sh},
     * {@code /etc/bash.bashrc}, and {@code /root/.bashrc} inside the installed distro so every
     * terminal session sees bundled CLIs ({@code agy}, {@code opencode}, {@code hermes}, etc.)
     * and never executes incompatible host Bionic {@code curl}.
     */
    public static void ensureGuestShellProfile(String distro) {
        File rootfs = rootfsDirForDistro(distro);
        if (rootfs == null) return;
        String snippet = buildGuestShellProfileSnippet();
        try {
            File profileD = new File(rootfs, "etc/profile.d");
            profileD.mkdirs();
            writeMarkedBlockToFile(new File(profileD, "xyzide.sh"), snippet);
            writeMarkedBlockToFile(new File(rootfs, "etc/bash.bashrc"), snippet);
            File rootDir = new File(rootfs, "root");
            rootDir.mkdirs();
            writeMarkedBlockToFile(new File(rootDir, ".bashrc"), snippet);
        } catch (Exception ignored) {
        }
    }

    private static void writeMarkedBlockToFile(File target, String block) {
        if (target == null) return;
        try {
            if (target.getParentFile() != null) target.getParentFile().mkdirs();
            String existing = "";
            if (target.isFile()) {
                byte[] buf = new byte[(int) Math.min(target.length(), 256 * 1024)];
                try (java.io.FileInputStream in = new java.io.FileInputStream(target)) {
                    int n = in.read(buf);
                    if (n > 0) existing = new String(buf, 0, n, java.nio.charset.StandardCharsets.UTF_8);
                }
            }
            int s = existing.indexOf(GUEST_PROFILE_START);
            int e = existing.indexOf(GUEST_PROFILE_END);
            String updated;
            if (s >= 0 && e > s) {
                updated = existing.substring(0, s) + block + existing.substring(e + GUEST_PROFILE_END.length());
            } else if (existing.isEmpty()) {
                updated = block + "\n";
            } else {
                updated = existing.replaceAll("\\s+$", "") + "\n\n" + block + "\n";
            }
            if (!updated.equals(existing)) {
                try (java.io.FileWriter fw = new java.io.FileWriter(target)) {
                    fw.write(updated);
                }
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * Wrap a command so it runs inside the workshop rootfs — the same environment the
     * app's terminal opens in, and therefore where an install writes its binary.
     *
     * <p>Uses proot-distro's documented {@code login <distro> -- <command>} form.</p>
     */
    public static String wrapForWorkshop(String command) {
        String installed = installedWorkshopDistro();
        return wrapForWorkshop(command, installed != null ? installed : DEFAULT_WORKSHOP_DISTRO);
    }

    /** Variant that logs into an explicit distro (the user's setup choice). */
    public static String wrapForWorkshop(String command, String distro) {
        String name = (distro == null || distro.isEmpty()) ? DEFAULT_WORKSHOP_DISTRO : distro;
        return "proot-distro login " + name + " -- bash -lc " + singleQuote(command);
    }

    /**
     * Populate the host Termux identity environment variables that upstream Termux tools
     * (such as {@code proot-distro} 5.10+) inspect to detect Termux and bind-mount
     * {@code TERMUX_HOME} ({@code /data/data/com.xyzide/files/home}), cache, and shared
     * storage into proot guests even when launched outside an interactive terminal session.
     */
    public static void applyTermuxHostEnv(java.util.Map<String, String> env) {
        if (env == null) return;
        env.put("PREFIX", TermuxConstants.TERMUX_PREFIX_DIR_PATH);
        env.put("HOME", TermuxConstants.TERMUX_HOME_DIR_PATH);
        env.put("TMPDIR", TermuxConstants.TERMUX_PREFIX_DIR_PATH + "/tmp");
        env.put("TERMUX_APP__PACKAGE_NAME", TermuxConstants.TERMUX_PACKAGE_NAME);
        env.put("TERMUX__HOME", TermuxConstants.TERMUX_HOME_DIR_PATH);
        env.put("TERMUX__PREFIX", TermuxConstants.TERMUX_PREFIX_DIR_PATH);
        env.put("TERMUX_APP__FILES_DIR", TermuxConstants.TERMUX_FILES_DIR_PATH);
        String ver = com.termux.BuildConfig.VERSION_NAME;
        if (ver == null || ver.isEmpty()) ver = "0.1.3";
        env.put("TERMUX_VERSION", ver);
        env.put("TERMUX_APP__VERSION_NAME", ver);
    }

    /** Single-quote a string for bash, escaping embedded single quotes. */
    public static String singleQuote(String s) {
        return "'" + (s == null ? "" : s.replace("'", "'\\''")) + "'";
    }

    public static final String KEY_AGENT_MODEL_PREFIX = "agent_model_";
    public static final String KEY_AGENT_THINKING_PREFIX = "agent_thinking_";
    // v2: the v1 cache can hold a 1-model list written by the old parser,
    // which dropped almost every OpenCode model (see parseModelsFromCliOutput).
    // Versioning the key makes those stale caches invisible; the next live
    // query repopulates with the full list.
    public static final String KEY_AGENT_LIVE_MODELS_PREFIX = "agent_live_models_v2_";

    public static final List<String> THINKING_LEVELS = Collections.unmodifiableList(
            Arrays.asList("Off", "Low (2k)", "Medium (8k)", "High (16k)", "Max (32k)")
    );

    public List<String> getAvailableThinkingLevels() {
        return THINKING_LEVELS;
    }

    /**
     * Thinking levels actually offered for one agent. Agents whose GUI command
     * has no thinking channel (see {@link #isThinkingSupported}) only ever get
     * "Off" — offering them a budget the app never applies made the chat chip
     * lie (it showed e.g. "High (16k)" for OpenCode while nothing was passed
     * to the CLI at all).
     */
    public static List<String> getAvailableThinkingLevels(String agentId) {
        if (!isThinkingSupported(agentId)) {
            return Collections.singletonList("Off");
        }
        return THINKING_LEVELS;
    }

    /**
     * True when a thinking / reasoning setting really reaches this agent:
     * Claude Code (thinking-budget env), Antigravity ({@code --thinking}),
     * Codex ({@code --reasoning-effort}) — and OpenCode, whose GUI mode is
     * the LINKED server session: the level is resolved to one of the
     * selected model's own server {@code variant} names and sent as the
     * prompt body's {@code variant} field (see {@link OpenCodeLink}); the
     * one-shot fallback appends {@code --variant} when a name resolves.
     * OpenCode was Off-only in the one-shot era because that command had no
     * thinking channel at all. Every other CLI still has no channel, so its
     * thinking level is always "Off" here.
     */
    public static boolean isThinkingSupported(String agentId) {
        return "claude_code".equals(agentId)
                || "antigravity".equals(agentId)
                || "codex".equals(agentId)
                || "opencode".equals(agentId);
    }

    /**
     * The agent's thinking level. Default is "Off" for every agent: the old
     * "High (16k)" fallback forced a 16k budget (Claude Code env) or a High
     * chip on agents where nothing was applied at all, which is exactly the
     * mismatch reported from a real device. "Off" is the only default where
     * the label and what is applied always agree.
     */
    public String getAgentThinkingLevel(String agentId) {
        if (!isThinkingSupported(agentId)) return "Off";
        return prefs.getString(KEY_AGENT_THINKING_PREFIX + agentId, "Off");
    }

    public void setAgentThinkingLevel(String agentId, String level) {
        if (!isThinkingSupported(agentId)) {
            // Never store a level the GUI command cannot apply.
            prefs.edit().remove(KEY_AGENT_THINKING_PREFIX + agentId).apply();
            return;
        }
        prefs.edit().putString(KEY_AGENT_THINKING_PREFIX + agentId, level).apply();
    }

    public static int getThinkingTokens(String level) {
        if (level == null) return 8192;
        if (level.startsWith("Off")) return 0;
        if (level.startsWith("Low")) return 2048;
        if (level.startsWith("Medium")) return 8192;
        if (level.startsWith("High")) return 16384;
        if (level.startsWith("Max") || level.startsWith("Extended")) return 32000;
        return 8192;
    }

    /**
     * Map thinking token budget to the {@code agy --effort} flag value
     * ({@code low|medium|high|max}), or {@code null} when thinking is Off.
     * {@code agy} rejects {@code --thinking}.
     */
    static String antigravityEffortFlag(int thinkingTokens) {
        if (thinkingTokens <= 0) return null;
        if (thinkingTokens <= 2048) return "low";
        if (thinkingTokens <= 8192) return "medium";
        if (thinkingTokens <= 16384) return "high";
        return "max";
    }

    /**
     * What "Default" means for an agent's model: the CLI's OWN default.
     *
     * <p>This used to return invented per-agent model ids ("deepseek-r1" for
     * OpenCode, "claude-3-7-sonnet" for Claude Code, "o3-mini" for Codex…).
     * Nothing in this app configures a model for any CLI — the install
     * commands only install the binaries, no config file is ever written —
     * so those ids were stale guesses, and {@link #buildGuiPromptCommand}
     * then FORCED them onto every run via {@code --model} / the Anthropic
     * env. On a real device OpenCode's own model list contained only its
     * configured free model (deepseek-v4.1-flash-free) while the app showed
     * and passed "deepseek-r1" — a model the CLI did not even offer.
     *
     * <p>Returning the {@code "default"} sentinel makes label, selection and
     * behaviour agree: the picker shows "Default (CLI's own default)", and
     * the command builders pass no {@code --model} and set no model env, so
     * each CLI runs with whatever default it is itself configured with. A
     * model the user picks explicitly (picker / custom) is still honoured
     * exactly as before.
     */
    public static String defaultModelForAgent(String agentId) {
        return "default";
    }

    public static boolean isAlienModelForAgent(String agentId, String model) {
        if (agentId == null || model == null || model.isEmpty() || model.equalsIgnoreCase("default")) {
            return false;
        }
        String m = model.toLowerCase();
        switch (agentId) {
            case "claude_code":
            case "kiro":
                return !m.contains("claude");
            case "antigravity":
                return !m.contains("gemini");
            case "codex":
                return !m.contains("gpt") && !m.startsWith("o1") && !m.startsWith("o3") && !m.startsWith("o4");
            case "grok":
                return !m.contains("grok");
            case "github_copilot":
                return !m.contains("gpt") && !m.contains("claude") && !m.startsWith("o1");
            default:
                return false;
        }
    }

    public static List<String> getKnownModels(String agentId) {
        List<String> models = new ArrayList<>();
        if (agentId == null) agentId = "";
        switch (agentId) {
            case "claude_code":
                models.add("claude-3-7-sonnet");
                models.add("claude-3-5-sonnet");
                models.add("claude-3-5-haiku");
                models.add("claude-3-opus");
                break;
            case "antigravity":
                models.add("gemini-2.5-pro");
                models.add("gemini-2.0-pro");
                models.add("gemini-2.0-flash");
                models.add("gemini-2.0-flash-thinking");
                models.add("gemini-1.5-pro");
                models.add("gemini-1.5-flash");
                break;
            case "codex":
                models.add("o3-mini");
                models.add("o1");
                models.add("o1-mini");
                models.add("gpt-4o");
                models.add("gpt-4o-mini");
                models.add("gpt-4.5-preview");
                break;
            case "kiro":
                models.add("claude-3-7-sonnet");
                models.add("claude-3-5-sonnet");
                models.add("claude-3-5-haiku");
                break;
            case "kilo":
                models.add("claude-3-7-sonnet");
                models.add("claude-3-5-sonnet");
                models.add("deepseek-r1");
                models.add("deepseek-v3");
                models.add("gpt-4o");
                models.add("gemini-2.0-flash");
                break;
            case "opencode":
                models.add("deepseek-r1");
                models.add("deepseek-v3");
                models.add("claude-3-7-sonnet");
                models.add("claude-3-5-sonnet");
                models.add("gpt-4o");
                models.add("gemini-2.0-flash");
                break;
            case "grok":
                models.add("grok-3");
                models.add("grok-3-mini");
                models.add("grok-2");
                models.add("grok-2-mini");
                models.add("grok-beta");
                break;
            case "github_copilot":
                models.add("gpt-4o");
                models.add("claude-3-5-sonnet");
                models.add("o1");
                models.add("o1-mini");
                break;
            default:
                models.add("default");
                break;
        }
        return models;
    }

    public static List<String> getAvailableModels(String agentId) {
        return getKnownModels(agentId);
    }

    public List<String> getAvailableModelsForAgent(String agentId) {
        List<String> cached = getCachedLiveModels(agentId);
        if (!cached.isEmpty()) {
            return cached;
        }
        return getKnownModels(agentId);
    }

    public interface LiveModelsCallback {
        void onModelsLoaded(List<String> models);
    }

    public static boolean looksLikeModelName(String agentId, String token) {
        if (token == null || token.length() < 3 || token.length() > 50) return false;
        String lower = token.toLowerCase();
        if (lower.endsWith(".tar") || lower.endsWith(".gz") || lower.endsWith(".bin")
                || lower.endsWith(".sh") || lower.endsWith(".js") || lower.endsWith(".json")
                || lower.startsWith("http") || lower.contains("version") || lower.contains("commit")
                || lower.contains("path") || lower.contains("usage") || lower.contains("help")
                || lower.contains("flag") || lower.contains("option")) {
            return false;
        }
        if (agentId == null) agentId = "";
        switch (agentId) {
            case "antigravity":
                return lower.startsWith("gemini-") || lower.startsWith("gemini/")
                        || lower.startsWith("claude-") || lower.startsWith("gpt-oss")
                        || lower.startsWith("gpt-4") || lower.startsWith("gpt-5");
            case "claude_code":
            case "kiro":
                return lower.startsWith("claude-") || lower.startsWith("claude/");
            case "codex":
                return lower.startsWith("o1") || lower.startsWith("o3") || lower.startsWith("o4")
                        || lower.startsWith("gpt-") || lower.startsWith("openai/");
            case "grok":
                return lower.startsWith("grok-") || lower.startsWith("grok/");
            case "github_copilot":
                return lower.startsWith("gpt-") || lower.startsWith("claude-") || lower.startsWith("o1");
            case "opencode":
            case "kilo":
                return lower.startsWith("deepseek") || lower.startsWith("claude")
                        || lower.startsWith("gpt") || lower.startsWith("gemini")
                        || lower.startsWith("o1") || lower.startsWith("o3");
            default:
                return lower.startsWith("gemini-") || lower.startsWith("claude-")
                        || lower.startsWith("gpt-") || lower.startsWith("deepseek-")
                        || lower.startsWith("o1") || lower.startsWith("o3");
        }
    }

    /**
     * Agents whose CLI enumerates models as full {@code provider/model} ids,
     * one per line ({@code opencode models}; Kilo is an OpenCode-family CLI
     * with the same listing format). For those agents the provider prefix is
     * PART of the model id: the CLI expects it back verbatim in
     * {@code --model provider/model}.
     */
    static boolean isProviderModelAgent(String agentId) {
        return "opencode".equals(agentId) || "kilo".equals(agentId);
    }

    /** First path segments that mark a slash token as a filesystem path
     * fragment (e.g. from --help text), never a provider name. */
    private static final Set<String> PATH_FIRST_SEGMENTS = new HashSet<>(Arrays.asList(
            "usr", "bin", "sbin", "etc", "var", "tmp", "home", "data", "storage",
            "mnt", "proc", "sys", "dev", "lib", "share", "local", "config",
            "root", "opt", "run", "android", "sdcard"));

    /**
     * Is this token a full {@code provider/model} id (e.g.
     * {@code opencode/big-pickle}, {@code anthropic/claude-sonnet-4-5})?
     * Deliberately stricter than "contains a slash": the provider must look
     * like a provider name (not a path segment) and the model part must
     * carry a '-' / '.' / digit — real model ids virtually always do, while
     * help-text path fragments like {@code config/opencode} do not.
     */
    public static boolean looksLikeProviderModelId(String token) {
        if (token == null || token.length() > 100) return false;
        int slash = token.indexOf('/');
        if (slash <= 0 || slash == token.length() - 1) return false;
        String provider = token.substring(0, slash).toLowerCase();
        String model = token.substring(slash + 1);
        if (PATH_FIRST_SEGMENTS.contains(provider)) return false;
        if (!provider.matches("[a-z0-9][a-z0-9._-]*")) return false;
        String lowerModel = model.toLowerCase();
        if (lowerModel.endsWith(".tar") || lowerModel.endsWith(".gz")
                || lowerModel.endsWith(".bin") || lowerModel.endsWith(".sh")
                || lowerModel.endsWith(".js") || lowerModel.endsWith(".json")) {
            return false;
        }
        if (!model.matches("[a-zA-Z0-9][a-zA-Z0-9._:+/-]*")) return false;
        return lowerModel.contains("-") || lowerModel.contains(".")
                || lowerModel.matches(".*\\d.*");
    }

    public static List<String> parseModelsFromCliOutput(String agentId, String output) {
        List<String> found = new ArrayList<>();
        if (output == null || output.trim().isEmpty()) return found;
        // Strip ANSI escape sequences so colored TUI/CLI model listings match cleanly.
        output = output.replaceAll("\u001B\\[[0-9;?]*[ -/]*[@-~]", "");
        Set<String> seen = new LinkedHashSet<>();
        boolean providerModelAgent = isProviderModelAgent(agentId);

        // Line pass FIRST: CLIs that print one model per line (notably
        // `opencode models`, which prints full provider/model ids) keep
        // their exact order and their exact ids here. The old code ran the
        // regex pass first and, for slash tokens, kept only the part after
        // the last '/' if it started with deepseek/claude/gpt/gemini/o1/o3 —
        // so from OpenCode's full list only "deepseek-v4.1-flash-free"
        // survived and every other model (big-pickle, hy4-flash, glm-…,
        // mimo-…, nemotron-…) was silently dropped, and even the survivor
        // lost its "opencode/" prefix.
        String[] lines = output.split("\\r?\\n");
        for (String line : lines) {
            String trimmed = line.trim();
            trimmed = trimmed.replaceFirst("^[│|>✓✔*•●\\-\\d.\\[\\]xX]+\\s*", "").trim();
            int spaceIdx = trimmed.indexOf(' ');
            String candidate = (spaceIdx > 0) ? trimmed.substring(0, spaceIdx) : trimmed;
            if (providerModelAgent && looksLikeProviderModelId(candidate)) {
                if (!seen.contains(candidate)) {
                    seen.add(candidate);
                    found.add(candidate);
                }
                continue;
            }
            if (candidate.contains("/")) {
                String sub = candidate.substring(candidate.lastIndexOf('/') + 1);
                if (looksLikeModelName(agentId, sub)) candidate = sub;
            }
            if (looksLikeModelName(agentId, candidate) && !seen.contains(candidate)) {
                seen.add(candidate);
                found.add(candidate);
            }

            // Display-name listings (e.g. Antigravity prints "Gemini 2.5 Pro
            // (High)") never match the dashed-id checks above, so the live
            // fetch used to come back empty for those CLIs. Normalise the
            // leading words of the line into a dashed id and test that too.
            String dashed = dashedDisplayNameCandidate(trimmed);
            if (dashed != null && looksLikeModelName(agentId, dashed) && !seen.contains(dashed)) {
                seen.add(dashed);
                found.add(dashed);
            }
        }

        // Regex pass: catches ids embedded in prose / --help text that the
        // line pass missed. For provider/model agents a full slash token
        // that looks like a provider/model id is kept WHOLE (never stripped
        // to a duplicate of the part after the slash).
        java.util.regex.Pattern pattern = java.util.regex.Pattern.compile("\\b([a-zA-Z0-9]+(?:[-./][a-zA-Z0-9]+)+)\\b");
        java.util.regex.Matcher matcher = pattern.matcher(output);
        while (matcher.find()) {
            String token = matcher.group(1).trim();
            if (token.contains("/")) {
                if (providerModelAgent && looksLikeProviderModelId(token)) {
                    if (!seen.contains(token)) {
                        seen.add(token);
                        found.add(token);
                    }
                    continue;
                }
                String sub = token.substring(token.lastIndexOf('/') + 1);
                if (looksLikeModelName(agentId, sub)) {
                    token = sub;
                }
            }
            if (looksLikeModelName(agentId, token) && !seen.contains(token)) {
                seen.add(token);
                found.add(token);
            }
        }
        return found;
    }

    /**
     * Turn a human display name at the start of a line ("Gemini 2.5 Pro (High)",
     * "Claude Sonnet 4.5") into the dashed id form ("gemini-2.5-pro"), or null
     * when the line does not start with a known model family word.
     */
    static String dashedDisplayNameCandidate(String line) {
        if (line == null) return null;
        String lower = line.toLowerCase();
        if (!lower.startsWith("gemini") && !lower.startsWith("claude")
                && !lower.startsWith("gpt") && !lower.startsWith("grok")
                && !lower.startsWith("deepseek")) {
            return null;
        }
        String[] tokens = lower.split("[^a-z0-9.]+");
        StringBuilder sb = new StringBuilder();
        int used = 0;
        for (String token : tokens) {
            if (token.isEmpty()) continue;
            if (used == 3) break;
            // Stop before parenthetical qualifiers like "(high)"/"(low)" —
            // the split above already removed the bracket, so stop on the
            // bare qualifier words instead.
            if (used > 0 && (token.equals("high") || token.equals("low")
                    || token.equals("medium") || token.equals("default"))) {
                break;
            }
            if (sb.length() > 0) sb.append('-');
            sb.append(token);
            used++;
        }
        String candidate = sb.toString();
        return candidate.length() >= 3 ? candidate : null;
    }

    /**
     * Extract a CLI-marked default model from {@code models} output (lines
     * marked with {@code (default)}, {@code [default]}, {@code (current)}, or
     * a leading {@code *} / {@code ✓}), or null when none is marked.
     */
    static String parseDefaultModelFromCliOutput(String agentId, String output) {
        if (output == null || output.trim().isEmpty()) return null;
        String clean = output.replaceAll("\u001B\\[[0-9;?]*[ -/]*[@-~]", "");
        for (String line : clean.split("\\r?\\n")) {
            String t = line.trim();
            String lower = t.toLowerCase();
            boolean marked = lower.contains("(default)") || lower.contains("[default]")
                    || lower.contains("(current)") || t.startsWith("* ")
                    || t.startsWith("✓ ") || t.startsWith("✔ ");
            if (!marked) continue;
            List<String> parsed = parseModelsFromCliOutput(agentId, t);
            if (!parsed.isEmpty()) return parsed.get(0);
        }
        return null;
    }

    public static String buildModelProbeCommand(CLIAgent agent) {
        if (agent == null) return null;
        switch (agent.id) {
            case "antigravity":
                return "export PATH=\"$HOME/.local/bin:/root/.local/bin:$PATH\"; hash -r 2>/dev/null || true; "
                        + "{ if command -v timeout >/dev/null 2>&1; then timeout 10 agy models </dev/null 2>&1 || timeout 10 agy models list </dev/null 2>&1; else agy models </dev/null 2>&1 || agy models list </dev/null 2>&1; fi; "
                        + "agy --help </dev/null 2>&1; }";
            case "claude_code":
                return "{ claude models 2>&1 || claude --help 2>&1; }";
            case "codex":
                return "{ codex models 2>&1 || codex --help 2>&1; }";
            case "opencode":
                return "export PATH=\"$HOME/.opencode/bin:$PATH\"; hash -r 2>/dev/null || true; { opencode models 2>&1 || opencode --help 2>&1; }";
            case "kiro":
                return "export PATH=\"$HOME/.local/bin:$PATH\"; hash -r 2>/dev/null || true; { kiro-cli models 2>&1 || kiro-cli --help 2>&1; }";
            case "kilo":
                return "export PATH=\"$HOME/.local/bin:$PATH\"; hash -r 2>/dev/null || true; { kilo models 2>&1 || kilo --help 2>&1; }";
            case "grok":
                return "export PATH=\"$HOME/.grok/bin:$PATH\"; hash -r 2>/dev/null || true; { grok models 2>&1 || grok --help 2>&1; }";
            case "github_copilot":
                return "{ copilot models 2>&1 || copilot --help 2>&1; }";
            default:
                return null;
        }
    }

    public List<String> queryLiveModelsSync(CLIAgent agent) {
        if (agent == null) return Collections.emptyList();
        String cmd = buildModelProbeCommand(agent);
        if (cmd == null) return getKnownModels(agent.id);

        String rawOutput = "";
        if (isWorkshopAvailable()) {
            String installed = installedWorkshopDistro();
            String wrapped = wrapForWorkshop(cmd, installed != null ? installed : getWorkshopDistro(context));
            rawOutput = runProbeScript(wrapped);
        }
        if (rawOutput == null || rawOutput.trim().isEmpty()) {
            rawOutput = runProbeScript(cmd);
        }

        List<String> parsed = parseModelsFromCliOutput(agent.id, rawOutput);
        if (parsed.isEmpty()) {
            // The run-environment probe printed something we could not parse
            // (or nothing at all): also try the other environment and parse
            // both outputs together before giving up to the cache/known list.
            String nativeRaw = runProbeScript(cmd);
            if (nativeRaw != null && !nativeRaw.trim().isEmpty()) {
                parsed = parseModelsFromCliOutput(agent.id,
                        (rawOutput == null ? "" : rawOutput) + "\n" + nativeRaw);
            }
        }
        if (agent.id.equals("opencode")) {
            // `opencode models` only lists CONNECTED providers (on X's phone:
            // just the built-in opencode/ provider, 13 models), while the
            // TUI's "View all providers" list is the full models.dev
            // catalogue. Merge: connected ids first (live, in CLI order),
            // then every other provider/model the catalogue offers.
            List<String> merged = OpenCodeLink.fetchFullCatalogueSync(parsed);
            // Alongside the ids, cache each model's server variant names —
            // the thinking dialog/send path resolves levels against these
            // and must never guess a variant the model doesn't define.
            Map<String, List<String>> variants = OpenCodeLink.fetchVariantMapSync();
            if (!variants.isEmpty()) {
                saveModelVariants(variants);
            }
            if (merged.size() > parsed.size()) {
                saveLiveModelsCache(agent.id, merged);
                return merged;
            }
        }

        if (!parsed.isEmpty()) {
            saveLiveModelsCache(agent.id, parsed);
            String detectedDefault = parseDefaultModelFromCliOutput(agent.id, rawOutput);
            if (detectedDefault != null && !detectedDefault.isEmpty()) {
                prefs.edit().putString(KEY_AGENT_REAL_MODEL_PREFIX + agent.id, detectedDefault).apply();
            }
            return parsed;
        }

        List<String> cached = getCachedLiveModels(agent.id);
        if (!cached.isEmpty()) return cached;
        return getKnownModels(agent.id);
    }

    public void queryLiveModelsAsync(CLIAgent agent, LiveModelsCallback callback) {
        new Thread(() -> {
            List<String> models = queryLiveModelsSync(agent);
            if (callback != null) {
                new Handler(Looper.getMainLooper()).post(() -> callback.onModelsLoaded(models));
            }
        }).start();
    }

    /**
     * Automatically pre-fetch live models and real default models in the
     * background for all installed agents so the user never has to tap
     * Refresh manually per agent.
     */
    public void prefetchInstalledModelsAsync(List<CLIAgent> agents, Runnable onAnyLoaded) {
        if (agents == null || agents.isEmpty()) return;
        new Thread(() -> {
            boolean any = false;
            for (CLIAgent agent : agents) {
                if (agent == null || "custom".equals(agent.id)) continue;
                if (!isAgentInstalled(agent)) continue;
                List<String> models = queryLiveModelsSync(agent);
                String real = fetchRealDefaultModel(agent.id);
                if (real != null) {
                    prefs.edit().putString(KEY_AGENT_REAL_MODEL_PREFIX + agent.id, real).apply();
                }
                if ((models != null && !models.isEmpty()) || real != null) {
                    any = true;
                }
            }
            if (any && onAnyLoaded != null) {
                new Handler(Looper.getMainLooper()).post(onAnyLoaded);
            }
        }, "prefetch-agent-models").start();
    }

    // ------------------------------------------------------------------
    // Per-model thinking variants (OpenCode linked mode)
    // ------------------------------------------------------------------

    /** Cache of modelId → comma-joined variant names ("" = known none). */
    public static final String KEY_MODEL_VARIANTS_PREFIX = "model_variants_v1_";

    /** Persist the variant map fetched alongside the OpenCode catalogue. */
    public void saveModelVariants(Map<String, List<String>> variantsByModel) {
        if (variantsByModel == null || variantsByModel.isEmpty()) return;
        SharedPreferences.Editor ed = prefs.edit();
        for (Map.Entry<String, List<String>> e : variantsByModel.entrySet()) {
            StringBuilder sb = new StringBuilder();
            List<String> names = e.getValue();
            if (names != null) {
                for (int i = 0; i < names.size(); i++) {
                    if (i > 0) sb.append(',');
                    sb.append(names.get(i));
                }
            }
            ed.putString(KEY_MODEL_VARIANTS_PREFIX + e.getKey(), sb.toString());
        }
        ed.apply();
    }

    /**
     * The variant names {@code modelId} (full {@code provider/model}) is
     * known to define, or null when nothing has been fetched for it yet.
     * An empty list means "fetched, and the model defines none" — for
     * big-pickle that is the real answer (models.dev gives it
     * {@code reasoning_options: []}, so the server builds it no effort
     * variants), and callers must not invent one.
     */
    public List<String> getModelVariants(String modelId) {
        if (modelId == null) return null;
        String saved = prefs.getString(KEY_MODEL_VARIANTS_PREFIX + modelId, null);
        if (saved == null) return null;
        List<String> out = new ArrayList<>();
        if (!saved.isEmpty()) {
            for (String n : saved.split(",")) {
                String t = n.trim();
                if (!t.isEmpty() && !out.contains(t)) out.add(t);
            }
        }
        return out;
    }

    /**
     * Resolve the stored thinking level for {@code agentId} + {@code modelId}
     * to the server variant name to send, or null when nothing may be sent
     * (Off, unknown variants, or the model doesn't define the mapped name).
     * Only OpenCode has variants; every other agent resolves to null here.
     */
    public String resolveThinkingVariant(String agentId, String modelId, String level) {
        if (!"opencode".equals(agentId)) return null;
        return OpenCodeLink.resolveVariant(level, getModelVariants(modelId));
    }

    /**
     * Reconcile OpenCode's config-route thinking override with the stored
     * level and the currently effective model. The level reaches the
     * server by exactly one route at a time:
     *
     * <ul>
     *   <li>level Off, or the level maps to a variant the model defines →
     *       the per-prompt variant route; the config override is cleared.</li>
     *   <li>otherwise (the model defines no matching variant — big-pickle
     *       defines none at all) → the level's reasoning effort is written
     *       into the serve config for that model
     *       ({@link OpenCodeLink#buildConfigContent}); a running app-owned
     *       server is stopped so it restarts once with the new config.</li>
     * </ul>
     *
     * Safe to call whenever the level or the model changes and before
     * every linked turn; it is a no-op when the state already matches.
     *
     * @return true when the override state changed (a server restart is
     *         pending on the next start)
     */
    public boolean applyOpenCodeThinkingConfig() {
        String selected = getAgentModel("opencode");
        String effectiveModel = (selected == null || selected.equals("default"))
                ? getCachedRealModel("opencode") : selected;
        String level = getAgentThinkingLevel("opencode");
        String variant = resolveThinkingVariant("opencode", effectiveModel, level);
        if (variant != null || level == null || level.startsWith("Off")) {
            return OpenCodeLink.applyConfigReasoningEffort(null, null);
        }
        String effort = OpenCodeLink.effortForLevel(level);
        if (effort == null || effectiveModel == null) {
            // Cannot aim the override at an unknown model yet; leave the
            // state alone — the next turn re-runs this once the real
            // model has been fetched.
            return false;
        }
        return OpenCodeLink.applyConfigReasoningEffort(effectiveModel, effort);
    }

    public void saveLiveModelsCache(String agentId, List<String> models) {
        if (models == null || models.isEmpty()) return;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < models.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(models.get(i));
        }
        prefs.edit().putString(KEY_AGENT_LIVE_MODELS_PREFIX + agentId, sb.toString()).apply();
    }

    public List<String> getCachedLiveModels(String agentId) {
        String saved = prefs.getString(KEY_AGENT_LIVE_MODELS_PREFIX + agentId, null);
        if (saved == null || saved.trim().isEmpty()) return Collections.emptyList();
        String[] parts = saved.split(",");
        List<String> list = new ArrayList<>();
        for (String p : parts) {
            String trimmed = p.trim();
            if (!trimmed.isEmpty() && !list.contains(trimmed)) {
                list.add(trimmed);
            }
        }
        return list;
    }

    // ------------------------------------------------------------------
    // Real default model fetch
    // ------------------------------------------------------------------

    public static final String KEY_AGENT_REAL_MODEL_PREFIX = "agent_real_model_";

    public interface RealModelCallback {
        void onRealModelLoaded(String model);
    }

    /**
     * The model the CLI will actually use when the app passes no
     * {@code --model} — fetched from the CLI's OWN artefacts, never invented:
     *
     * <ul>
     *   <li><b>OpenCode</b> resolves its default exactly the way the CLI does:
     *       the {@code model} field of {@code ~/.config/opencode/opencode.json(c)}
     *       first, then the last-used model the TUI recorded in
     *       {@code ~/.local/state/opencode/model.json} ({@code recent[0]}),
     *       then — only when no provider is connected (no keys in
     *       {@code ~/.local/share/opencode/auth.json}) — OpenCode's built-in
     *       free default {@code opencode/big-pickle}, which is what its TUI
     *       shows out of the box ("Build · Big Pickle"). When a provider IS
     *       connected but neither file names a model, the default is that
     *       provider's own first model, which no file records — null.</li>
     *   <li><b>Claude Code</b>: the app's own AI-Keys model when set (it is
     *       exported as {@code ANTHROPIC_MODEL}, which beats config), else the
     *       {@code model} field of {@code ~/.claude/settings.json}. When
     *       neither exists the default depends on the user's Anthropic plan,
     *       which no local file records — null.</li>
     *   <li><b>Codex</b>: the top-level {@code model = "..."} of
     *       {@code ~/.codex/config.toml}. Unset → plan-dependent — null.</li>
     *   <li>Antigravity, Kiro, Kilo, Grok, Copilot and Custom expose no local
     *       artefact that records a current/default model (their
     *       {@code models} listings do not mark one), so they honestly return
     *       null and the UI keeps the plain "Default (CLI's own default)"
     *       label for them.</li>
     * </ul>
     *
     * <p>Homes are searched in run-environment order: the workshop rootfs
     * home ({@code <rootfs>/root}, where the terminal's proot login lands)
     * first, then the native Termux home. Pure file reads — no process is
     * spawned — but callers should still use
     * {@link #refreshRealModelAsync} off the UI thread.</p>
     */
    public String fetchRealDefaultModel(String agentId) {
        if (agentId == null) return null;
        switch (agentId) {
            case "claude_code": {
                String appModel = getAnthropicModel();
                if (appModel != null && !appModel.trim().isEmpty()) return appModel.trim();
                for (File home : agentHomeDirs()) {
                    String model = parseJsonStringField(
                            readSmallTextFile(new File(home, ".claude/settings.json")), "model");
                    if (model != null) return model;
                }
                return null;
            }
            case "opencode": {
                String configModel = null;
                String recentModel = null;
                boolean hasAuth = false;
                for (File home : agentHomeDirs()) {
                    if (configModel == null) {
                        for (String name : new String[]{"opencode.jsonc", "opencode.json", "config.json"}) {
                            configModel = parseJsonStringField(readSmallTextFile(
                                    new File(home, ".config/opencode/" + name)), "model");
                            if (configModel != null) break;
                        }
                    }
                    if (recentModel == null) {
                        recentModel = parseOpencodeRecentModel(readSmallTextFile(
                                new File(home, ".local/state/opencode/model.json")));
                    }
                    if (!hasAuth) {
                        String auth = readSmallTextFile(
                                new File(home, ".local/share/opencode/auth.json"));
                        hasAuth = auth != null && auth.contains("\"key\"");
                    }
                    if (configModel != null && recentModel != null && hasAuth) break;
                }
                return resolveOpencodeDefaultModel(configModel, recentModel, hasAuth);
            }
            case "codex": {
                for (File home : agentHomeDirs()) {
                    String model = parseCodexTomlModel(
                            readSmallTextFile(new File(home, ".codex/config.toml")));
                    if (model != null) return model;
                }
                return null;
            }
            case "antigravity": {
                for (File home : agentHomeDirs()) {
                    for (String rel : new String[]{
                            ".antigravity/settings.json",
                            ".config/antigravity/settings.json",
                            ".gemini/antigravity/settings.json",
                            ".gemini/settings.json"}) {
                        String content = readSmallTextFile(new File(home, rel));
                        if (content == null) continue;
                        for (String field : new String[]{"model", "defaultModel", "selectedModel"}) {
                            String model = parseJsonStringField(content, field);
                            if (model != null && !model.isEmpty()) return model;
                        }
                    }
                }
                return null;
            }
            default:
                return null;
        }
    }

    /** OpenCode's own default-resolution order, as a pure function for tests. */
    static String resolveOpencodeDefaultModel(String configModel, String recentModel,
                                              boolean hasConnectedProvider) {
        if (configModel != null && !configModel.isEmpty()) return configModel;
        if (recentModel != null && !recentModel.isEmpty()) return recentModel;
        // Keyless out-of-the-box default observed in the CLI's own TUI.
        if (!hasConnectedProvider) return "opencode/big-pickle";
        return null;
    }

    /** First {@code "field": "value"} string in a JSON/JSONC text, or null. */
    static String parseJsonStringField(String content, String field) {
        if (content == null || field == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "\"" + java.util.regex.Pattern.quote(field) + "\"\\s*:\\s*\"([^\"]+)\"")
                .matcher(content);
        return m.find() ? m.group(1) : null;
    }

    /**
     * The first entry of the {@code recent[]} array in OpenCode's
     * {@code ~/.local/state/opencode/model.json}, as {@code provider/model}.
     * Entries are {@code {"providerID": "...", "modelID": "..."}} objects;
     * {@code recent[0]} is the model the TUI last used and will start with.
     */
    static String parseOpencodeRecentModel(String content) {
        if (content == null) return null;
        int idx = content.indexOf("\"recent\"");
        if (idx < 0) return null;
        String scope = content.substring(idx);
        String provider = parseJsonStringField(scope, "providerID");
        String model = parseJsonStringField(scope, "modelID");
        if (model == null || model.isEmpty()) return null;
        return (provider != null && !provider.isEmpty()) ? provider + "/" + model : model;
    }

    /** The top-level {@code model = "..."} of a Codex config.toml, or null. */
    static String parseCodexTomlModel(String content) {
        if (content == null) return null;
        java.util.regex.Pattern pattern =
                java.util.regex.Pattern.compile("^model\\s*=\\s*\"([^\"]+)\"");
        for (String raw : content.split("\n")) {
            String line = raw.trim();
            if (line.startsWith("[")) break; // first section: top-level keys are above it
            java.util.regex.Matcher m = pattern.matcher(line);
            if (m.find()) return m.group(1);
        }
        return null;
    }

    /** Homes an agent CLI may keep its config in, run environment first. */
    private List<File> agentHomeDirs() {
        List<File> homes = new ArrayList<>();
        if (isWorkshopAvailable()) {
            for (String distro : WORKSHOP_DISTRO_CHOICES) {
                for (String rootfs : new String[]{containerRootfsPath(distro), legacyRootfsPath(distro)}) {
                    File root = new File(rootfs);
                    if (root.isDirectory()) homes.add(new File(root, "root"));
                }
            }
        }
        homes.add(new File(TermuxConstants.TERMUX_HOME_DIR_PATH));
        return homes;
    }

    /** Read a small text file fully (config/cmdline sized), or null. */
    static String readSmallTextFile(File file) {
        if (file == null || !file.isFile()) return null;
        try {
            java.io.FileInputStream in = new java.io.FileInputStream(file);
            try {
                byte[] buf = new byte[256 * 1024];
                int n = in.read(buf);
                if (n <= 0) return null;
                return new String(buf, 0, n, java.nio.charset.StandardCharsets.UTF_8);
            } finally {
                in.close();
            }
        } catch (Exception e) {
            return null;
        }
    }

    /** The last fetched real default model for an agent, or null if unknown. */
    public String getCachedRealModel(String agentId) {
        if (agentId == null) return null;
        String value = prefs.getString(KEY_AGENT_REAL_MODEL_PREFIX + agentId, null);
        return (value == null || value.trim().isEmpty()) ? null : value;
    }

    /** Picker label for the Default row: names the real model once fetched. */
    public String getDefaultModelLabel(String agentId) {
        String real = getCachedRealModel(agentId);
        return real != null ? "Default (" + real + ")" : "Default (CLI's own default)";
    }

    /**
     * Fetch the agent's real default model on a background thread (same
     * pattern as {@link #queryLiveModelsAsync}), cache it for the chip and
     * picker, and deliver it on the main thread. A null result clears any
     * stale cache so the UI falls back to the honest plain label.
     */
    public void refreshRealModelAsync(CLIAgent agent, RealModelCallback callback) {
        if (agent == null) {
            if (callback != null) callback.onRealModelLoaded(null);
            return;
        }
        new Thread(() -> {
            String model = fetchRealDefaultModel(agent.id);
            if (model != null) {
                prefs.edit().putString(KEY_AGENT_REAL_MODEL_PREFIX + agent.id, model).apply();
            } else {
                prefs.edit().remove(KEY_AGENT_REAL_MODEL_PREFIX + agent.id).apply();
            }
            if (callback != null) {
                new Handler(Looper.getMainLooper()).post(() -> callback.onRealModelLoaded(model));
            }
        }).start();
    }

    // ------------------------------------------------------------------
    // Running-agent check for terminal sessions
    // ------------------------------------------------------------------

    /** npm package paths that betray a node-hosted agent in a process cmdline. */
    static final String[][] AGENT_CMDLINE_MARKERS = {
            {"claude_code", "@anthropic-ai/claude-code"},
            {"codex", "@openai/codex"},
            {"kilo", "@kilocode/cli"},
            {"github_copilot", "@github/copilot"},
    };

    /**
     * Which agent (if any) a process cmdline belongs to. Only argv[0]'s
     * basename is matched against agent binary names — matching every token
     * would false-positive on things like {@code grep opencode file} — plus
     * npm package markers anywhere in the cmdline for node-hosted CLIs whose
     * argv[0] is just {@code node} / {@code npx}.
     */
    static String matchAgentInCmdline(String cmdline) {
        if (cmdline == null || cmdline.isEmpty()) return null;
        String[] argv = cmdline.split("\u0000");
        if (argv.length == 0) return null;
        String argv0 = argv[0].trim();
        String base = argv0.substring(argv0.lastIndexOf('/') + 1);
        for (CLIAgent agent : AGENTS) {
            if (agent.binaryName != null && !agent.binaryName.isEmpty()
                    && base.equals(agent.binaryName)) {
                return agent.id;
            }
        }
        for (String[] marker : AGENT_CMDLINE_MARKERS) {
            if (cmdline.contains(marker[1])) return marker[0];
        }
        return null;
    }

    /** All descendants of {@code rootPid} in a parent→children map (BFS, cycle-safe). */
    public static java.util.Set<Integer> collectDescendantPids(
            int rootPid, java.util.Map<Integer, java.util.List<Integer>> childrenByParent) {
        java.util.Set<Integer> out = new java.util.LinkedHashSet<>();
        java.util.ArrayDeque<Integer> queue = new java.util.ArrayDeque<>();
        queue.add(rootPid);
        while (!queue.isEmpty()) {
            int cur = queue.poll();
            java.util.List<Integer> kids = childrenByParent.get(cur);
            if (kids == null) continue;
            for (int kid : kids) {
                if (out.add(kid)) queue.add(kid);
            }
        }
        return out;
    }

    /**
     * The agent currently running inside the terminal session whose shell
     * has pid {@code sessionPid}, or null when none is. This reads LIVE
     * /proc state (the session shell's process tree: host bash → proot →
     * rootfs bash → agent), so it cannot go stale the way a persisted flag
     * would — when the agent exits, its process is gone and this returns
     * null again, and a reopened terminal starts it normally.
     */
    public static String findRunningAgentIdForSessionPid(int sessionPid) {
        if (sessionPid <= 0) return null;
        try {
            java.util.Map<Integer, java.util.List<Integer>> children = readProcChildrenMap(sessionPid);
            for (int pid : collectDescendantPids(sessionPid, children)) {
                String agentId = matchAgentInCmdline(
                        readSmallTextFile(new File("/proc/" + pid + "/cmdline")));
                if (agentId != null) return agentId;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /**
     * True when {@code cmdline} is a STANDALONE OpenCode TUI: an opencode
     * process that is neither attached to the shared server ({@code
     * attach}), nor the server itself ({@code serve}), nor a one-shot
     * ({@code run}). A standalone TUI keeps its own session and can never
     * join the GUI's shared conversation — callers use this to tell the
     * user so, instead of letting them assume a sync that isn't there.
     * Pure and unit-testable.
     */
    public static boolean isStandaloneOpenCodeCmdline(String cmdline) {
        if (cmdline == null) return false;
        if (!"opencode".equals(matchAgentInCmdline(cmdline))) return false;
        for (String token : cmdline.split("\u0000")) {
            String t = token.trim();
            if (t.equals("attach") || t.equals("serve") || t.equals("run")) return false;
        }
        return true;
    }

    /**
     * True when a standalone OpenCode TUI (see
     * {@link #isStandaloneOpenCodeCmdline}) is alive in the process tree
     * of terminal session {@code sessionPid}.
     */
    public static boolean isStandaloneOpenCodeTuiInSession(int sessionPid) {
        if (sessionPid <= 0) return false;
        try {
            java.util.Map<Integer, java.util.List<Integer>> children = readProcChildrenMap(sessionPid);
            for (int pid : collectDescendantPids(sessionPid, children)) {
                String cmdline = readSmallTextFile(new File("/proc/" + pid + "/cmdline"));
                if (cmdline != null && isStandaloneOpenCodeCmdline(cmdline)) return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    /**
     * If {@code cmdline} is an {@code opencode attach} process, return the
     * {@code --session} / {@code -s} value it was launched with, {@code ""}
     * when {@code attach} was launched without {@code --session}, or
     * {@code null} when {@code cmdline} is not {@code opencode attach}.
     * Pure and unit-testable.
     */
    public static String extractOpenCodeAttachSessionId(String cmdline) {
        if (cmdline == null) return null;
        if (!"opencode".equals(matchAgentInCmdline(cmdline))) return null;
        String[] argv = cmdline.split("\u0000");
        boolean isAttach = false;
        for (int i = 0; i < argv.length; i++) {
            String t = argv[i].trim();
            if ("attach".equals(t)) {
                isAttach = true;
            } else if (isAttach && ("--session".equals(t) || "-s".equals(t)) && i + 1 < argv.length) {
                return argv[i + 1].trim();
            } else if (isAttach && t.startsWith("--session=")) {
                return t.substring("--session=".length()).trim();
            }
        }
        return isAttach ? "" : null;
    }

    /**
     * Return the {@code --session} id of an {@code opencode attach} process
     * running in {@code sessionPid}, {@code ""} if attached without a session
     * flag, or {@code null} if no {@code opencode attach} is running there.
     */
    public static String getOpenCodeAttachedSessionIdInSession(int sessionPid) {
        if (sessionPid <= 0) return null;
        try {
            java.util.Map<Integer, java.util.List<Integer>> children = readProcChildrenMap(sessionPid);
            for (int pid : collectDescendantPids(sessionPid, children)) {
                String cmdline = readSmallTextFile(new File("/proc/" + pid + "/cmdline"));
                String sid = extractOpenCodeAttachSessionId(cmdline);
                if (sid != null) return sid;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** Extract the {@code --session <id>} value from a shell command string, or null. */
    public static String extractSessionFlagArg(String command) {
        if (command == null || command.isEmpty()) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?:^|\\s)--session(?:=|\\s+)['\"]?([^\\s'\";&|]+)['\"]?")
                .matcher(command);
        return m.find() ? m.group(1) : null;
    }

    /**
     * Parent→children map for the tree under {@code rootPid}. Fast path:
     * {@code /proc/<pid>/task/<pid>/children} walked recursively (only the
     * session's own tree is touched). Fallback when no children file is
     * readable (old kernels): a full /proc ppid scan.
     */
    private static java.util.Map<Integer, java.util.List<Integer>> readProcChildrenMap(int rootPid) {
        java.util.Map<Integer, java.util.List<Integer>> map = new java.util.HashMap<>();
        java.util.ArrayDeque<Integer> queue = new java.util.ArrayDeque<>();
        queue.add(rootPid);
        boolean anyChildrenFile = false;
        while (!queue.isEmpty()) {
            int cur = queue.poll();
            String content = readSmallTextFile(new File("/proc/" + cur + "/task/" + cur + "/children"));
            if (content == null) continue;
            anyChildrenFile = true;
            java.util.List<Integer> kids = new java.util.ArrayList<>();
            for (String token : content.trim().split("\\s+")) {
                if (token.isEmpty()) continue;
                try {
                    int kid = Integer.parseInt(token);
                    kids.add(kid);
                    queue.add(kid);
                } catch (NumberFormatException ignored) {
                }
            }
            if (!kids.isEmpty()) map.put(cur, kids);
        }
        if (anyChildrenFile) return map;

        File[] procEntries = new File("/proc").listFiles();
        if (procEntries == null) return map;
        for (File entry : procEntries) {
            int pid;
            try {
                pid = Integer.parseInt(entry.getName());
            } catch (NumberFormatException e) {
                continue;
            }
            String stat = readSmallTextFile(new File(entry, "stat"));
            if (stat == null) continue;
            int close = stat.lastIndexOf(')');
            if (close < 0) continue;
            String[] fields = stat.substring(close + 1).trim().split("\\s+");
            if (fields.length < 2) continue;
            try {
                int ppid = Integer.parseInt(fields[1]);
                java.util.List<Integer> kids = map.get(ppid);
                if (kids == null) {
                    kids = new java.util.ArrayList<>();
                    map.put(ppid, kids);
                }
                kids.add(pid);
            } catch (NumberFormatException ignored) {
            }
        }
        return map;
    }

    public String getAgentModel(String agentId) {
        String defaultModel = defaultModelForAgent(agentId);
        String saved = prefs.getString(KEY_AGENT_MODEL_PREFIX + agentId, null);
        if (saved == null || saved.isEmpty() || saved.equalsIgnoreCase("default")) {
            return defaultModel;
        }
        if (isAlienModelForAgent(agentId, saved) && !getCachedLiveModels(agentId).contains(saved)) {
            setAgentModel(agentId, null);
            return defaultModel;
        }
        return saved;
    }

    public void setAgentModel(String agentId, String model) {
        if (model == null || model.isEmpty() || model.equalsIgnoreCase("default")) {
            prefs.edit().remove(KEY_AGENT_MODEL_PREFIX + agentId).apply();
        } else {
            prefs.edit().putString(KEY_AGENT_MODEL_PREFIX + agentId, model).apply();
        }
    }

    private static final String KEY_GUI_SESSION_ACTIVE_PREFIX = "gui_session_active_";

    /**
     * Whether the GUI chat has a resumable CLI-side session for this agent.
     * Persisted (not just an activity field) so an activity recreation —
     * rotation, process restart, coming back from the terminal — does not
     * silently drop the "continue" state and restart the conversation.
     */
    public boolean isGuiSessionActive(String agentId) {
        return agentId != null
                && prefs.getBoolean(KEY_GUI_SESSION_ACTIVE_PREFIX + agentId, false);
    }

    public void setGuiSessionActive(String agentId, boolean active) {
        if (agentId == null) return;
        prefs.edit().putBoolean(KEY_GUI_SESSION_ACTIVE_PREFIX + agentId, active).apply();
    }

    /**
     * Environment prelude prepended to every agent command.
     */
    public static String shellPrelude() {
        String cert = TermuxConstants.TERMUX_PREFIX_DIR_PATH + "/etc/tls/cert.pem";
        String termuxHomeBin = TermuxConstants.TERMUX_HOME_DIR_PATH;
        String termuxOpen = TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH + "/termux-open-url";
        String shimBody = "#!/bin/bash\n"
                + "# Xyz.IDE xdg-open shim v2\n"
                + "url=\"$1\"\n"
                + "echo \"Open this URL on your phone browser: $url\"\n"
                + "if [ -z \"$PROOT_TMP_DIR\" ]; then\n"
                + "  for opener in \"" + termuxOpen + "\" \"" + TermuxConstants.TERMUX_PREFIX_DIR_PATH + "/bin/termux-open-url\" termux-open-url termux-open; do\n"
                + "    if command -v \"$opener\" >/dev/null 2>&1; then \"$opener\" \"$url\" >/dev/null 2>&1 & break; fi\n"
                + "  done\n"
                + "fi\n"
                + "exit 0\n";
        String hostAgentTool = TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH + "/xyzide-agent";
        String hostAssistTool = TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH + "/xyzide-assist";
        // TERMUX_PKG_NO_MIRROR_SELECT (exported below): keep pkg on the bootstrap
        // default Cloudflare mirror instead of its test-everything weighted
        // lottery, which picked a slow, stale Chinese mirror on a real device.
        // Related: proot-distro installs must name ncurses + ncurses-utils in the
        // same transaction or an old ncurses-utils pin breaks apt (see wizard).
        return "mkdir -p ~/.local/bin"
            + " && { grep -q 'Xyz.IDE xdg-open shim v2' ~/.local/bin/xdg-open 2>/dev/null || { printf '%b' '" + shimBody.replace("'", "'\\''").replace("\n", "\\n") + "' > ~/.local/bin/xdg-open && chmod +x ~/.local/bin/xdg-open; }; }"
            + " && { [ -x ~/.local/bin/xyzide-agent ] || { [ -f \"" + hostAgentTool + "\" ] && cp \"" + hostAgentTool + "\" ~/.local/bin/xyzide-agent && chmod +x ~/.local/bin/xyzide-agent; } || true; }"
            + " && { { [ -f \"" + hostAssistTool + "\" ] && { [ ! -x ~/.local/bin/xyzide-assist ] || [ \"" + hostAssistTool + "\" -nt ~/.local/bin/xyzide-assist ]; } && cp \"" + hostAssistTool + "\" ~/.local/bin/xyzide-assist && chmod +x ~/.local/bin/xyzide-assist; } || true; }"
            + " && if [ -n \"$PROOT_TMP_DIR\" ]; then"
            + " unset TERMUX_VERSION PREFIX LD_LIBRARY_PATH LD_PRELOAD PYTHONHOME PYTHONPATH;"
            + " export PATH=\"$HOME/.local/bin:$HOME/.hermes/bin:$HOME/.openclaw/bin:$HOME/.cargo/bin:$HOME/.opencode/bin:$HOME/.grok/bin:$HOME/.npm-global/bin:/home/linuxbrew/.linuxbrew/bin:$HOME/.linuxbrew/bin:/root/.local/bin:/root/.hermes/bin:/root/.openclaw/bin:/root/.cargo/bin:/root/.opencode/bin:/root/.grok/bin:/root/.npm-global/bin:/root/.linuxbrew/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin\";"
            + " else export PATH=\"$HOME/.local/bin:$HOME/.hermes/bin:$HOME/.openclaw/bin:$HOME/.cargo/bin:$HOME/.opencode/bin:$HOME/.grok/bin:$HOME/.npm-global/bin:/home/linuxbrew/.linuxbrew/bin:$HOME/.linuxbrew/bin:"
            + termuxHomeBin + "/.local/bin:" + termuxHomeBin + "/.hermes/bin:" + termuxHomeBin + "/.openclaw/bin:" + termuxHomeBin + "/.cargo/bin:" + termuxHomeBin + "/.opencode/bin:"
            + termuxHomeBin + "/.grok/bin:" + termuxHomeBin + "/.npm-global/bin:/root/.local/bin:/root/.hermes/bin:/root/.openclaw/bin:/root/.cargo/bin:/root/.opencode/bin:/root/.grok/bin:/root/.npm-global/bin:/root/.linuxbrew/bin:/usr/local/bin:$PATH\"; fi"
            + " && hash -r 2>/dev/null || true"
            + " && export TERMUX_PKG_NO_MIRROR_SELECT=1 DEBIAN_FRONTEND=noninteractive XYZIDE_DUAL_MACHINE=1 XYZIDE_MACHINE_MOBILE='android' XYZIDE_MACHINE_LINUX='proot-linux'"
            + " && export BROWSER=xdg-open 2>/dev/null || true"
            + " && { [ -f \"" + cert + "\" ] && export SSL_CERT_FILE=\"" + cert + "\" && export NODE_EXTRA_CA_CERTS=\"" + cert + "\" || true; }"
            + (com.termux.app.ai.FreeAIProviderManager.buildActiveExportsFromDisk().isEmpty()
                ? "; "
                : " && " + com.termux.app.ai.FreeAIProviderManager.buildActiveExportsFromDisk());
    }

    /** {@code export} statements for the Anthropic-compatible endpoint, or "" when unset. */
    private String anthropicExports() {
        String authToken = getAnthropicAuthToken();
        String baseUrl = getAnthropicBaseUrl();
        String model = getAnthropicModel();

        StringBuilder exports = new StringBuilder();
        if (!authToken.isEmpty())
            exports.append("export ANTHROPIC_AUTH_TOKEN=\"").append(escapeForDoubleQuotes(authToken)).append("\"; ");
        if (!baseUrl.isEmpty())
            exports.append("export ANTHROPIC_BASE_URL=\"").append(escapeForDoubleQuotes(baseUrl)).append("\"; ");
        if (!model.isEmpty())
            exports.append("export ANTHROPIC_MODEL=\"").append(escapeForDoubleQuotes(model)).append("\"; ");
        return exports.toString();
    }

    /**
     * THE one command that starts OpenCode in a terminal: shell prelude +
     * ensure-the-shared-server + attach to it with the resolver's current
     * session id. Every terminal entry point for OpenCode —
     * {@link #buildLaunchCommand} (spinner, chat terminal button) and
     * {@link #buildLoginCommand} (dashboard/chat Login) — must go through
     * here; any path that falls back to the raw run template starts a
     * standalone TUI in its own session and silently breaks GUI↔CLI sync
     * (the dashboard/chat Login path did exactly that until this was
     * factored out).
     */
    private String openCodeSharedTerminalCommand() {
        return shellPrelude()
            + OpenCodeLink.buildTerminalCommand(OpenCodeLink.getSessionId());
    }

    /**
     * Build the terminal command to launch the given agent interactively.
     */
    public String buildLaunchCommand(CLIAgent agent, String prompt, String workspace) {
        syncAgentContextDocsForWorkspace(workspace);
        if (agent.id.equals("custom")) {
            String customCmd = prefs.getString(KEY_CUSTOM_COMMAND, "");
            if (customCmd.isEmpty()) return "echo 'No custom command configured.'";
            return cdWorkspaceShell(workspace) + customCmd;
        }

        if (agent.isCustomAgent && (agent.runCommandTemplate == null || agent.runCommandTemplate.trim().isEmpty())) {
            return "echo 'No start command configured for " + agent.name.replace("'", "") + ".'";
        }

        String cmd = agent.runCommandTemplate
                .replace("{prompt}", escapeForDoubleQuotes(prompt))
                .replace("{workspace}", escapeForDoubleQuotes(workspace));

        cmd = shellPrelude() + cmd;

        // Linked mode: the terminal must attach to the SHARED OpenCode
        // server instead of starting a separate TUI instance — one live
        // session, shared by GUI and CLI, same conversation on both sides,
        // in BOTH open orders:
        //  - GUI first: the server is already up; the command's ensure
        //    step is a no-op probe and the attach names the GUI's session
        //    (--session <id>, read fresh here at terminal-open time — a
        //    bare attach lands the TUI in a NEW empty session, which a
        //    phone test caught).
        //  - Terminal first: no server exists yet, so the command starts
        //    it (same serve invocation + config the app itself uses)
        //    before attaching; when the GUI later sends, it adopts the
        //    session this TUI created (see OpenCodeLink session adoption).
        // Without the workshop there is no shared environment to serve
        // from, so the plain template command stays as the fallback.
        if (agent.id.equals("opencode") && isWorkshopAvailable()) {
            cmd = openCodeSharedTerminalCommand();
        }

        // Prepend Anthropic vars if Claude Code is selected
        if (agent.id.equals("claude_code")) {
            cmd = anthropicExports() + cmd;
        }

        return cdWorkspaceShell(workspace) + assistBridgeExports() + cmd;
    }

    private static String assistBridgeExports() {
        int port = com.termux.app.assistant.AssistantBridgeServer.getActivePort();
        String tok = com.termux.app.assistant.AssistantBridgeServer.getActiveToken();
        if (port <= 0 || tok == null || tok.isEmpty()) return "";
        return "export XYZIDE_ASSIST_URL=" + singleQuote("http://127.0.0.1:" + port)
                + " XYZIDE_ASSIST_TOKEN=" + singleQuote(tok) + "; ";
    }

    public void syncAgentContextDocsForWorkspace(String workspace) {
        if (context == null) return;
        try {
            com.termux.app.assistant.AssistantBridgeServer.ensureStarted(context);
            new com.termux.app.assistant.PersonalAssistantManager(context).ensureAssistCliInstalled();
        } catch (Exception ignored) {
        }
        String targetPath = (workspace == null || workspace.trim().isEmpty())
                ? TermuxConstants.TERMUX_HOME_DIR_PATH : workspace;
        try {
            File dir = new File(targetPath);
            if (!dir.isDirectory()) return;
            com.termux.app.build.AndroidBuildManager bm = new com.termux.app.build.AndroidBuildManager(context);
            com.termux.app.build.AndroidBuildConfig.syncWorkspaceAgentDocs(
                    dir,
                    TermuxConstants.TERMUX_PREFIX_DIR_PATH,
                    bm.getBuildMode(),
                    bm.checkLocalToolchain().isReady(),
                    bm.getCloudSummary());
        } catch (Exception ignored) {
        }
    }

    /**
     * The non-interactive command the Agent Chat GUI should run for this agent, with the prompt
     * already substituted and the environment prelude applied.
     */
    public String buildGuiPromptCommand(CLIAgent agent, String prompt, String workspace) {
        return buildGuiPromptCommand(agent, prompt, workspace, false);
    }

    /**
     * Build GUI prompt command, incorporating model and thinking level preferences,
     * and optionally continuing/resuming the active session if one exists.
     */
    public String buildGuiPromptCommand(CLIAgent agent, String prompt, String workspace, boolean continueSession) {
        syncAgentContextDocsForWorkspace(workspace);
        String template = getGuiCommand(agent);
        if (template == null || template.trim().isEmpty()) return null;

        if (agent.id.equals("custom")) {
            String customCmd = prefs.getString(KEY_CUSTOM_COMMAND, "");
            if (customCmd.isEmpty()) return null;
            return cdWorkspaceShell(workspace) + shellPrelude() + customCmd;
        }

        String cmd = template
                .replace("{prompt}", escapeForDoubleQuotes(prompt))
                .replace("{workspace}", escapeForDoubleQuotes(workspace));

        String selectedModel = getAgentModel(agent.id);
        String selectedThinking = getAgentThinkingLevel(agent.id);
        int thinkingTokens = getThinkingTokens(selectedThinking);

        // Safety net: never run antigravity without a print flag
        if (agent.id.equals("antigravity") && !hasNonInteractiveFlag(cmd)) {
            cmd = cmd.replaceFirst("\\bagy\\b(?!\\s+(-p|--print|--prompt|-i|models|agents|plugin|update|changelog|install|help))", "agy -p");
        }

        // Apply Model and Thinking parameters based on agent capabilities
        if (agent.id.equals("antigravity")) {
            if (selectedModel != null && !selectedModel.isEmpty() && !selectedModel.equals("default")) {
                cmd = cmd + " --model " + singleQuote(selectedModel);
            }
            String effort = antigravityEffortFlag(thinkingTokens);
            if (effort != null) {
                cmd = cmd + " --effort " + effort;
            }
        } else if (agent.id.equals("codex")) {
            if (selectedModel != null && !selectedModel.isEmpty() && !selectedModel.equals("default")) {
                cmd = cmd + " --model " + singleQuote(selectedModel);
            }
            // "Off" must mean off: no effort flag at all (the CLI then uses
            // its own default). It used to append --reasoning-effort low, and
            // Low (2k) used to map to "medium" — label and applied disagreed.
            if (thinkingTokens > 0) {
                String effort = thinkingTokens <= 2048 ? "low" : (thinkingTokens <= 8192 ? "medium" : "high");
                cmd = cmd + " --reasoning-effort " + effort;
            }
        } else if (agent.id.equals("opencode") || agent.id.equals("grok")
                || agent.id.equals("kiro") || agent.id.equals("kilo") || agent.id.equals("github_copilot")) {
            if (selectedModel != null && !selectedModel.isEmpty() && !selectedModel.equals("default")) {
                cmd = cmd + " --model " + singleQuote(selectedModel);
            }
            if (agent.id.equals("opencode")) {
                // One-shot fallback for the linked thinking level: `opencode
                // run` accepts --variant with the same per-model names the
                // server takes. Append it ONLY when the level resolves
                // against the model's fetched variant list — an unknown
                // variant name is a model-resolution error in the CLI.
                String variantModel = (selectedModel != null && !selectedModel.equals("default"))
                        ? selectedModel : getCachedRealModel(agent.id);
                String variant = resolveThinkingVariant(agent.id, variantModel, selectedThinking);
                if (variant != null) {
                    cmd = cmd + " --variant " + singleQuote(variant);
                }
            }
        }

        // Permission fix: the chat GUI cannot answer interactive tool-approval
        // prompts (one-shot -p processes never read stdin for approvals, so the
        // agent used to get every file edit / command denied). Make sure the
        // agent's auto-approve flag is present even when the user has an older
        // saved GUI-command override that predates the flag.
        cmd = ensureAutoApproveFlag(agent.id, cmd);

        // If continuing an ongoing conversation, resume the previous session
        if (continueSession) {
            if (agent.id.equals("antigravity")) {
                if (!cmd.contains(" -c ") && !cmd.contains(" --continue")) {
                    // Try both spellings: if this agy build rejects --continue the
                    // -c form still resumes; only when both fail do we start fresh.
                    // (With only one form, a rejected flag silently restarted the
                    // conversation on every message.)
                    String continueLong = cmd.replaceFirst("\\bagy\\b", "agy --continue");
                    String continueShort = cmd.replaceFirst("\\bagy\\b", "agy -c");
                    cmd = "{ { " + continueLong + " || " + continueShort + "; } || " + cmd + "; }";
                }
            } else if (agent.id.equals("claude_code")) {
                if (!cmd.contains(" --continue") && !cmd.contains(" -c ")) {
                    String continueCmd = cmd.replaceFirst("\\bclaude\\b", "claude --continue");
                    cmd = "{ " + continueCmd + " || " + cmd + "; }";
                }
            } else if (agent.id.equals("codex")) {
                if (!cmd.contains("resume")) {
                    String continueCmd = cmd.replaceFirst("\\bcodex exec\\b", "codex exec resume --last");
                    cmd = "{ " + continueCmd + " || " + cmd + "; }";
                }
            } else if (agent.id.equals("opencode")) {
                if (!cmd.contains(" -c ") && !cmd.contains(" -s ") && !cmd.contains(" --continue")) {
                    String continueCmd = cmd.replaceFirst("\\bopencode run\\b", "opencode run -c");
                    cmd = "{ " + continueCmd + " || " + cmd + "; }";
                }
            } else if (agent.id.equals("kiro")) {
                if (!cmd.contains(" -c ")) {
                    String continueCmd = cmd.replaceFirst("\\bkiro-cli chat\\b", "kiro-cli chat -c");
                    cmd = "{ " + continueCmd + " || " + cmd + "; }";
                }
            } else if (agent.id.equals("kilo")) {
                if (!cmd.contains(" --continue") && !cmd.contains(" -c ")) {
                    String continueCmd = cmd.replaceFirst("\\bkilo run\\b", "kilo run --continue");
                    cmd = "{ " + continueCmd + " || " + cmd + "; }";
                }
            } else if (agent.id.equals("grok")) {
                if (!cmd.contains(" -c ")) {
                    // Match `grok -p` / `grok ` after shell start or && — never `.grok/bin` in PATH!
                    String continueCmd = cmd.replaceFirst("(?<!\\.)\\bgrok(?=\\s+-p|\\s+|$)", "grok -c");
                    cmd = "{ " + continueCmd + " || " + cmd + "; }";
                }
            }
        }

        cmd = shellPrelude() + cmd;

        // Model and Thinking exports for Claude Code
        if (agent.id.equals("claude_code")) {
            StringBuilder claudeEnv = new StringBuilder();
            if (selectedModel != null && !selectedModel.isEmpty() && !selectedModel.equals("default")) {
                claudeEnv.append("export ANTHROPIC_MODEL=\"").append(escapeForDoubleQuotes(selectedModel)).append("\"; ");
            }
            claudeEnv.append("export ANTHROPIC_THINKING_BUDGET=\"").append(thinkingTokens).append("\"; ");
            if (thinkingTokens > 0) {
                claudeEnv.append("export ANTHROPIC_EXTENDED_THINKING=true; ");
            }
            cmd = claudeEnv.toString() + anthropicExports() + cmd;
        }

        return cdWorkspaceShell(workspace) + assistBridgeExports() + cmd;
    }

    /**
     * Append the agent's auto-approve / skip-permissions flag when the command
     * does not already carry one. GUI chat runs are one-shot: there is no
     * terminal for the CLI to prompt in, so without this flag every tool call
     * that needs approval is silently denied and the agent cannot edit files
     * or run commands from the chat view.
     */
    static String ensureAutoApproveFlag(String agentId, String cmd) {
        if (agentId == null || cmd == null) return cmd;
        switch (agentId) {
            case "claude_code":
            case "antigravity":
                if (!cmd.contains("skip-permissions") && !cmd.contains("permission-mode")) {
                    return cmd + " --dangerously-skip-permissions";
                }
                return cmd;
            case "opencode":
                // OpenCode does not accept Claude's --dangerously-skip-permissions flag.
                return cmd;
            case "codex":
                if (!cmd.contains("bypass-approvals") && !cmd.contains("ask-for-approval")) {
                    return cmd + " --dangerously-bypass-approvals-and-sandbox";
                }
                return cmd;
            case "kiro":
                if (!cmd.contains("trust-all-tools") && !cmd.contains("trust-tools")) {
                    return cmd + " --trust-all-tools";
                }
                return cmd;
            case "github_copilot":
                if (!cmd.contains("allow-all-tools") && !cmd.contains("allow-tool")) {
                    return cmd + " --allow-all-tools";
                }
                return cmd;
            default:
                return cmd;
        }
    }

    /** The GUI command template for an agent: the user's override if set, else the built-in default. */
    public String getGuiCommand(CLIAgent agent) {
        String override = prefs.getString(KEY_GUI_COMMAND_PREFIX + agent.id, null);
        if (override != null) {
            // Self-heal old broken antigravity templates saved without a print flag.
            // e.g. `... && agy "{prompt}"` fails with:
            //   Error: unexpected argument "Hello". Prompts are read only from
            //   -p/--print, -i/--prompt-interactive, or stdin...
            // Any antigravity override without a non-interactive flag is discarded
            // so the built-in `agy -p "{prompt}"` default takes over.
            if (agent.id.equals("antigravity") && !hasNonInteractiveFlag(override)) {
                prefs.edit().remove(KEY_GUI_COMMAND_PREFIX + agent.id).apply();
                return agent.guiPromptTemplate;
            }
            return override;
        }
        return agent.guiPromptTemplate;
    }

    /** True when the command drives agy non-interactively (-p/--print/--prompt/-i). */
    private static boolean hasNonInteractiveFlag(String command) {
        if (command == null) return false;
        // Look for agy followed by a print/interactive flag. Checking the flag next to
        // the binary avoids false positives from PATH entries or other words.
        return command.contains("agy -p")
                || command.contains("agy --print")
                || command.contains("agy --prompt")
                || command.contains("agy -i")
                || command.contains("agy --prompt-interactive");
    }

    /** True when the user has overridden the built-in GUI command for this agent. */
    public boolean hasCustomGuiCommand(String agentId) {
        return prefs.contains(KEY_GUI_COMMAND_PREFIX + agentId);
    }

    /** Store a GUI command override. Passing null/blank restores the built-in default. */
    public void setGuiCommand(String agentId, String command) {
        if (command == null || command.trim().isEmpty()) {
            prefs.edit().remove(KEY_GUI_COMMAND_PREFIX + agentId).apply();
        } else {
            prefs.edit().putString(KEY_GUI_COMMAND_PREFIX + agentId, command.trim()).apply();
        }
    }

    /**
     * Escape a string for use inside a bash double-quoted context, so a prompt containing quotes,
     * backticks or {@code $} cannot break out of the quoting.
     */
    static String escapeForDoubleQuotes(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' || c == '"' || c == '`' || c == '$') sb.append('\\');
            sb.append(c);
        }
        return sb.toString();
    }

    public void setAnthropicAuthToken(String token) {
        prefs.edit().putString("anthropic_auth_token", token).apply();
    }

    public String getAnthropicAuthToken() {
        return prefs.getString("anthropic_auth_token", "");
    }

    public void setAnthropicBaseUrl(String url) {
        prefs.edit().putString("anthropic_base_url", url).apply();
    }

    public String getAnthropicBaseUrl() {
        return prefs.getString("anthropic_base_url", "");
    }

    public void setAnthropicModel(String model) {
        prefs.edit().putString("anthropic_model", model).apply();
    }

    public String getAnthropicModel() {
        return prefs.getString("anthropic_model", "");
    }

    /**
     * Build the install command for an agent, including the CA-trust prelude so npm does not have
     * to fall back to {@code strict-ssl false}.
     */
    public String buildInstallCommand(CLIAgent agent) {
        if (agent == null || agent.installCommand == null || agent.installCommand.trim().isEmpty()) {
            return "echo 'No install command available for this agent.'";
        }
        String install = agent.isCustomAgent
                ? prepareCustomInstallCommand(agent.installCommand)
                : agent.installCommand;
        return shellPrelude() + install;
    }

    /**
     * True when this agent needs an interactive sign-in before the chat GUI can use it.
     * Browser-OAuth agents (antigravity), API-key agents (claude/codex/copilot) and every
     * other bundled CLI all fall back to the terminal for their first-run auth.
     */
    public static boolean needsLogin(CLIAgent agent) {
        return agent != null && !agent.id.equals("custom");
    }

    /**
     * Interactive login command for the terminal. Unlike the GUI {@code -p} command this
     * starts the agent's full TUI so its OAuth / API-key flow can run, with the browser
     * shim prelude applied so the auth URL is at least printed when no browser exists
     * (Ubuntu proot has no Android browser integration).
     */
    public String buildLoginCommand(CLIAgent agent, String workspace) {
        syncAgentContextDocsForWorkspace(workspace);
        if (agent.id.equals("custom")) {
            String customCmd = prefs.getString(KEY_CUSTOM_COMMAND, "");
            if (customCmd.isEmpty()) return "echo 'No custom command configured.'";
            return cdWorkspaceShell(workspace) + shellPrelude() + customCmd;
        }
        String interactive = agent.runCommandTemplate
                .replace("{prompt}", "")
                .replace("{workspace}", workspace);
        String cmd = shellPrelude() + interactive;
        // OpenCode login goes through the SHARED terminal command too:
        // signing in from a standalone TUI session leaves the GUI chat in
        // a different session than the one the user just used — the exact
        // "GUI and CLI are not synced" complaint. Inside the attached
        // TUI, /connect and friends work the same.
        if (agent.id.equals("opencode") && isWorkshopAvailable()) {
            cmd = openCodeSharedTerminalCommand();
        }
        if (agent.id.equals("claude_code")) {
            cmd = anthropicExports() + cmd;
        }
        if (agent.id.equals("antigravity")) {
            cmd = cmd + " ; echo ''; echo '[Xyz.IDE] If no browser opened, copy the URL above into your phone browser, sign in, and paste the code back here.'";
        }
        return cdWorkspaceShell(workspace) + assistBridgeExports() + cmd;
    }

    /**
     * One-shot workshop setup: Ubuntu rootfs (same steps as the terminal boot script) plus
     * every missing agent install back-to-back. This is the closest thing to "bundling"
     * without shipping a multi-GB APK: one tap, everything the terminal would have fetched
     * anyway, in the same environment the terminal uses.
     */
    public String buildSetupAllCommand(java.util.List<CLIAgent> missingAgents) {
        // The command below pkg-installs proot-distro on the host; repo .debs
        // need the translation layer first (see RepoCompatInstaller).
        RepoCompatInstaller.ensureInstalled();
        StringBuilder sb = new StringBuilder();
        sb.append(shellPrelude());
        sb.append("if ! command -v proot-distro &> /dev/null; then pkg update -y && pkg install -y ncurses ncurses-utils proot-distro; fi; ");
        sb.append("if [ ! -d \"$PREFIX/var/lib/proot-distro/installed-rootfs/ubuntu\" ]; then proot-distro install ubuntu; fi; ");
        for (CLIAgent agent : missingAgents) {
            if (agent.installCommand != null && !agent.installCommand.isEmpty()) {
                sb.append("{ echo '=== Installing ").append(agent.name.replace("'", ""))
                  .append(" ==='; ").append(agent.installCommand).append("; } ; ");
            }
        }
        sb.append("echo '=== Setup finished. Restart the terminal once (exec $SHELL -l). ==='; ");
        sb.append("echo 'Installed:'; ");
        sb.append("for b in claude agy codex kiro-cli kilo opencode grok copilot; do command -v \"$b\" >/dev/null 2>&1 && echo \"  $b: $(command -v \"$b\")\" || echo \"  $b: MISSING\"; done");
        return sb.toString();
    }

    /**
     * Save the user's selected agent preference.
     */
    public void setSelectedAgent(String agentId) {
        prefs.edit().putString(KEY_SELECTED_AGENT, agentId).apply();
    }

    /**
     * Get the currently selected agent.
     */
    public CLIAgent getSelectedAgent() {
        syncAgentStateOverridesFromDisk();
        String selectedId = prefs.getString(KEY_SELECTED_AGENT, "opencode");
        for (CLIAgent agent : getAllAgents()) {
            if (agent.id.equals(selectedId)) return agent;
        }
        CLIAgent opencode = findAgent("opencode");
        return opencode != null ? opencode : AGENTS[0];
    }

    /**
     * Find an agent by its ID, searching both built-in and user-created custom agents.
     */
    public CLIAgent findAgentById(String id) {
        if (id == null) return null;
        for (CLIAgent agent : getAllAgents()) {
            if (agent.id.equals(id)) return agent;
        }
        return null;
    }

    // ------------------------------------------------------------------
    // User-created custom AI agents (curl / npm / sudo npm / brew / etc.)
    // ------------------------------------------------------------------

    private static final String KEY_CUSTOM_AGENTS_JSON = "custom_agents_v1";
    private static final String KEY_CUSTOM_AGENTS_MTIME = "custom_agents_file_mtime_v1";
    private static final String KEY_AGENT_STATE_MTIME = "agent_state_override_mtime_v1";
    private static final String XYZIDE_AGENT_CLI_VERSION = "2";

    public static final String AGENT_SETUP_CONTEXT_START = "<!-- XYZIDE_AGENT_SETUP_START -->";
    public static final String AGENT_SETUP_CONTEXT_END = "<!-- XYZIDE_AGENT_SETUP_END -->";
    public static final String DUAL_MACHINE_CONTEXT_START = "<!-- XYZIDE_DUAL_MACHINE_START -->";
    public static final String DUAL_MACHINE_CONTEXT_END = "<!-- XYZIDE_DUAL_MACHINE_END -->";

    /** Shared registry file readable/writable by both the Android UI and CLI agents inside Termux/PRoot. */
    public static File getSharedCustomAgentsFile() {
        return new File(TermuxConstants.TERMUX_HOME_DIR_PATH, ".xyzide/custom_agents.json");
    }

    /** Ensure the ~/.xyzide directory exists so FileObserver can watch it immediately. */
    public static File ensureSharedRegistryDirExists() {
        File dir = getSharedCustomAgentsFile().getParentFile();
        if (dir != null && !dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    /**
     * Collect host + PRoot distro mirror files for {@code ~/.xyzide/<fileName>} so scripts running
     * inside PRoot (with or without bind-mounted TERMUX_HOME) stay unified with Android UI state.
     */
    public static List<File> getCandidateXyzideFiles(String fileName) {
        List<File> files = new ArrayList<>();
        File primary = new File(TermuxConstants.TERMUX_HOME_DIR_PATH, ".xyzide/" + fileName);
        files.add(primary);
        String abs = primary.getAbsolutePath();
        String relUnderRoot = abs.startsWith("/") ? abs.substring(1) : abs;
        for (String distro : WORKSHOP_DISTRO_CHOICES) {
            for (String rootfsPath : new String[]{containerRootfsPath(distro), legacyRootfsPath(distro)}) {
                File rootfs = new File(rootfsPath);
                if (!rootfs.isDirectory()) continue;
                files.add(new File(rootfs, relUnderRoot));
                files.add(new File(rootfs, "root/.xyzide/" + fileName));
            }
        }
        return files;
    }

    /** Return all candidate custom_agents.json paths across host and PRoot distros. */
    public static List<File> getCandidateCustomAgentFiles() {
        return getCandidateXyzideFiles("custom_agents.json");
    }

    /** Apply any select/enable/disable actions written by CLI agents or Personal Assistants via {@code xyzide-agent}. */
    public void syncAgentStateOverridesFromDisk() {
        File newest = null;
        long maxMtime = -1L;
        for (File f : getCandidateXyzideFiles("agent_state_overrides.json")) {
            if (f.isFile() && f.lastModified() >= maxMtime) {
                maxMtime = f.lastModified();
                newest = f;
            }
        }
        if (newest == null) return;
        long savedMtime = prefs.getLong(KEY_AGENT_STATE_MTIME, -1L);
        if (maxMtime == savedMtime) return;
        try {
            Map<String, Object> map = OpenCodeLink.MiniJson.asMap(
                    OpenCodeLink.MiniJson.parse(readSmallTextFile(newest)));
            if (map != null) {
                SharedPreferences.Editor ed = prefs.edit();
                String sel = OpenCodeLink.MiniJson.str(map, "selectedAgent");
                if (sel != null && !sel.trim().isEmpty()) {
                    ed.putString(KEY_SELECTED_AGENT, sel.trim());
                }
                Map<String, Object> enabled = OpenCodeLink.MiniJson.asMap(map.get("enabled"));
                if (enabled != null) {
                    for (Map.Entry<String, Object> entry : enabled.entrySet()) {
                        if (entry.getValue() instanceof Boolean) {
                            ed.putBoolean("agent_enabled_" + entry.getKey(), (Boolean) entry.getValue());
                        }
                    }
                }
                ed.putLong(KEY_AGENT_STATE_MTIME, maxMtime);
                ed.apply();
            }
        } catch (Exception ignored) {
        }
    }

    /** Merge multiple registry JSON lists by agent id; entries from later lists override earlier ones. */
    static List<CLIAgent> mergeCustomAgentLists(List<List<CLIAgent>> sources) {
        java.util.LinkedHashMap<String, CLIAgent> merged = new java.util.LinkedHashMap<>();
        if (sources != null) {
            for (List<CLIAgent> list : sources) {
                if (list == null) continue;
                for (CLIAgent agent : list) {
                    if (agent != null && agent.id != null && !agent.id.isEmpty()
                            && !agent.id.startsWith("custom_assistant_")) {
                        merged.put(agent.id, agent);
                    }
                }
            }
        }
        return new ArrayList<>(merged.values());
    }

    /** Write the same registry payload to the primary file and any already-present container mirrors. */
    private static void writeRegistryAndMirrors(List<CLIAgent> agents) {
        File primary = getSharedCustomAgentsFile();
        writeSharedCustomAgentsFile(primary, agents);
        for (File candidate : getCandidateCustomAgentFiles()) {
            if (!candidate.equals(primary) && candidate.isFile()) {
                writeSharedCustomAgentsFile(candidate, agents);
            }
        }
    }

    /** Return all user-created custom AI agents, syncing any edits made on disk by CLI agents. */
    public List<CLIAgent> getCustomAgents() {
        List<File> candidates = getCandidateCustomAgentFiles();
        List<File> existingFiles = new ArrayList<>();
        long maxMtime = -1L;
        for (File f : candidates) {
            if (f.isFile()) {
                existingFiles.add(f);
                long m = f.lastModified();
                if (m > maxMtime) maxMtime = m;
            }
        }
        if (!existingFiles.isEmpty()) {
            // Sort older -> newer so newer edits win per agent id during merge.
            java.util.Collections.sort(existingFiles, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            List<List<CLIAgent>> parsedSources = new ArrayList<>(existingFiles.size());
            for (File f : existingFiles) {
                parsedSources.add(parseCustomAgents(readSmallTextFile(f)));
            }
            List<CLIAgent> diskAgents = mergeCustomAgentLists(parsedSources);
            String canonicalDisk = serializeCustomAgents(diskAgents);
            String savedCanonical = prefs.getString(KEY_CUSTOM_AGENTS_JSON, "");
            long savedMtime = prefs.getLong(KEY_CUSTOM_AGENTS_MTIME, -1L);
            if (maxMtime != savedMtime || !canonicalDisk.equals(savedCanonical)) {
                List<CLIAgent> prevSaved = parseCustomAgents(savedCanonical);
                java.util.Set<String> prevIds = new java.util.HashSet<>();
                for (CLIAgent p : prevSaved) prevIds.add(p.id);

                // Keep host + any container mirror files unified on disk.
                writeRegistryAndMirrors(diskAgents);
                File primary = getSharedCustomAgentsFile();
                long finalMtime = primary.isFile() ? Math.max(maxMtime, primary.lastModified()) : maxMtime;

                SharedPreferences.Editor ed = prefs.edit();
                ed.putString(KEY_CUSTOM_AGENTS_JSON, canonicalDisk);
                ed.putLong(KEY_CUSTOM_AGENTS_MTIME, finalMtime);
                for (CLIAgent a : diskAgents) {
                    if (!prevIds.contains(a.id) || !prefs.contains("agent_enabled_" + a.id)) {
                        ed.putBoolean("agent_enabled_" + a.id, true);
                    }
                }
                ed.apply();
                invalidateInstallCache();
                return diskAgents;
            }
        }
        List<CLIAgent> saved = parseCustomAgents(prefs.getString(KEY_CUSTOM_AGENTS_JSON, ""));
        File primary = getSharedCustomAgentsFile();
        if (!primary.exists() && !saved.isEmpty()) {
            writeSharedCustomAgentsFile(primary, saved);
            prefs.edit().putLong(KEY_CUSTOM_AGENTS_MTIME, primary.lastModified()).apply();
        }
        return saved;
    }

    /**
     * Return all built-in and user-created custom AI agents. Custom agents are
     * placed right before the legacy {@code "custom"} placeholder entry so they
     * appear cleanly alongside the built-in agents.
     */
    public List<CLIAgent> getAllAgents() {
        List<CLIAgent> custom = getCustomAgents();
        List<CLIAgent> all = new ArrayList<>(AGENTS.length + custom.size());
        CLIAgent fallbackCustom = null;
        for (CLIAgent agent : AGENTS) {
            if ("custom".equals(agent.id)) {
                fallbackCustom = agent;
            } else {
                all.add(agent);
            }
        }
        all.addAll(custom);
        if (fallbackCustom != null) {
            all.add(fallbackCustom);
        }
        return all;
    }

    /** Create a new custom agent or update an existing one by {@code existingId}. */
    public CLIAgent saveCustomAgent(String existingId, String name, String installCommand,
                                    String startCommand, String binaryName,
                                    String description, String iconEmoji) {
        String cleanName = name == null ? "" : name.trim();
        if (cleanName.isEmpty()) cleanName = "Custom Agent";
        String cleanInstall = installCommand == null ? "" : installCommand.trim();
        String cleanStart = startCommand == null ? "" : startCommand.trim();
        String cleanBinary = binaryName == null ? "" : binaryName.trim();
        if (cleanBinary.isEmpty()) {
            cleanBinary = inferBinaryName(cleanStart);
        }
        String cleanDesc = (description == null || description.trim().isEmpty())
                ? "Custom AI coding agent" : description.trim();
        String cleanIcon = (iconEmoji == null || iconEmoji.trim().isEmpty())
                ? "🤖" : iconEmoji.trim();

        List<CLIAgent> existing = getCustomAgents();
        String id = (existingId != null && !existingId.trim().isEmpty())
                ? existingId.trim()
                : generateCustomAgentId(cleanName, existing);

        String preservedGuiTemplate = "";
        for (CLIAgent a : existing) {
            if (a.id.equals(id) && a.guiPromptTemplate != null) {
                preservedGuiTemplate = a.guiPromptTemplate;
                break;
            }
        }

        CLIAgent updated = new CLIAgent(
                id,
                cleanName,
                cleanDesc,
                cleanBinary,
                cleanInstall,
                cleanStart,
                preservedGuiTemplate,
                cleanIcon,
                true
        );

        List<CLIAgent> next = new ArrayList<>(existing.size() + 1);
        boolean replaced = false;
        for (CLIAgent a : existing) {
            if (a.id.equals(id)) {
                next.add(updated);
                replaced = true;
            } else {
                next.add(a);
            }
        }
        if (!replaced) {
            next.add(updated);
        }

        String serialized = serializeCustomAgents(next);
        File registry = getSharedCustomAgentsFile();
        writeRegistryAndMirrors(next);
        prefs.edit()
                .putString(KEY_CUSTOM_AGENTS_JSON, serialized)
                .putLong(KEY_CUSTOM_AGENTS_MTIME, registry.isFile() ? registry.lastModified() : -1L)
                .apply();
        setAgentEnabled(id, true);
        invalidateInstallCache();
        return updated;
    }

    /** Delete a user-created custom agent by id. */
    public boolean deleteCustomAgent(String agentId) {
        if (agentId == null || agentId.trim().isEmpty()) return false;
        List<CLIAgent> existing = getCustomAgents();
        List<CLIAgent> next = new ArrayList<>(existing.size());
        boolean removed = false;
        for (CLIAgent a : existing) {
            if (a.id.equals(agentId)) {
                removed = true;
            } else {
                next.add(a);
            }
        }
        if (!removed) return false;

        File registry = getSharedCustomAgentsFile();
        writeRegistryAndMirrors(next);
        SharedPreferences.Editor ed = prefs.edit();
        ed.putString(KEY_CUSTOM_AGENTS_JSON, serializeCustomAgents(next));
        ed.putLong(KEY_CUSTOM_AGENTS_MTIME, registry.isFile() ? registry.lastModified() : -1L);
        ed.remove("agent_enabled_" + agentId);
        ed.remove(KEY_GUI_COMMAND_PREFIX + agentId);
        ed.remove(KEY_AGENT_MODEL_PREFIX + agentId);
        ed.remove(KEY_AGENT_THINKING_PREFIX + agentId);
        ed.remove(KEY_AGENT_LIVE_MODELS_PREFIX + agentId);
        ed.remove(KEY_AGENT_REAL_MODEL_PREFIX + agentId);
        ed.remove(KEY_GUI_SESSION_ACTIVE_PREFIX + agentId);
        if (agentId.equals(prefs.getString(KEY_SELECTED_AGENT, ""))) {
            ed.putString(KEY_SELECTED_AGENT, "opencode");
        }
        ed.apply();
        invalidateInstallCache();
        return true;
    }

    private static String generateCustomAgentId(String name, List<CLIAgent> existing) {
        String slug = name.toLowerCase(java.util.Locale.US)
                .replaceAll("[^a-z0-9]+", "_")
                .replaceAll("^_+|_+$", "");
        if (slug.isEmpty()) slug = "agent";
        String candidate = "custom_" + slug;
        java.util.Set<String> used = new HashSet<>();
        for (CLIAgent a : existing) used.add(a.id);
        for (CLIAgent a : AGENTS) used.add(a.id);
        int suffix = 2;
        String unique = candidate;
        while (used.contains(unique)) {
            unique = candidate + "_" + suffix++;
        }
        return unique;
    }

    static List<CLIAgent> parseCustomAgents(String json) {
        List<CLIAgent> out = new ArrayList<>();
        if (json == null || json.trim().isEmpty()) return out;
        try {
            List<Object> arr = OpenCodeLink.MiniJson.asList(OpenCodeLink.MiniJson.parse(json));
            if (arr == null) return out;
            for (Object entry : arr) {
                Map<String, Object> obj = OpenCodeLink.MiniJson.asMap(entry);
                if (obj == null) continue;
                String id = OpenCodeLink.MiniJson.str(obj, "id");
                String name = OpenCodeLink.MiniJson.str(obj, "name");
                id = id == null ? "" : id.trim();
                name = name == null ? "" : name.trim();
                if (id.isEmpty() || name.isEmpty()) continue;
                String desc = OpenCodeLink.MiniJson.str(obj, "description");
                String binary = OpenCodeLink.MiniJson.str(obj, "binaryName");
                String installCmd = OpenCodeLink.MiniJson.str(obj, "installCommand");
                String startCmd = OpenCodeLink.MiniJson.str(obj, "runCommandTemplate");
                String guiCmd = OpenCodeLink.MiniJson.str(obj, "guiPromptTemplate");
                String icon = OpenCodeLink.MiniJson.str(obj, "iconEmoji");
                if (desc == null || desc.isEmpty()) desc = "Custom AI coding agent";
                if (binary == null) binary = "";
                if (installCmd == null) installCmd = "";
                if (startCmd == null) startCmd = "";
                if (guiCmd == null) guiCmd = "";
                if (icon == null || icon.isEmpty()) icon = "🤖";
                out.add(new CLIAgent(id, name, desc, binary, installCmd, startCmd, guiCmd, icon, true));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    static String serializeCustomAgents(List<CLIAgent> agents) {
        StringBuilder sb = new StringBuilder("[");
        if (agents != null) {
            boolean first = true;
            for (CLIAgent a : agents) {
                if (a == null) continue;
                if (!first) sb.append(',');
                first = false;
                sb.append('{')
                        .append("\"id\":").append(OpenCodeLink.MiniJson.quote(a.id)).append(',')
                        .append("\"name\":").append(OpenCodeLink.MiniJson.quote(a.name)).append(',')
                        .append("\"description\":").append(OpenCodeLink.MiniJson.quote(a.description)).append(',')
                        .append("\"binaryName\":").append(OpenCodeLink.MiniJson.quote(a.binaryName)).append(',')
                        .append("\"installCommand\":").append(OpenCodeLink.MiniJson.quote(a.installCommand)).append(',')
                        .append("\"runCommandTemplate\":").append(OpenCodeLink.MiniJson.quote(a.runCommandTemplate)).append(',')
                        .append("\"guiPromptTemplate\":").append(OpenCodeLink.MiniJson.quote(a.guiPromptTemplate)).append(',')
                        .append("\"iconEmoji\":").append(OpenCodeLink.MiniJson.quote(a.iconEmoji == null ? "🤖" : a.iconEmoji))
                        .append('}');
            }
        }
        sb.append(']');
        return sb.toString();
    }

    /**
     * Best-effort inference of the CLI executable name from a user-entered start command
     * (e.g. {@code "aider --model gpt-4o"} -&gt; {@code "aider"},
     * {@code "export FOO=1 && gemini"} -&gt; {@code "gemini"}). Returns {@code ""} when
     * the command is a runner like {@code npx}/{@code bunx}/{@code uvx} so status doesn't
     * falsely claim the wrapped agent is installed.
     */
    public static String inferBinaryName(String startCommand) {
        if (startCommand == null) return "";
        String cmd = startCommand.trim();
        if (cmd.isEmpty()) return "";
        // If chained with && or ; take the last segment (usually the actual launch after exports/cd).
        String[] segments = cmd.split("(?:&&|;)");
        String tail = segments[segments.length - 1].trim();
        if (tail.isEmpty()) tail = cmd;
        String[] tokens = tail.split("\\s+");
        for (int i = 0; i < tokens.length; i++) {
            String t = tokens[i].replaceAll("^['\"]|['\"]$", "");
            if (t.isEmpty()) continue;
            if (t.equals("sudo") || t.equals("env") || t.equals("exec") || t.equals("command")) {
                continue;
            }
            if (t.contains("=") && !t.startsWith("/")) {
                continue;
            }
            String base = t.substring(t.lastIndexOf('/') + 1);
            if (base.equals("npx") || base.equals("bunx") || base.equals("uvx")
                    || base.equals("pnpx") || base.equals("bash") || base.equals("sh")) {
                return "";
            }
            if (base.matches("[A-Za-z0-9._+-]+")) {
                return base;
            }
            return "";
        }
        return "";
    }

    /** Default Node.js major release provisioned across PRoot workshops and bundles. */
    public static final int DEFAULT_NODE_MAJOR = 24;

    /**
     * POSIX shell snippet ensuring Node.js &gt;= {@link #DEFAULT_NODE_MAJOR} (Node 24 LTS) and
     * {@code npm} are available. Upgrades older distro packages (e.g. Ubuntu 24.04's Node 18/22)
     * cleanly via NodeSource {@code setup_24.x}.
     */
    public static String buildEnsureNodeLtsCommand() {
        return "_need_node=1; "
                + "if command -v node >/dev/null 2>&1 && command -v npm >/dev/null 2>&1; then "
                + "_nm=$(node -p 'parseInt(process.versions.node.split(\".\")[0],10)' 2>/dev/null || echo 0); "
                + "[ \"$_nm\" -ge " + DEFAULT_NODE_MAJOR + " ] && _need_node=0; "
                + "fi; "
                + "if [ \"$_need_node\" = \"1\" ]; then "
                + "if command -v apt-get >/dev/null 2>&1; then "
                + "{ apt-get update -y || true; } && apt-get install -y curl ca-certificates "
                + "&& curl -fsSL https://deb.nodesource.com/setup_" + DEFAULT_NODE_MAJOR + ".x | bash - "
                + "&& apt-get install -y nodejs; "
                + "elif command -v pacman >/dev/null 2>&1; then pacman -Sy --noconfirm nodejs npm; "
                + "elif command -v apk >/dev/null 2>&1; then apk add --no-cache nodejs npm; "
                + "else pkg install -y nodejs; fi; "
                + "fi";
    }

    /**
     * Prepare a user-supplied custom install command ({@code curl}, {@code npm},
     * {@code sudo npm}, {@code brew}, etc.) so it runs reliably inside the proot
     * Ubuntu workshop or native Termux:
     * <ul>
     *   <li>Provides a {@code sudo()} shim when running as uid 0 without {@code sudo} installed,</li>
     *   <li>Ensures {@code curl} / {@code ca-certificates} when {@code curl} is referenced,</li>
     *   <li>Ensures {@code nodejs} / {@code npm} when {@code npm}/{@code npx} is referenced,</li>
     *   <li>Sets up Linuxbrew when {@code brew} is referenced and missing.</li>
     * </ul>
     */
    public static String prepareCustomInstallCommand(String rawInstallCommand) {
        if (rawInstallCommand == null) return "";
        String cmd = rawInstallCommand.trim();
        if (cmd.isEmpty()) return "";

        StringBuilder prefix = new StringBuilder();
        if (cmd.matches("(?s).*\\bsudo\\b.*")) {
            prefix.append("if ! command -v sudo >/dev/null 2>&1; then sudo() { \"$@\"; }; fi; ");
        }
        String pkgHelper = "if command -v apt-get >/dev/null 2>&1; then { apt-get update -y || true; } && apt-get install -y %s; "
                + "elif command -v pacman >/dev/null 2>&1; then pacman -Sy --noconfirm %s; "
                + "elif command -v apk >/dev/null 2>&1; then apk add --no-cache %s; "
                + "else pkg install -y %s; fi";
        if (cmd.matches("(?s).*\\bcurl\\b.*")) {
            prefix.append("if ! curl --version >/dev/null 2>&1; then ")
                    .append(String.format(pkgHelper, "curl ca-certificates", "curl ca-certificates", "curl ca-certificates", "curl"))
                    .append("; fi; ");
        }
        if (cmd.matches("(?s).*\\bgit\\b.*")) {
            prefix.append("if ! git --version >/dev/null 2>&1; then ")
                    .append(String.format(pkgHelper, "git ca-certificates", "git ca-certificates", "git ca-certificates", "git"))
                    .append("; fi; ");
        }
        if (cmd.matches("(?s).*\\b(npm|npx|pnpm)\\b.*")) {
            prefix.append(buildEnsureNodeLtsCommand()).append("; ");
        }
        if (cmd.matches("(?s).*\\bbrew\\b.*")) {
            prefix.append("if ! command -v brew >/dev/null 2>&1; then "
                    + "{ [ -x /home/linuxbrew/.linuxbrew/bin/brew ] && eval \"$(/home/linuxbrew/.linuxbrew/bin/brew shellenv)\"; } "
                    + "|| { [ -x ~/.linuxbrew/bin/brew ] && eval \"$(~/.linuxbrew/bin/brew shellenv)\"; } "
                    + "|| { echo 'Installing Homebrew (Linuxbrew)...' && { curl --version >/dev/null 2>&1 || apt-get update && apt-get install -y curl ca-certificates git procps file build-essential; } "
                    + "&& NONINTERACTIVE=1 bash -c \"$(curl -fsSL https://raw.githubusercontent.com/Homebrew/install/HEAD/install.sh)\" "
                    + "&& { eval \"$(/home/linuxbrew/.linuxbrew/bin/brew shellenv 2>/dev/null)\" || eval \"$(~/.linuxbrew/bin/brew shellenv 2>/dev/null)\" || true; }; }; "
                    + "fi; ");
        }
        return prefix.toString() + cmd + "; hash -r 2>/dev/null || true";
    }

    static void writeSharedCustomAgentsFile(File registryFile, List<CLIAgent> agents) {
        if (registryFile == null) return;
        try {
            File parent = registryFile.getParentFile();
            if (parent != null && !parent.isDirectory()) {
                parent.mkdirs();
            }
            String json = serializeCustomAgents(agents);
            try (java.io.FileWriter fw = new java.io.FileWriter(registryFile)) {
                fw.write(json);
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * Install/update the {@code xyzide-agent} CLI helper in Termux {@code $PREFIX/bin},
     * {@code $HOME/.local/bin}, and installed workshop rootfs {@code /usr/local/bin} +
     * {@code /root/.local/bin} so any coding agent can install and register other agents.
     */
    public static void ensureAgentCliToolInstalled() {
        String script = buildAgentCliScript();
        List<File> targets = new ArrayList<>();
        File prefixBin = new File(TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH);
        if (prefixBin.isDirectory()) {
            targets.add(new File(prefixBin, "xyzide-agent"));
        }
        File homeDir = new File(TermuxConstants.TERMUX_HOME_DIR_PATH);
        if (homeDir.isDirectory() || (homeDir.getParentFile() != null && homeDir.getParentFile().isDirectory())) {
            targets.add(new File(homeDir, ".local/bin/xyzide-agent"));
        }
        for (String distro : WORKSHOP_DISTRO_CHOICES) {
            for (String rootfsPath : new String[]{containerRootfsPath(distro), legacyRootfsPath(distro)}) {
                File rootfs = new File(rootfsPath);
                if (!rootfs.isDirectory()) continue;
                targets.add(new File(rootfs, "root/.local/bin/xyzide-agent"));
                File usrLocalBin = new File(rootfs, "usr/local/bin");
                if (usrLocalBin.isDirectory()) {
                    targets.add(new File(usrLocalBin, "xyzide-agent"));
                }
            }
        }
        for (File target : targets) {
            writeExecutableScriptIfChanged(target, script);
        }
    }

    private static void writeExecutableScriptIfChanged(File file, String content) {
        try {
            if (file.isFile()) {
                String existing = readSmallTextFile(file);
                if (content.equals(existing)) {
                    file.setExecutable(true, false);
                    return;
                }
            }
            File parent = file.getParentFile();
            if (parent != null && !parent.isDirectory()) {
                parent.mkdirs();
            }
            try (java.io.FileWriter fw = new java.io.FileWriter(file)) {
                fw.write(content);
            }
            try {
                android.system.Os.chmod(file.getAbsolutePath(), 0755);
            } catch (Throwable ignored) {
                file.setExecutable(true, false);
            }
        } catch (Exception ignored) {
        }
    }

    /** Pure-bash + python3/node fallback CLI script for agent-to-agent setup and registration. */
    public static String buildAgentCliScript() {
        String registryPath = getSharedCustomAgentsFile().getAbsolutePath();
        String stateOverridePath = new File(TermuxConstants.TERMUX_HOME_DIR_PATH,
                ".xyzide/agent_state_overrides.json").getAbsolutePath();
        return "#!/usr/bin/env bash\n"
                + "# Xyz.IDE xyzide-agent v" + XYZIDE_AGENT_CLI_VERSION + "\n"
                + "set -e\n"
                + "REGISTRY=\"${XYZIDE_AGENT_REGISTRY:-" + registryPath + "}\"\n"
                + "STATE_FILE=\"${XYZIDE_AGENT_STATE:-" + stateOverridePath + "}\"\n"
                + "mkdir -p \"$(dirname \"$REGISTRY\")\"\n"
                + "[ -f \"$REGISTRY\" ] || printf '[]' > \"$REGISTRY\"\n\n"
                + "usage() {\n"
                + "  cat <<'EOF'\n"
                + "Usage: xyzide-agent <command> [options]\n\n"
                + "Commands:\n"
                + "  list\n"
                + "  register --name \"<Name>\" --start \"<start_cmd>\" [--install \"<install_cmd>\"] [--bin \"<binary>\"] [--desc \"<desc>\"] [--icon \"<emoji>\"]\n"
                + "  install  --name \"<Name>\" --install \"<install_cmd>\" --start \"<start_cmd>\" [--bin \"<binary>\"] [--desc \"<desc>\"] [--icon \"<emoji>\"]\n"
                + "  select   <id_or_name>\n"
                + "  enable   <id_or_name>\n"
                + "  disable  <id_or_name>\n"
                + "  remove   <id_or_name>\n"
                + "EOF\n"
                + "}\n\n"
                + "infer_bin() {\n"
                + "  local cmd=\"$1\" tail first base\n"
                + "  tail=\"${cmd##*&&}\"\n"
                + "  tail=\"${tail##*;}\"\n"
                + "  for tok in $tail; do\n"
                + "    tok=\"${tok#\\\"}\"; tok=\"${tok%\\\"}\"; tok=\"${tok#\\'}\"; tok=\"${tok%\\'}\"\n"
                + "    case \"$tok\" in\n"
                + "      \"\"|sudo|env|exec|command) continue ;;\n"
                + "      *=*) [[ \"$tok\" == /* ]] || continue ;;\n"
                + "    esac\n"
                + "    base=\"${tok##*/}\"\n"
                + "    case \"$base\" in\n"
                + "      npx|bunx|uvx|pnpx|bash|sh) echo \"\"; return 0 ;;\n"
                + "      *) echo \"$base\"; return 0 ;;\n"
                + "    esac\n"
                + "  done\n"
                + "  echo \"\"\n"
                + "}\n\n"
                + "run_install_cmd() {\n"
                + "  local raw=\"$1\"\n"
                + "  if ! command -v sudo >/dev/null 2>&1; then\n"
                + "    sudo() { \"$@\"; }\n"
                + "    export -f sudo 2>/dev/null || true\n"
                + "  fi\n"
                + "  case \"$raw\" in *curl*) command -v curl >/dev/null 2>&1 || { apt-get update && apt-get install -y curl ca-certificates || pkg install -y curl; } ;; esac\n"
                + "  case \"$raw\" in *npm*|*npx*|*pnpm*) " + buildEnsureNodeLtsCommand() + " ;; esac\n"
                + "  eval \"$raw\"\n"
                + "  hash -r 2>/dev/null || true\n"
                + "}\n\n"
                + "upsert_json() {\n"
                + "  local name=\"$1\" start=\"$2\" install=\"$3\" bin=\"$4\" desc=\"$5\" icon=\"$6\"\n"
                + "  [ -n \"$bin\" ] || bin=\"$(infer_bin \"$start\")\"\n"
                + "  [ -n \"$desc\" ] || desc=\"Custom AI coding agent\"\n"
                + "  [ -n \"$icon\" ] || icon=\"🤖\"\n"
                + "  if command -v python3 >/dev/null 2>&1; then\n"
                + "    python3 - \"$REGISTRY\" \"$name\" \"$start\" \"$install\" \"$bin\" \"$desc\" \"$icon\" <<'PY'\n"
                + "import json, re, sys\n"
                + "path, name, start, install, binary, desc, icon = sys.argv[1:8]\n"
                + "try:\n"
                + "    with open(path, 'r', encoding='utf-8') as f:\n"
                + "        data = json.load(f)\n"
                + "    if not isinstance(data, list): data = []\n"
                + "except Exception:\n"
                + "    data = []\n"
                + "slug = re.sub(r'[^a-z0-9]+', '_', name.lower()).strip('_') or 'agent'\n"
                + "target = None\n"
                + "for item in data:\n"
                + "    if item.get('name', '').strip().lower() == name.strip().lower() or item.get('id') == 'custom_' + slug:\n"
                + "        target = item; break\n"
                + "if target is None:\n"
                + "    used = {x.get('id') for x in data}\n"
                + "    cid = 'custom_' + slug\n"
                + "    n = 2\n"
                + "    while cid in used:\n"
                + "        cid = f'custom_{slug}_{n}'; n += 1\n"
                + "    target = {'id': cid}\n"
                + "    data.append(target)\n"
                + "target.update({\n"
                + "    'name': name,\n"
                + "    'description': desc,\n"
                + "    'binaryName': binary,\n"
                + "    'installCommand': install,\n"
                + "    'runCommandTemplate': start,\n"
                + "    'guiPromptTemplate': '',\n"
                + "    'iconEmoji': icon,\n"
                + "})\n"
                + "with open(path, 'w', encoding='utf-8') as f:\n"
                + "    json.dump(data, f, ensure_ascii=False)\n"
                + "print(f\"Registered {name} (id={target['id']}, bin={binary or 'none'}) in {path}\")\n"
                + "PY\n"
                + "  elif command -v node >/dev/null 2>&1; then\n"
                + "    node -e '\n"
                + "      const fs = require(\"fs\");\n"
                + "      const [path, name, start, install, binary, desc, icon] = process.argv.slice(1);\n"
                + "      let data = [];\n"
                + "      try { data = JSON.parse(fs.readFileSync(path, \"utf8\")); if (!Array.isArray(data)) data = []; } catch (e) { data = []; }\n"
                + "      const slug = name.toLowerCase().replace(/[^a-z0-9]+/g, \"_\").replace(/^_+|_+$/g, \"\") || \"agent\";\n"
                + "      let item = data.find(x => (x.name || \"\").trim().toLowerCase() === name.trim().toLowerCase() || x.id === \"custom_\" + slug);\n"
                + "      if (!item) {\n"
                + "        const used = new Set(data.map(x => x.id));\n"
                + "        let cid = \"custom_\" + slug, n = 2;\n"
                + "        while (used.has(cid)) cid = \"custom_\" + slug + \"_\" + (n++);\n"
                + "        item = { id: cid };\n"
                + "        data.push(item);\n"
                + "      }\n"
                + "      Object.assign(item, { name, description: desc, binaryName: binary, installCommand: install, runCommandTemplate: start, guiPromptTemplate: \"\", iconEmoji: icon });\n"
                + "      fs.writeFileSync(path, JSON.stringify(data), \"utf8\");\n"
                + "      console.log(\"Registered \" + name + \" (id=\" + item.id + \", bin=\" + (binary || \"none\") + \") in \" + path);\n"
                + "    ' \"$REGISTRY\" \"$name\" \"$start\" \"$install\" \"$bin\" \"$desc\" \"$icon\"\n"
                + "  else\n"
                + "    esc() { printf '%s' \"$1\" | sed 's/\\\\/\\\\\\\\/g; s/\"/\\\\\"/g; s/\\t/\\\\t/g' | tr '\\n' ' '; }\n"
                + "    local slug=\"$(printf '%s' \"$name\" | tr '[:upper:]' '[:lower:]' | sed 's/[^a-z0-9]/_/g; s/__*/_/g; s/^_//; s/_$//')\"\n"
                + "    [ -n \"$slug\" ] || slug=\"agent\"\n"
                + "    local cid=\"custom_${slug}\"\n"
                + "    local entry=\"{\\\"id\\\":\\\"$cid\\\",\\\"name\\\":\\\"$(esc \"$name\")\\\",\\\"description\\\":\\\"$(esc \"$desc\")\\\",\\\"binaryName\\\":\\\"$(esc \"$bin\")\\\",\\\"installCommand\\\":\\\"$(esc \"$install\")\\\",\\\"runCommandTemplate\\\":\\\"$(esc \"$start\")\\\",\\\"guiPromptTemplate\\\":\\\"\\\",\\\"iconEmoji\\\":\\\"$(esc \"$icon\")\\\"}\"\n"
                + "    local cur=\"$(cat \"$REGISTRY\" 2>/dev/null | tr -d '\\n\\r')\"\n"
                + "    if [ -z \"$cur\" ] || [ \"$cur\" = \"[]\" ]; then\n"
                + "      printf '[%s]' \"$entry\" > \"$REGISTRY\"\n"
                + "    else\n"
                + "      cur=\"${cur%]}\"\n"
                + "      printf '%s,%s]' \"$cur\" \"$entry\" > \"$REGISTRY\"\n"
                + "    fi\n"
                + "    echo \"Registered $name (id=$cid, bin=${bin:-none}) in $REGISTRY\"\n"
                + "  fi\n"
                + "}\n\n"
                + "cmd=\"${1:-help}\"; [ $# -gt 0 ] && shift\n"
                + "case \"$cmd\" in\n"
                + "  list)\n"
                + "    if command -v python3 >/dev/null 2>&1; then\n"
                + "      python3 - \"$REGISTRY\" <<'PY'\n"
                + "import json, shutil, sys\n"
                + "try:\n"
                + "    data = json.load(open(sys.argv[1], 'r', encoding='utf-8'))\n"
                + "except Exception:\n"
                + "    data = []\n"
                + "if not data: print('No custom agents registered yet.')\n"
                + "for a in data:\n"
                + "    b = a.get('binaryName', '')\n"
                + "    p = shutil.which(b) if b else None\n"
                + "    print(f\"- {a.get('name')} ({a.get('id')}): start='{a.get('runCommandTemplate','')}' bin='{b}' path={p or 'unknown'}\")\n"
                + "PY\n"
                + "    else\n"
                + "      cat \"$REGISTRY\"\n"
                + "      echo\n"
                + "    fi\n"
                + "    ;;\n"
                + "  register|install)\n"
                + "    name=\"\"; start=\"\"; install_cmd=\"\"; bin=\"\"; desc=\"\"; icon=\"🤖\"\n"
                + "    while [ $# -gt 0 ]; do\n"
                + "      case \"$1\" in\n"
                + "        --name) name=\"$2\"; shift 2 ;;\n"
                + "        --start) start=\"$2\"; shift 2 ;;\n"
                + "        --install) install_cmd=\"$2\"; shift 2 ;;\n"
                + "        --bin) bin=\"$2\"; shift 2 ;;\n"
                + "        --desc) desc=\"$2\"; shift 2 ;;\n"
                + "        --icon) icon=\"$2\"; shift 2 ;;\n"
                + "        *) echo \"Unknown option: $1\" >&2; exit 1 ;;\n"
                + "      esac\n"
                + "    done\n"
                + "    if [ -z \"$name\" ] || [ -z \"$start\" ]; then\n"
                + "      echo \"Error: --name and --start are required.\" >&2; usage; exit 1\n"
                + "    fi\n"
                + "    if [ \"$cmd\" = \"install\" ] && [ -n \"$install_cmd\" ]; then\n"
                + "      run_install_cmd \"$install_cmd\"\n"
                + "    fi\n"
                + "    upsert_json \"$name\" \"$start\" \"$install_cmd\" \"$bin\" \"$desc\" \"$icon\"\n"
                + "    ;;\n"
                + "  remove|delete)\n"
                + "    target=\"${1:-}\"\n"
                + "    [ -n \"$target\" ] || { echo \"Error: agent id or name required.\" >&2; exit 1; }\n"
                + "    if command -v python3 >/dev/null 2>&1; then\n"
                + "      python3 - \"$REGISTRY\" \"$target\" <<'PY'\n"
                + "import json, sys\n"
                + "path, target = sys.argv[1], sys.argv[2].strip().lower()\n"
                + "data = json.load(open(path, 'r', encoding='utf-8'))\n"
                + "kept = [x for x in data if x.get('id','').lower() != target and x.get('name','').strip().lower() != target]\n"
                + "json.dump(kept, open(path, 'w', encoding='utf-8'), ensure_ascii=False)\n"
                + "print(f'Removed {len(data)-len(kept)} agent(s).')\n"
                + "PY\n"
                + "    elif command -v node >/dev/null 2>&1; then\n"
                + "      node -e 'const fs=require(\"fs\");const [p,t]=process.argv.slice(1);const d=JSON.parse(fs.readFileSync(p,\"utf8\"));const k=d.filter(x=>(x.id||\"\").toLowerCase()!==t.toLowerCase()&&(x.name||\"\").trim().toLowerCase()!==t.toLowerCase());fs.writeFileSync(p,JSON.stringify(k));console.log(\"Removed \"+(d.length-k.length)+\" agent(s).\");' \"$REGISTRY\" \"$target\"\n"
                + "    else\n"
                + "      echo \"python3 or node required to remove entries cleanly.\" >&2; exit 1\n"
                + "    fi\n"
                + "    ;;\n"
                + "  select|enable|disable)\n"
                + "    target=\"${1:-}\"\n"
                + "    [ -n \"$target\" ] || { echo \"Error: agent id or name required.\" >&2; exit 1; }\n"
                + "    if command -v python3 >/dev/null 2>&1; then\n"
                + "      python3 - \"$REGISTRY\" \"$STATE_FILE\" \"$cmd\" \"$target\" <<'PY'\n"
                + "import json, sys\n"
                + "reg_path, state_path, action, raw_target = sys.argv[1:5]\n"
                + "builtins = {'claude':'claude_code','claude code':'claude_code','opencode':'opencode','codex':'codex','antigravity':'antigravity','agy':'antigravity','copilot':'github_copilot','github copilot':'github_copilot','github_copilot':'github_copilot','kiro':'kiro','kiro-cli':'kiro','kilo':'kilo','grok':'grok'}\n"
                + "aid = builtins.get(raw_target.strip().lower(), raw_target.strip())\n"
                + "try:\n"
                + "    for a in json.load(open(reg_path, 'r', encoding='utf-8')):\n"
                + "        if a.get('id','').lower() == aid.lower() or a.get('name','').strip().lower() == raw_target.strip().lower():\n"
                + "            aid = a.get('id'); break\n"
                + "except Exception:\n"
                + "    pass\n"
                + "try:\n"
                + "    st = json.load(open(state_path, 'r', encoding='utf-8'))\n"
                + "except Exception:\n"
                + "    st = {}\n"
                + "enabled = st.get('enabled') if isinstance(st.get('enabled'), dict) else {}\n"
                + "if action == 'select':\n"
                + "    st['selectedAgent'] = aid\n"
                + "    enabled[aid] = True\n"
                + "elif action == 'enable':\n"
                + "    enabled[aid] = True\n"
                + "else:\n"
                + "    enabled[aid] = False\n"
                + "st['enabled'] = enabled\n"
                + "json.dump(st, open(state_path, 'w', encoding='utf-8'), ensure_ascii=False)\n"
                + "print(f'Updated {aid}: {action}')\n"
                + "PY\n"
                + "    else\n"
                + "      echo \"python3 required for select/enable/disable.\" >&2; exit 1\n"
                + "    fi\n"
                + "    ;;\n"
                + "  help|-h|--help|*)\n"
                + "    usage\n"
                + "    ;;\n"
                + "esac\n";
    }

    /**
     * Build the managed Markdown section teaching every CLI agent how to install,
     * configure, and register other coding agents and Personal AI Assistants in Xyz.IDE.
     */
    public static String buildAgentSetupContextSection() {
        return AGENT_SETUP_CONTEXT_START + "\n"
                + "## Cross-Configuring Coding Agents (`xyzide-agent`), Personal Assistants (`xyzide-assist`) & Environment Map\n\n"
                + "- **PRoot Linux vs Android Paths**: Inside Virtual Linux (Ubuntu/PRoot), `$HOME` is `/root`, Android Termux home is bind-mounted at `" + TermuxConstants.TERMUX_HOME_DIR_PATH + "` (`$TERMUX__HOME`), and phone shared storage is at `/sdcard` (`/mnt/sdcard`). Default PATH includes `~/.local/bin`, `~/.hermes/bin`, `~/.openclaw/bin`, `~/.opencode/bin`, `~/.grok/bin`, and `/usr/local/bin`.\n"
                + "- **Personal AI Assistants (`xyzide-assist`) — How to Install & Configure in Virtual Linux**:\n"
                + "  - **Hermes Agent (Nous Research)** (`~/.hermes/bin/hermes`, config in `~/.hermes/.env` & `~/.hermes/config.yaml`):\n"
                + "    ```bash\n"
                + "    for p in \"$HOME\"/.hermes/tools/python-*-bionic; do [ -e \"$p\" ] || continue; rm -rf -- \"$p\"; done\n"
                + "    apt-get update -y && apt-get install -y git curl ca-certificates || true\n"
                + "    curl -fsSL https://raw.githubusercontent.com/NousResearch/hermes-agent/main/scripts/install.sh | bash -s -- --non-interactive --skip-browser --skip-computer-use --verbose\n"
                + "    hermes setup   # or write ~/.hermes/.env (OPENROUTER_API_KEY / OPENAI_API_KEY / OPENAI_BASE_URL) & ~/.hermes/config.yaml\n"
                + "    ```\n"
                + "  - **OpenClaw** (`openclaw`, config in `~/.openclaw/openclaw.json`): `npm install -g openclaw@latest && openclaw config set gateway.mode local` (run `openclaw gateway run --port 18789 --allow-unconfigured` or `openclaw tui`).\n"
                + "  - **Nod (`n8n-io/nod`)**: `git clone --depth 1 https://github.com/n8n-io/nod.git \"$HOME/nod\" && cd \"$HOME/nod\" && pnpm install`.\n"
                + "  - **CLI Management (`xyzide-assist`)**:\n"
                + "    ```bash\n"
                + "    xyzide-assist engines\n"
                + "    xyzide-assist config set --engine openclaw --name \"Assistant\" --provider openai --model gpt-4o --lang hinglish\n"
                + "    xyzide-assist install-engine --name \"CustomBot\" --install \"npm install -g mybot\" --start \"mybot\" --bin \"mybot\"\n"
                + "    xyzide-assist permissions set --preset balanced\n"
                + "    ```\n"
                + "- **Coding Agents (`xyzide-agent`)**: Built-in binaries: `opencode` (`~/.opencode/bin/opencode`), `agy` (`~/.local/bin/agy`), `claude` (`@anthropic-ai/claude-code`), `codex` (`@openai/codex`), `kilo` (`@kilocode/cli`), `grok` (`~/.grok/bin/grok`), `kiro-cli` (`~/.local/bin/kiro-cli`), `copilot` (`@github/copilot`). Install or register new coding agents so they appear immediately in **Coding Agents**, **Terminal**, and **Settings**:\n"
                + "  ```bash\n"
                + "  xyzide-agent install --name \"Gemini CLI\" --install \"npm install -g @google/gemini-cli\" --start \"gemini\" --bin \"gemini\"\n"
                + "  xyzide-agent register --name \"Agent Name\" --install \"<install cmd>\" --start \"<start cmd>\" --bin \"<binary>\"\n"
                + "  ```\n"
                + "- **Other `xyzide-agent` commands**: `xyzide-agent list` | `xyzide-agent select <id>` | `xyzide-agent enable <id>` | `xyzide-agent disable <id>` | `xyzide-agent remove \"<name_or_id>\"`.\n"
                + "- **Agent Workflow Rule**: When the user asks to install or configure an agent/assistant (e.g. Hermes or OpenClaw), run the Virtual Linux install steps directly, inspect existing config (`~/.hermes`, `~/.openclaw`, `xyzide-assist engines`), and only ask the user for missing API keys/provider choices.\n"
                + "- **Free AI Providers & 9Router Local Proxy**: Users can configure free tiers (Groq, Gemini, OpenRouter `:free`, Cerebras, NVIDIA NIM, GitHub Models, OpenCode Free) or run `9router` (`http://127.0.0.1:20128/v1`, Dashboard `http://127.0.0.1:20128/dashboard`, RTK token saver + auto-fallback via Kiro/OpenCode/Vertex) in **Settings -> Free AI Providers & 9Router**. Active provider exports live at `" + com.termux.app.ai.FreeAIProviderManager.getEnvScriptFile().getAbsolutePath() + "` (auto-loaded in PRoot shells).\n"
                + "- **Shared Registry JSON**: `" + getSharedCustomAgentsFile().getAbsolutePath() + "`.\n"
                + AGENT_SETUP_CONTEXT_END;
    }

    /**
     * Managed Markdown section informing every Coding Agent about the user's
     * Two-Machine Architecture (Virtual Linux + Android Phone) and how to split
     * mobile actions vs background Linux workloads cleanly.
     */
    public static String buildDualMachineContextSection() {
        return DUAL_MACHINE_CONTEXT_START + "\n"
                + "## Two-Machine Architecture & Smart Task Splitting (Android + Virtual Linux)\n\n"
                + "You are running in **Xyz.IDE** across **two connected machines on this device** — always recognize both and split tasks accordingly:\n\n"
                + "1. **Machine 1 — Virtual Linux (`$XYZIDE_MACHINE_LINUX` = PRoot Ubuntu / Arch Linux)**\n"
                + "   - **What runs here**: Your shell (`bash`), compilers, Git, Python/Node, builds, servers, downloads, cron/daemons, and heavy processing.\n"
                + "   - **Background Linux execution**: Whenever a task is long-running, a build/download/server, or the user wants background work, run it asynchronously in Virtual Linux using:\n"
                + "     ```bash\n"
                + "     xyzide-assist bg run --name build_job --notify \"./gradlew assembleDebug ...\"\n"
                + "     xyzide-assist bg list\n"
                + "     xyzide-assist bg logs build_job\n"
                + "     ```\n"
                + "     (Using `--notify` automatically sends an Android notification when the background Linux job finishes.)\n\n"
                + "2. **Machine 2 — Host Android Phone (`$XYZIDE_MACHINE_MOBILE` = Android OS via `xyzide-assist`)**\n"
                + "   - **What runs here**: Phone apps, UI interactions, notifications, alarms, clipboard, and built-in browser.\n"
                + "   - **When user asks for mobile/phone tasks** (*open an app, check phone status/apps, tap/type/scroll on screen, set alarm, notify phone, copy clipboard, open URL*), execute directly on Android via `xyzide-assist`:\n"
                + "     ```bash\n"
                + "     xyzide-assist device                                  # Android + Linux status & battery\n"
                + "     xyzide-assist apps [search]                           # list installed phone apps\n"
                + "     xyzide-assist launch-app \"AppName\"                    # open an Android app\n"
                + "     xyzide-assist call \"198\"                              # dial or place phone call\n"
                + "     xyzide-assist screen                                  # read current phone screen UI\n"
                + "     xyzide-assist tap --text \"Button\"                     # tap UI element on phone\n"
                + "     xyzide-assist type \"hello\"                            # type into focused mobile input\n"
                + "     xyzide-assist scroll down                             # scroll phone screen\n"
                + "     xyzide-assist nav back|home|recents|notifications     # Android system navigation\n"
                + "     xyzide-assist notify --title \"Done\" --body \"Msg\"      # Android notification\n"
                + "     xyzide-assist open \"https://...\"                      # open in phone browser / URI\n"
                + "     xyzide-assist clipboard get | clipboard set \"text\"    # Android clipboard\n"
                + "     xyzide-assist alarm --hour 7 --min 30 --label \"Wake\"  # set phone alarm\n"
                + "     ```\n\n"
                + "- **Rule of Thumb**: Mobile UI / Android app action -> **Android (`xyzide-assist`)**; coding / builds / background jobs / automation -> **Virtual Linux (`bash` / `xyzide-assist bg run`)**. Combine both whenever a request spans both machines.\n"
                + DUAL_MACHINE_CONTEXT_END;
    }

    /**
     * Save custom command for the custom agent.
     */
    public void setCustomCommand(String command) {
        prefs.edit().putString(KEY_CUSTOM_COMMAND, command).apply();
    }

    /**
     * Get the saved custom command.
     */
    public String getCustomCommand() {
        return prefs.getString(KEY_CUSTOM_COMMAND, "");
    }

    /**
     * Find an agent by its ID.
     */
    public static CLIAgent findAgent(String id) {
        for (CLIAgent agent : AGENTS) {
            if (agent.id.equals(id)) return agent;
        }
        return null;
    }

    private String shellEscape(String path) {
        return "'" + (path == null ? "" : path).replace("'", "'\\''") + "'";
    }

    /**
     * Build a safe {@code cd} prefix for {@code workspace} that works both
     * on native Termux ({@code /storage/emulated/0/...}) and inside proot
     * workshops where shared storage is bound at {@code /mnt/sdcard/...}.
     * Falls back with {@code || true} so an unmapped directory never aborts
     * the agent launch command.
     */
    public static String cdWorkspaceShell(String workspace) {
        if (workspace == null || workspace.trim().isEmpty()) return "";
        String w = workspace.trim();
        String escaped = "'" + w.replace("'", "'\\''") + "'";
        String prootAlt = null;
        if (w.startsWith("/storage/emulated/0/")) {
            prootAlt = "/mnt/sdcard/" + w.substring("/storage/emulated/0/".length());
        } else if (w.equals("/storage/emulated/0")) {
            prootAlt = "/mnt/sdcard";
        } else if (w.startsWith("/sdcard/")) {
            prootAlt = "/mnt/sdcard/" + w.substring("/sdcard/".length());
        } else if (w.equals("/sdcard")) {
            prootAlt = "/mnt/sdcard";
        }
        if (prootAlt != null) {
            String altEscaped = "'" + prootAlt.replace("'", "'\\''") + "'";
            return "{ cd " + escaped + " 2>/dev/null || cd " + altEscaped + " 2>/dev/null || true; } && ";
        }
        return "{ cd " + escaped + " 2>/dev/null || true; } && ";
    }

    /**
     * Agent status wrapper with install state.
     */
    public static class AgentStatus {
        public final CLIAgent agent;
        /** Binary is in the environment agents run in (workshop if present, else Termux). */
        public final boolean installed;
        /** Binary exists, but only in the OTHER environment — offer Reinstall. */
        public final boolean installedElsewhere;
        /** Detected binary path, if any (workshop path preferred). */
        public final String foundPath;

        public AgentStatus(CLIAgent agent, boolean installed) {
            this(agent, installed, false, null);
        }

        public AgentStatus(CLIAgent agent, boolean installed, boolean installedElsewhere,
                           String foundPath) {
            this.agent = agent;
            this.installed = installed;
            this.installedElsewhere = installedElsewhere;
            this.foundPath = foundPath;
        }
    }
}
