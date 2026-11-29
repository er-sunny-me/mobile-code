package com.termux.app.assistant;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.termux.app.terminal.OpenCodeLink;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

public class PersonalAssistantAndPermissionsTest {

    @Test
    public void builtInEnginesIncludeAllPersonalAssistants() {
        List<String> ids = new java.util.ArrayList<>();
        for (PersonalAssistantManager.AssistantEngine e : PersonalAssistantManager.BUILT_IN_ENGINES) {
            ids.add(e.id);
        }
        assertTrue(ids.contains("openclaw"));
        assertTrue(ids.contains("hermes"));
        assertTrue(ids.contains("nod"));
        assertTrue(ids.contains("rakazo"));
        assertTrue(ids.contains("openmausbot"));
        assertTrue(ids.contains("openhuman"));
        assertTrue(ids.size() >= 5);
        assertFalse(new PersonalAssistantManager.AssistantConfig().displayName.toLowerCase().contains("jarvis"));
        String prepared = com.termux.app.terminal.CLIAgentManager.prepareCustomInstallCommand("npm install -g rakazo");
        assertFalse(prepared.contains("proot-distro login"));
        String rawStart = PersonalAssistantManager.buildRawStartCommand(
                PersonalAssistantManager.BUILT_IN_ENGINES[1],
                new PersonalAssistantManager.AssistantConfig(), "");
        assertFalse(rawStart.contains("proot-distro login"));
        assertTrue(rawStart.contains("hermes"));
        assertTrue(PersonalAssistantManager.BUILT_IN_ENGINES[0].installCommand.contains("--no-onboard"));
        assertTrue(PersonalAssistantManager.BUILT_IN_ENGINES[0].gatewayStartCommand.contains("--allow-unconfigured"));
        assertTrue(PersonalAssistantManager.BUILT_IN_ENGINES[0].startCommand.contains("gateway.mode local"));
        assertTrue(PersonalAssistantManager.BUILT_IN_ENGINES[0].startCommand.contains("openclaw chat"));
        assertTrue(PersonalAssistantManager.BUILT_IN_ENGINES[0].startCommand.contains("openclaw tui"));
        assertTrue(PersonalAssistantManager.BUILT_IN_ENGINES[3].installCommand.contains("elie222/rakazo"));
        assertTrue(PersonalAssistantManager.BUILT_IN_ENGINES[4].installCommand.contains("milind-soni/OpenMausBot"));
    }

    @Test
    public void customEnginesRoundTripPreservesFieldsAndInfersBinary() {
        PersonalAssistantManager.AssistantEngine custom = new PersonalAssistantManager.AssistantEngine(
                "pa_zeroclaw", "ZeroClaw", "🤖", "Fast local assistant",
                "zeroclaw", "curl -fsSL https://example.com/zc.sh | bash", "zeroclaw chat", "", "zeroclaw chat", true
        );
        String json = PersonalAssistantManager.serializeCustomEngines(Collections.singletonList(custom));
        List<PersonalAssistantManager.AssistantEngine> parsed = PersonalAssistantManager.parseCustomEngines(json);
        assertEquals(1, parsed.size());
        assertEquals("pa_zeroclaw", parsed.get(0).id);
        assertEquals("ZeroClaw", parsed.get(0).name);
        assertEquals("zeroclaw", parsed.get(0).binaryName);
        assertEquals("zeroclaw chat", parsed.get(0).startCommand);
        assertTrue(parsed.get(0).isCustom);
    }

