package com.termux.app.preferences;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

/** Unit tests for the upcoming Dev Packages & Tools catalog. */
public class DevPackagesPreferenceTest {

    @Test
    public void upcomingToolsContainTenEntriesWithReaAndCraftAnything() {
        List<String> tools = Arrays.asList(DevPackagesPreference.UPCOMING_TOOLS);
        assertEquals(10, tools.size());
        assertTrue(tools.stream().anyMatch(t -> t.contains("REA")));
        assertTrue(tools.stream().anyMatch(t -> t.contains("Craft Anything")));
    }
}
