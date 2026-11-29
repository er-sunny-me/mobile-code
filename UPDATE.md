# Update & Bug-Fix Log

This file records user-visible changes, fixes, and verification results for Xyz.IDE.
New completed work should be added at the top of the **Updates** or **Bug fixes** sections.

## Latest — 2026-11-29

### Updates

- Added a secure, embedded Termux:API-compatible bridge for Personal AI Assistants and Coding Agents.
- Added `xyzide-assist api` commands for:
  - battery status
  - Wi-Fi connection information
  - Android toast messages
  - vibration
  - music/alarm/ring/notification/system/call volume inspection and control
  - camera torch on/off
- Added an optional **Camera & Torch** Android permission in the Assistant permission flow.
- Added GPL source attribution for the Termux:API-derived compatibility layer in `THIRD_PARTY_NOTICES.md`.
- Updated Personal Assistant instructions so an agent can discover and use the new phone-control commands.

### Bug fixes

- Hermes/PRoot launch preparation now avoids accidentally using Android/Termux Bionic Python inside the Linux environment.
- Personal Assistant installers now verify that the expected command is actually installed instead of treating exit code `0` alone as success.
- When a Personal Assistant installation fails, the selected installed Coding Agent can receive the failure log and attempt a background repair.
- Terminal header now exposes fullscreen directly; less-frequent actions stay in the three-dot menu.
- Removed the duplicate Coding Agents item from Settings.
- Settings top visual line/status appearance was changed to the dark theme.

### Verification

- `:app:compileDebugJavaWithJavac` passed.
- `:app:testDebugUnitTest --tests com.termux.app.assistant.PersonalAssistantAndPermissionsTest` passed.
- `:app:assembleDebug` passed.

## How to add the next entry

Use this format and keep newest entries at the top:

```md
## Latest — YYYY-MM-DD

### Updates
- What was added or changed.

### Bug fixes
- Problem fixed and the user-visible result.

### Verification
- Test, build, or manual check performed.
```
