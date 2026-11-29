# Third-party notices

## Termux:API

`app/src/main/java/com/termux/app/assistant/TermuxApiCompat.java` adapts the battery,
Wi-Fi connection, volume, torch, toast, and vibration behaviour from the
[Termux:API](https://github.com/termux/termux-api) project, revision
`fc26ce17e3badf85d4df191af364fcf7798047f1`.

The referenced upstream implementation includes `BatteryStatusAPI.java`, `WifiAPI.java`,
`VolumeAPI.java`, `TorchAPI.java`, and `TermuxApiReceiver.java`.

Termux:API is Copyright 2015-2026 Fredrik Fornwall and Termux contributors and is licensed
under the GNU General Public License, version 3 or later. The embedded compatibility layer is
also distributed under GPL-3.0-or-later. The upstream add-on's broadcast/socket protocol has not
been copied; the Xyz.IDE bridge keeps calls localhost-only and routes them through its own
permission manager.
