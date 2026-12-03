<div align="center">

<img src="https://capsule-render.vercel.app/api?type=waving&color=0:09090f,50:1e1b4b,100:6366f1&height=210&section=header&text=Xyz.IDE&fontSize=70&fontColor=ffffff&fontAlignY=40&desc=Pocket%20AI%20Coding%20Workstation%20on%20Android&descAlignY=63&descSize=16" alt="Xyz.IDE Banner" />

<img src="art/xyzide-logo.png" width="112" height="112" alt="Xyz.IDE Logo" />

<br />

### Run Autonomous Coding Agents, Personal AI Assistants, 9Router Free Proxy & On-Device APK Builds on Android

[![Version](https://img.shields.io/badge/Version-0.1.3-0284C7?style=for-the-badge&logo=android&logoColor=white)](app/build.gradle)
[![Package](https://img.shields.io/badge/Package-com.xyzide-111827?style=for-the-badge)](app/build.gradle)
[![Linux](https://img.shields.io/badge/Linux-Ubuntu_PRoot_%2B_Termux-E95420?style=for-the-badge&logo=ubuntu&logoColor=white)](app/src/main/java/com/termux/app/terminal/CLIAgentManager.java)
[![9Router](https://img.shields.io/badge/9Router-127.0.0.1:20128-16A34A?style=for-the-badge)](app/src/main/java/com/termux/app/ai/FreeAIProviderManager.java)
[![License](https://img.shields.io/badge/License-GPLv3-DC2626?style=for-the-badge)](LICENSE.md)

<br />

[**Releases & APK**](https://github.com/er-sunny-me/mobile-code/releases) ·
[**Free AI & 9Router**](#-free-ai-providers--9router-proxy) ·
[**Agents & Assistants**](#-coding-agents--personal-assistants) ·
[**Quick Start**](#-quick-start) ·
[**Build & Bundles**](#%EF%B8%8F-build-from-source)

</div>

---

## ✨ Why Xyz.IDE?

**Xyz.IDE** (`com.xyzide`) turns any Android phone into a **Dual-Machine AI IDE**: Android handles the editor, built-in browser, settings UI, and APK builds, while an isolated **Ubuntu PRoot Linux** container runs Node 22, Python, Git, Playwright, Coding CLIs, and Personal AI Assistants cleanly.

<table>
  <tr>
    <td width="50%" valign="top">
      <h4>💸 Free AI &amp; Local 9Router Proxy</h4>
      One-tap free APIs (Groq, Gemini, OpenRouter <code>:free</code>, Cerebras, NVIDIA NIM, OpenCode Free) or run <b>9Router</b> locally on <code>127.0.0.1:20128</code> with Web Dashboard &amp; <b>Route All CLIs</b>.
    </td>
    <td width="50%" valign="top">
      <h4>🤖 9 Coding Agents (TUI + Chat GUI)</h4>
      Run <b>Claude Code, Antigravity CLI, Codex, Kiro, Kilo, OpenCode, Grok, GitHub Copilot</b>, or any custom CLI inside the terminal or native Chat GUI.
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h4>🧠 OpenClaw &amp; Hermes Assistants</h4>
      Separate <b>Personal AI Assistant Hub</b> with Hinglish/Hindi/English persona, persistent memory, background gateway (<code>18789</code>), wake lock &amp; Accessibility actions.
    </td>
    <td width="50%" valign="top">
      <h4>📦 On-Device ARM64 &amp; Cloud APK Builder</h4>
      Detects Android, React Native &amp; Flutter workspaces; builds locally on ARM64 or via GitHub Actions / Remote Builder with live logs and 1-tap APK install.
    </td>
  </tr>
</table>

---

## ⚙️ Architecture at a Glance

```mermaid
flowchart LR
    A["Xyz.IDE Android UI<br/>Home Editor · Settings · Browser"] --> B["Ubuntu PRoot + Termux Host<br/>Shared ~/.xyzide/free_ai_env.sh"]
    B --> C["9Router Proxy<br/>http://127.0.0.1:20128/v1"]
    B --> D["Coding Agents<br/>Claude · Agy · Codex · Kiro · OpenCode"]
    B --> E["Personal Assistants<br/>OpenClaw · Hermes · OpenHuman"]
    A --> F["APK Builder & Playwright<br/>ARM64 Gradle + Headless Chromium"]
```

---

## 🆓 Free AI Providers & `9Router` Proxy

Configure once in **Settings → Free AI Providers & 9Router** — Xyz.IDE automatically writes `~/.xyzide/free_ai_env.sh` and syncs credentials into **PRoot shells**, **Coding Agents**, **OpenClaw** (`openclaw.json`), and **Hermes** (`.hermes/.env`).

| Preset | Endpoint / Model Highlight | Key Needed |
| :--- | :--- | :---: |
| **9Router Local Proxy** | `http://127.0.0.1:20128/v1` • Multi-provider fallback + RTK token saver + `/dashboard` | Optional (`sk_9router`) |
| **OpenCode Free** | `opencode/big-pickle`, `opencode/grok-code` built-in | No Key |
| **Groq Cloud** | `https://api.groq.com/openai/v1` • `llama-3.3-70b-versatile`, `qwen/qwen3-32b` | Free Key |
| **Google Gemini** | AI Studio OpenAI endpoint • `gemini-2.5-flash`, `gemini-2.5-pro` | Free Key |
| **OpenRouter `:free`** | `deepseek/deepseek-chat-v3-0324:free`, `qwen/qwen3-coder:free` | Free Key |
| **Cerebras / NVIDIA / GitHub / Mistral** | `llama-3.3-70b`, `deepseek-r1`, `gpt-4o`, `codestral-latest` | Free Tier / PAT |
| **Ollama / Custom** | `http://127.0.0.1:11434/v1` or any OpenAI/Anthropic `/v1` endpoint | Optional |

> **Mobile 9Router Controls:** Tap **Install 9Router** (clean tarball extract + SQLite runtime) → **Start Router** (detached `127.0.0.1:20128`, 512MB RAM cap) → **Open Dashboard** → **Route All CLIs**.

---

## 🤖 Coding Agents & Personal Assistants

| Coding Agents (`CLIAgentManager`) | Command | Personal Assistants (`PersonalAssistantManager`) | Command |
| :--- | :--- | :--- | :--- |
| 🟠 **Claude Code** | `claude` | 🦞 **OpenClaw** (Gateway &amp; Skills) | `openclaw` |
| 🔵 **Antigravity CLI** | `agy` | 🧠 **Hermes Agent** (Memory &amp; Cron) | `hermes` |
| ⚪ **Codex CLI** | `codex` | 🌐 **Nod** (`n8n-io/nod`) | `nod` |
| 🟢 **Kiro CLI** | `kiro-cli` | 🛰️ **Rakazo** | `rakazo` |
| 🟣 **Kilo CLI** | `kilo` | 🐭 **OpenMausBot** | `openmausbot` |
| 🟡 **OpenCode CLI** | `opencode` | 🧬 **OpenHuman** | `openhuman` |
| ⚫ **Grok CLI** | `grok` | ⚙️ **Custom Assistant / Agent** | *custom* |
| 🐙 **GitHub Copilot CLI** | `copilot` | | |

---

## 📥 Quick Start

1. **Install APK**: Download `MobileCode-v0.1.3-debug_arm64-v8a.apk` (or `_universal.apk`) from [Releases](https://github.com/er-sunny-me/mobile-code/releases).
2. **Setup Wizard**: Grant storage/notification permissions and finish the **Ubuntu PRoot Workshop** setup.
3. **Set Free AI**: Open **Settings → Free AI Providers & 9Router**, pick a free preset or start **9Router**, and save.
4. **Start Coding**: Choose a Coding Agent from the Terminal bar (or open **Personal AI Assistant** in Settings) and start building.

---

## 🛠️ Build From Source

```bash
git clone https://github.com/er-sunny-me/mobile-code.git
cd mobile-code

# Run unit tests (skips workshop assets)
./gradlew :app:testDebugUnitTest -PbundleWorkshop=0

# Build Normal Debug APKs (Ubuntu PRoot bundled ~57MB)
./gradlew :app:assembleDebug

# Build Complete Offline Mega APK (ARM64: Ubuntu + CLIs + Node 22 + Hermes + proot debs)
./gradlew :app:downloadWorkshopBundle :app:assembleDebug \
  -PbundleWorkshop=1 -PbundleAgents=1 -PbundleBigAgents=1 \
  -PbundleNodeAgents=1 -PbundleHermes=1 -PbundleProotDebs=1
```

**Bundle Properties (`app/build.gradle`):**
- `-PbundleWorkshop=1|0` — Ubuntu PRoot rootfs (`arm64` + `x86_64`)
- `-PbundleAgents=1` / `-PbundleBigAgents=1` — CLI agents (`grok`, `kiro-cli`, etc.)
- `-PbundleNodeAgents=1` — Node 22 + `openclaw`, `claude`, `codex`, `kilo`, `copilot` ([build_node_npm_bundle.py](scripts/build_node_npm_bundle.py))
- `-PbundleHermes=1` — Hermes Agent + `uv` + Python 3.14 + `aarch64` wheels ([build_hermes_bundle.py](scripts/build_hermes_bundle.py))
- `-PbundleProotDebs=1` — Offline Termux `aarch64` `proot` / `proot-distro` `.deb` packages

Output APKs: `app/build/outputs/apk/debug/MobileCode-v0.1.3-debug_<abi>.apk`

---

## 📄 Docs & License

- **Guides:** [INSTALLATION.md](INSTALLATION.md) · [SETUP_AI.md](SETUP_AI.md) · [TROUBLESHOOTING.md](TROUBLESHOOTING.md) · [CONTRIBUTING.md](CONTRIBUTING.md)
- **License:** Open-source under **[GPLv3](LICENSE.md)**, built on [Termux](https://github.com/termux/termux-app).

<div align="center">
<img src="https://capsule-render.vercel.app/api?type=waving&color=0:09090f,50:1e1b4b,100:6366f1&height=90&section=footer" alt="Footer" />
</div>