    @Test
    public void envExportsInjectProviderKeysBridgeTokenAndValidExtraEnv() {
        PersonalAssistantManager.AssistantConfig cfg = new PersonalAssistantManager.AssistantConfig();
        cfg.displayName = "MyAssistant";
        cfg.provider = "anthropic";
        cfg.modelName = "claude-sonnet-4-5";
        cfg.apiKey = "sk-ant-secret";
        cfg.language = "hinglish";
        cfg.gatewayPort = 18789;
        cfg.extraEnvVars = "BRAVE_API_KEY=brave123\nINVALID KEY=bad\n# comment\nCUSTOM_FLAG=yes";

        String exports = PersonalAssistantManager.buildEnvExportPrefix(cfg, 45678, "tok_abc");
        assertTrue(exports.contains("ANTHROPIC_API_KEY='sk-ant-secret'"));
        assertTrue(exports.contains("XYZIDE_ASSISTANT_NAME='MyAssistant'"));
        assertTrue(exports.contains("XYZIDE_ASSIST_URL='http://127.0.0.1:45678'"));
        assertTrue(exports.contains("XYZIDE_ASSIST_TOKEN='tok_abc'"));
        assertTrue(exports.contains("XYZIDE_DUAL_MACHINE=1"));
        assertTrue(exports.contains("XYZIDE_MACHINE_MOBILE='android'"));
        assertTrue(exports.contains("XYZIDE_MACHINE_LINUX='proot-linux'"));
        assertTrue(exports.contains("export BRAVE_API_KEY='brave123'"));
        assertTrue(exports.contains("export CUSTOM_FLAG='yes'"));
        assertFalse(exports.contains("INVALID KEY"));
    }

    @Test
    public void permissionPresetsSetExpectedScopeModesAndSerializeCleanly() {
        Map<AssistantPermissionManager.CapabilityScope, AssistantPermissionManager.AccessMode> safe =
                AssistantPermissionManager.defaultsForPreset(AssistantPermissionManager.AccessPreset.SAFE);
        assertEquals(AssistantPermissionManager.AccessMode.DENY, safe.get(AssistantPermissionManager.CapabilityScope.SHELL));
        assertEquals(AssistantPermissionManager.AccessMode.DENY, safe.get(AssistantPermissionManager.CapabilityScope.FILES));
        assertEquals(AssistantPermissionManager.AccessMode.ALLOW, safe.get(AssistantPermissionManager.CapabilityScope.MEMORY));

        Map<AssistantPermissionManager.CapabilityScope, AssistantPermissionManager.AccessMode> power =
                AssistantPermissionManager.defaultsForPreset(AssistantPermissionManager.AccessPreset.POWER_USER);
        for (AssistantPermissionManager.CapabilityScope s : AssistantPermissionManager.CapabilityScope.values()) {
            assertEquals(AssistantPermissionManager.AccessMode.ALLOW, power.get(s));
        }

        String policyJson = AssistantPermissionManager.formatPolicyJson("safe", safe);
        Map<String, Object> parsed = OpenCodeLink.MiniJson.asMap(OpenCodeLink.MiniJson.parse(policyJson));
        assertNotNull(parsed);
        assertEquals("safe", OpenCodeLink.MiniJson.str(parsed, "profile"));
        Map<String, Object> scopes = OpenCodeLink.MiniJson.asMap(parsed.get("scopes"));
        assertNotNull(scopes);
        assertEquals("deny", OpenCodeLink.MiniJson.str(scopes, "shell"));
        assertEquals("allow", OpenCodeLink.MiniJson.str(scopes, "memory"));
    }

