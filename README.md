<div align="center">

<img src="https://capsule-render.vercel.app/api?type=waving&color=0:0d1117,50:161b22,100:007acc&height=240&section=header&text=Xyz.IDE&fontSize=76&fontColor=ffffff&fontAlignY=38&desc=Pocket%20AI%20Coding%20Workstation%20%E2%80%A2%209Router%20%E2%80%A2%20Ubuntu%20PRoot%20%E2%80%A2%20OpenClaw%20%26%20Hermes&descAlignY=60&descSize=16" alt="Xyz.IDE Header" />

<br />

<img src="art/ic_launcher2.png" width="96" height="96" alt="Xyz.IDE App Icon" />

### *Build, Run, Route & Ship Full Software Projects with Autonomous AI Agents — Directly on Android*

[![Version](https://img.shields.io/badge/Version-0.1.3_(133)-007ACC?style=for-the-badge&logo=android&logoColor=white)](app/build.gradle)
[![Package](https://img.shields.io/badge/Package-com.xyzide-161B22?style=for-the-badge&logo=googleplay&logoColor=white)](app/build.gradle)
[![Runtime](https://img.shields.io/badge/Linux_Core-Ubuntu_PRoot_%2B_Termux-E95420?style=for-the-badge&logo=ubuntu&logoColor=white)](app/src/main/java/com/termux/app/terminal/CLIAgentManager.java)
[![9Router](https://img.shields.io/badge/Local_Proxy-9Router_127.0.0.1:20128-22C55E?style=for-the-badge&logo=fastapi&logoColor=white)](app/src/main/java/com/termux/app/ai/FreeAIProviderManager.java)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-FF4B4B?style=for-the-badge&logo=gnu&logoColor=white)](LICENSE.md)

<br />

[Capabilities](#-core-capabilities) •
[Architecture](#%EF%B8%8F-dual-machine-architecture) •
[Free AI & 9Router](#-free-ai-providers--9router-mobile-proxy) •
[Coding Agents](#-supported-coding-agents) •
[Personal Assistants](#-personal-ai-assistant-hub) •
[Build & Offline Bundles](#%EF%B8%8F-build-from-source--offline-bundles)

</div>

---

## 🌟 What is Xyz.IDE?

**Xyz.IDE** (`com.xyzide`, formerly *Mobile Code*) turns your Android phone into a full **Dual-Machine AI Engineering Workstation** combining an **Android IDE + In-App Browser + APK Builder** on the host side with a clean **Ubuntu PRoot Linux + Termux** environment inside your pocket.

Instead of switching laptops, copying snippets, or paying heavy API bills just to test code on mobile, Xyz.IDE gives you:
- **Zero-Signup / Free-Tier AI Routing** via built-in **Free AI Presets & local `9Router` proxy** (`http://127.0.0.1:20128/v1`).
- **9 Autonomous CLI Coding Agents** (*Claude Code, Antigravity CLI, Codex, Kiro, Kilo, OpenCode, Grok, GitHub Copilot, Custom*) in both TUI Terminal and Chat GUI modes.
- **Dedicated Personal AI Assistant Hub** (*OpenClaw, Hermes Agent, Nod, Rakazo, OpenMausBot, OpenHuman*) with persistent memory, Hinglish/Hindi/English persona, gateway service, and Android Accessibility bridge.
- **On-Device ARM64 & Cloud Gradle APK Builder** for Android, React Native, and Flutter projects — edit, build, and install APKs straight on your phone.

---

## ⚙️ Dual-Machine Architecture

```mermaid
flowchart LR
    UI["Android IDE UI<br/>ZeroCodeHome · Settings · Browser"] --> Shell["Dual-Machine Shell<br/>Termux Bionic Host + Ubuntu PRoot Linux"]
    Shell --> Env["~/.xyzide/free_ai_env.sh<br/>Auto-sourced across all tools"]
    Env --> Router["9Router Mobile Proxy<br/>127.0.0.1:20128/v1 + /dashboard"]
    Env --> Agents["Coding Agents<br/>Claude · Agy · Codex · Kiro · OpenCode"]
    Env --> Assist["Personal Assistants<br/>OpenClaw · Hermes · OpenHuman"]
    UI --> Builder["AndroidBuildManager<br/>Local ARM64 / GitHub Actions / Remote"]
    UI --> Web["Hybrid Browser<br/>Android WebView + PRoot Playwright"]
```

- **Host-Guest Isolation**: Ubuntu PRoot unsets conflicting host Bionic variables (`LD_LIBRARY_PATH`, `LD_PRELOAD`, `PYTHONHOME`) and strips host `/usr/bin` collisions so Linux glibc tools (`curl`, `node`, `python3`, `git`, `9router`, `hermes`) run cleanly without `"required file not found"` errors.
- **Persistent Background Services**: Local `9Router` runs detached on the Termux host wrapping PRoot with `--max-old-space-size=512` and SQLite runtime (`node:sqlite` / `sql.js`), avoiding `proot --kill-on-exit` termination and desktop tray hangs.

---

## 🚀 Core Capabilities

<table>
  <tr>
    <td width="50%" valign="top">
      <h3>💸 Free AI Providers &amp; 9Router Proxy</h3>
      <p>Configure free-tier cloud APIs or run a local <b>9Router</b> gateway directly on <code>127.0.0.1:20128</code> with <b>Route All CLIs</b> in one tap — syncing OpenAI, Anthropic, Gemini, and OpenCode env vars automatically.</p>
    </td>
    <td width="50%" valign="top">
      <h3>🤖 Dual-Mode Coding Agents</h3>
      <p>Launch agents directly inside a full interactive <b>Termux / PRoot Terminal</b> or interact cleanly via the native <b>Agent Chat GUI</b> with live model detection and one-tap installs.</p>
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>🧠 Personal AI Assistant Hub</h3>
      <p>Keep personal assistants (<b>OpenClaw</b>, <b>Hermes Agent</b>, etc.) separate from coding agents with custom language (<i>Auto / Hinglish / English / Hindi</i>), tone, heartbeat/daemon options, and Android Accessibility actions.</p>
    </td>
    <td width="50%" valign="top">
      <h3>📦 One-Tap Android APK Builder</h3>
      <p>Auto-detects Native Android, React Native, and Flutter workspaces. Build locally on <b>ARM64</b> or offload to <b>GitHub Actions / Remote Server</b>, inspect live build progress logs, and install APKs directly.</p>
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>🌐 Hybrid WebView + Playwright AI</h3>
      <p>Preview local dev servers (<code>:3000</code>, <code>:5173</code>, <code>:8080</code>) or the live <b>9Router Dashboard</b> (<code>127.0.0.1:20128/dashboard</code>) in the built-in browser while AI agents automate headless Chromium in PRoot.</p>
    </td>
    <td width="50%" valign="top">
      <h3>📂 Mobile IDE, Git &amp; Multimodal Terminal</h3>
      <p>Live <code>FileObserver</code> workspace tree, code editor with line numbers, Git staging/commits/push, ObjectBox task &amp; memory DB, <code>📎</code> gallery image prompts, and customizable coding extra keys.</p>
    </td>
  </tr>
</table>

---

## 🆓 Free AI Providers & `9Router` Mobile Proxy

Open **Settings → Free AI Providers & 9Router** (`FreeAIProvidersPreference`) to configure and sync credentials across all Coding Agents, Terminal shells, **OpenClaw** (`openclaw.json`), and **Hermes** (`.hermes/.env`) without losing per-provider keys when switching presets.

| Preset ID | Provider | Endpoint / Mode | Default Free / Starter Highlights |
| :--- | :--- | :--- | :--- |
| `9router` | **9Router Local Proxy** | `http://127.0.0.1:20128/v1` | Multi-provider fallback (Kiro Free, OpenCode Free, Vertex) + RTK token saver + Web Dashboard |
| `opencode_free` | **OpenCode Free** | Zero-Key Built-in | `opencode/big-pickle`, `opencode/grok-code` with no signup |
| `groq` | **Groq Cloud** | `https://api.groq.com/openai/v1` | `llama-3.3-70b-versatile`, `llama-3.1-8b-instant`, `qwen/qwen3-32b` |
| `gemini` | **Google Gemini (AI Studio)** | `https://generativelanguage.googleapis.com/v1beta/openai/` | `gemini-2.5-flash`, `gemini-2.5-pro`, `gemini-2.0-flash` |
| `openrouter` | **OpenRouter (`:free`)** | `https://openrouter.ai/api/v1` | `deepseek/deepseek-chat-v3-0324:free`, `qwen/qwen3-coder:free`, `meta-llama/llama-3.3-70b-instruct:free` |
| `cerebras` | **Cerebras Inference** | `https://api.cerebras.ai/v1` | `llama-3.3-70b`, `qwen-3-32b`, `llama3.1-8b` |
| `nvidia` | **NVIDIA NIM** | `https://integrate.api.nvidia.com/v1` | `meta/llama-3.3-70b-instruct`, `deepseek-ai/deepseek-r1`, `qwen/qwen2.5-coder-32b-instruct` |
| `github_models` | **GitHub Models** | `https://models.inference.ai.azure.com` | `gpt-4o`, `gpt-4o-mini`, `DeepSeek-R1`, `Meta-Llama-3.3-70B-Instruct` |
| `mistral` | **Mistral / Codestral** | `https://api.mistral.ai/v1` | `codestral-latest`, `mistral-small-latest`, `open-mistral-nemo` |
| `ollama` | **Ollama (Local / LAN)** | `http://127.0.0.1:11434/v1` | `qwen2.5-coder:7b`, `llama3.2:3b`, `deepseek-r1:8b` |
| `custom` | **Custom Compatible** | Any `/v1` URL | OpenAI & Anthropic compatible proxy endpoints |

### Mobile-Tuned `9Router` Flow
1. Tap **Install 9Router** — fetches the official `9router` release tarball cleanly via `curl` + `tar` into `/usr/local/lib/node_modules/9router` (bypassing PRoot symlink issues and desktop tray downloads) and warms up SQLite.
2. Tap **Start Router** — launches `node --max-old-space-size=512 custom-server.js` bound to `127.0.0.1:20128`.
3. Tap **Open Dashboard** — opens `http://127.0.0.1:20128/dashboard` right inside the in-app browser (auto-starting the router if stopped).
4. Tap **Route All CLIs** — writes `~/.xyzide/free_ai_env.sh` and syncs all Coding Agents + OpenClaw/Hermes to `9Router`.

---

## 🤖 Supported Coding Agents

Manage defaults and installs under **Settings → Coding Agents** (`CLIAgentManager`) or from the Terminal Agent Dropdown:

| Agent | Binary | Interactive TUI | Agent Chat GUI Mode |
| :--- | :--- | :--- | :--- |
| 🟠 **Claude Code** | `claude` | `claude` | `claude -p "{prompt}" --dangerously-skip-permissions` |
| 🔵 **Antigravity CLI** | `agy` | `agy` | `agy -p "{prompt}" --dangerously-skip-permissions` |
| ⚪ **Codex CLI** | `codex` | `codex` | `codex exec "{prompt}" --dangerously-bypass-approvals-and-sandbox` |
| 🟢 **Kiro CLI** | `kiro-cli` | `kiro-cli` | `kiro-cli chat "{prompt}" --trust-all-tools` |
| 🟣 **Kilo CLI** | `kilo` | `kilo` | `kilo run "{prompt}"` |
| 🟡 **OpenCode CLI** | `opencode` | `opencode` | `opencode run "{prompt}" --dangerously-skip-permissions` |
| ⚫ **Grok CLI** | `grok` | `grok` | `grok -p "{prompt}"` |
| 🐙 **GitHub Copilot CLI** | `copilot` | `npx -y @github/copilot` | `npx -y @github/copilot -p "{prompt}" --allow-all-tools` |
| ⚙️ **Custom Agent** | *user-defined* | `{custom_command}` | `{custom_command}` |

---

## 🧠 Personal AI Assistant Hub

Configured in **Settings → Personal AI Assistant** (`PersonalAssistantActivity` + `PersonalAssistantManager`), kept isolated from project coding CLI sessions:

- 🦞 **OpenClaw** (`openclaw`) — Autonomous personal AI assistant with local gateway (`18789`), skills, and multi-channel tools (`openclaw.json` synced automatically).
- 🧠 **Hermes Agent** (`hermes`) — Nous Research Hermes agent with persistent memory & cron automation (`.hermes/.env` synced automatically, mobile `--skip-browser --skip-computer-use` installer).
- 🌐 **Nod** (`n8n-io/nod`) • 🛰️ **Rakazo** • 🐭 **OpenMausBot** • 🧬 **OpenHuman** + **Custom Assistant** support.
- Includes **Android Permission Manager**, optional **Background Daemon & Wake Lock**, custom **System Prompt / Temperature / Max Steps**, and **Accessibility Bridge** actions.

---

## 📥 Getting Started on Android

1. Download the latest APK (`MobileCode-v0.1.3-debug_arm64-v8a.apk` for modern phones or `_universal.apk`) from [GitHub Releases](https://github.com/er-sunny-me/mobile-code/releases) (or build from source below).
2. Enable **"Install from Unknown Sources"** and grant Storage/Notification permissions on first launch.
3. Complete the **Setup Wizard** to provision the bundled **Ubuntu PRoot Workshop**.
4. Open **Settings**:
   - Choose a free provider (or start **9Router**) under **Free AI Providers & 9Router**, or
   - Enable your preferred **Coding Agent** / **Personal Assistant** and launch it directly from the Terminal or Home Hub.

---

## 🛠️ Build From Source & Offline Bundles

### Prerequisites
- JDK 17+ (or Android Studio JBR) & Android SDK (`compileSdk 36`, `minSdk 24`, `targetSdk 28`)
- Python 3 (only required when generating offline Node/Hermes bundle tarballs)

### Commands

```bash
# 1. Clone the repository
git clone https://github.com/er-sunny-me/mobile-code.git
cd mobile-code

# 2. Run unit test suite (skip downloading workshop assets during tests)
./gradlew :app:testDebugUnitTest -PbundleWorkshop=0

# 3. Build Normal Debug APKs (includes Ubuntu PRoot rootfs offline ~57MB)
./gradlew :app:assembleDebug

# 4. Build Complete Offline Mega APK (ARM64: Ubuntu + CLIs + Grok/Kiro + Node 22 + Hermes + proot debs)
./gradlew :app:downloadWorkshopBundle :app:assembleDebug \
  -PbundleWorkshop=1 \
  -PbundleAgents=1 \
  -PbundleBigAgents=1 \
  -PbundleNodeAgents=1 \
  -PbundleHermes=1 \
  -PbundleProotDebs=1
```

### Gradle Bundle Flags (`app/build.gradle`)

| Property | Default | Description |
| :--- | :---: | :--- |
| `-PbundleWorkshop=1\|0` | `1` | Bundles Ubuntu PRoot rootfs (`arm64` + `x86_64`) into APK assets |
| `-PbundleProotDebs=1\|0` | `0` | Bundles Termux `aarch64` `proot` / `proot-distro` `.deb` closure |
| `-PbundleAgents=1\|0` | `0` | Bundles lightweight CLI agent binaries (`~90MB`) |
| `-PbundleBigAgents=1\|0` | `0` | Bundles `grok` & `kiro-cli` ARM64 binaries |
| `-PbundleNodeAgents=1\|0` | `0` | Bundles Node v22 + `openclaw`, `claude`, `codex`, `kilo`, `copilot` (`scripts/build_node_npm_bundle.py`) |
| `-PbundleHermes=1\|0` | `0` | Bundles Hermes Agent + `uv` + CPython 3.14 + `aarch64` wheels (`scripts/build_hermes_bundle.py`) |

Compiled APKs are output to `app/build/outputs/apk/debug/MobileCode-v0.1.3-debug_<abi>.apk` (`arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`, and `universal`).

---

## 🤝 Contributing & Documentation

- Contributions, new CLI agent integrations, and mobile UX improvements are always welcome — see [CONTRIBUTING.md](CONTRIBUTING.md).
- Additional guides: [INSTALLATION.md](INSTALLATION.md) • [SETUP_AI.md](SETUP_AI.md) • [TROUBLESHOOTING.md](TROUBLESHOOTING.md) • [ROADMAP.md](ROADMAP.md)

<div align="center">

### License

**Xyz.IDE** (`mobile-code`) is free open-source software licensed under the **[GPLv3 License](LICENSE.md)**.  
Built upon the [Termux](https://github.com/termux/termux-app) ecosystem with ❤️ for mobile developers.

<img src="https://capsule-render.vercel.app/api?type=waving&color=0:0d1117,50:161b22,100:007acc&height=100&section=footer" alt="Footer" />

</div>