    @Test
    public void assistCliAndInstructionsExposeBridgeCommandsAndBoundaries() {
        PersonalAssistantManager.AssistantConfig cfg = new PersonalAssistantManager.AssistantConfig();
        cfg.displayName = "MyAssistant";
        cfg.systemPrompt = "Always confirm before deleting downloads.";
        Map<AssistantPermissionManager.CapabilityScope, AssistantPermissionManager.AccessMode> modes =
                AssistantPermissionManager.defaultsForPreset(AssistantPermissionManager.AccessPreset.BALANCED);

        String md = PersonalAssistantManager.buildSystemInstructionsMarkdown(cfg, modes);
        assertTrue(md.contains("Personal AI Assistant: MyAssistant"));
        assertTrue(md.contains("Always confirm before deleting downloads."));
        assertTrue(md.contains("Two-Machine Setup & Smart Task Splitting"));
        assertTrue(md.contains("xyzide-assist bg run"));
        assertTrue(md.contains("xyzide-assist notify"));
        assertTrue(md.contains("xyzide-agent install"));

        String script = PersonalAssistantManager.buildAssistCliScript();
        assertTrue(script.contains("X-XYZIDE-Token"));
        assertTrue(script.contains("nohup bash"));
        assertTrue(script.contains("urllib.request"));
        for (String sub : Arrays.asList("engines)", "register-engine|install-engine)", "config)", "permissions)", "device)", "apps)", "scroll)", "bg)", "notify)", "api)", "clipboard)", "open)", "launch-app)", "call)", "screen)", "tap)", "type)", "nav)", "alarm)", "memory)")) {
            assertTrue("Missing subcommand " + sub, script.contains(sub));
        }
    }

    @Test
    public void startupOsPermissionsIncludeAccessibilityAndAllCapabilities() {
        assertTrue(AssistantPermissionManager.OsPermission.ALL_FILES.required);
        assertTrue(AssistantPermissionManager.OsPermission.NOTIFICATIONS.required);
        assertFalse(AssistantPermissionManager.OsPermission.ACCESSIBILITY.required);
        assertFalse(AssistantPermissionManager.OsPermission.BATTERY_UNRESTRICTED.required);
        assertFalse(AssistantPermissionManager.OsPermission.INSTALL_PACKAGES.required);
        assertFalse(AssistantPermissionManager.OsPermission.OVERLAY.required);
        assertFalse(AssistantPermissionManager.OsPermission.USAGE_ACCESS.required);
        assertFalse(AssistantPermissionManager.OsPermission.CAMERA.required);
        assertEquals(8, AssistantPermissionManager.OsPermission.values().length);
        assertEquals(9, AssistantPermissionManager.CapabilityScope.values().length);
    }

    @Test
    public void embeddedTermuxApiActionsUseScopedBridgePermissions() {
        assertEquals(AssistantPermissionManager.CapabilityScope.INTENTS,
                TermuxApiCompat.scopeFor("battery-status"));
        assertEquals(AssistantPermissionManager.CapabilityScope.INTENTS,
                TermuxApiCompat.scopeFor("torch"));
        assertEquals(AssistantPermissionManager.CapabilityScope.NOTIFICATIONS,
                TermuxApiCompat.scopeFor("vibrate"));
        assertEquals(null, TermuxApiCompat.scopeFor("camera-record"));
    }

    @Test
    public void installProgressEstimatorAdvancesMonotonically() {
        int p0 = PersonalAssistantManager.estimateInstallProgress("apt-get update && installing deps", 5);
        assertTrue(p0 >= 14 && p0 < 95);
        int p1 = PersonalAssistantManager.estimateInstallProgress("Downloading package... 48%", p0);
        assertEquals(48, p1);
        int p2 = PersonalAssistantManager.estimateInstallProgress("Random line without percent", p1);
        assertTrue(p2 >= p1 && p2 <= 95);
        int p3 = PersonalAssistantManager.estimateInstallProgress("Done chmod +x", p2);
        assertTrue(p3 >= 94 && p3 <= 95);
    }

    @Test
    public void bridgeJsonBodyParserHandlesEmptyGetRequestsSafely() {
        assertEquals(null, AssistantBridgeServer.parseJsonBodySafe(""));
        assertEquals(null, AssistantBridgeServer.parseJsonBodySafe("   "));
        assertEquals(null, AssistantBridgeServer.parseJsonBodySafe(null));
        assertEquals(null, AssistantBridgeServer.parseJsonBodySafe("{bad-json"));
        Map<String, Object> valid = AssistantBridgeServer.parseJsonBodySafe("{\"text\":\"hello\"}");
        assertNotNull(valid);
        assertEquals("hello", OpenCodeLink.MiniJson.str(valid, "text"));
    }
}
