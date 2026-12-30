package io.github.romanvht.byedpi

import io.github.romanvht.byedpi.data.NoirDashboard
import io.github.romanvht.byedpi.data.NoirDashboardMode
import io.github.romanvht.byedpi.data.NoirDashboardSection
import org.junit.Assert.*
import org.junit.Test

class NoirDashboardTest {
    @Test fun missingInvalidOrFutureSchemaDefaultsToSimple() {
        for (invalid in listOf(null, "", "0|advanced|editor", "2|custom|test", "1|other|", "1|simple", "1|simple||", "1|custom|" + "x".repeat(256))) {
            assertEquals(NoirDashboard(), NoirDashboard.decode(invalid))
        }
    }

    @Test fun preferencesUseStableKnownIdsWithoutDuplicates() {
        val parsed = NoirDashboard.decode("1|custom|telegram,editor,unknown,editor,,catalog")
        assertEquals(NoirDashboardMode.CUSTOM, parsed.mode)
        assertEquals(setOf(NoirDashboardSection.EDITOR, NoirDashboardSection.TELEGRAM, NoirDashboardSection.CATALOG), parsed.custom)
        assertEquals("1|custom|editor,telegram,catalog", parsed.encode())
    }

    @Test fun exhaustiveRoundTripAndVisibilityAcrossAllModesDevicesAndErrors() {
        val sections = NoirDashboardSection.entries
        for (mask in 0 until (1 shl sections.size)) {
            val custom = sections.filterIndexed { index, _ -> mask and (1 shl index) != 0 }.toSet()
            for (mode in NoirDashboardMode.entries) {
                val state = NoirDashboard(mode, custom)
                assertEquals(state, NoirDashboard.decode(state.encode()))
                for (cmd in listOf(false, true)) for (tv in listOf(false, true)) for (critical in listOf(false, true)) {
                    for (section in sections) {
                        val available = when (section) {
                            NoirDashboardSection.TEST, NoirDashboardSection.DOMAINS -> cmd
                            NoirDashboardSection.DIAGNOSTICS -> tv
                            else -> true
                        }
                        val required = (!cmd && section == NoirDashboardSection.EDITOR) ||
                            (critical && section == NoirDashboardSection.SERVICE_DIAGNOSTICS)
                        val expected = available && (required || mode == NoirDashboardMode.ADVANCED ||
                            (mode == NoirDashboardMode.CUSTOM && section in custom))
                        assertEquals("$mode $custom $cmd $tv $critical $section", expected, state.show(section, cmd, tv, critical))
                    }
                    // Projecting an error/device state never rewrites the user's choices.
                    assertEquals(state, NoirDashboard.decode(state.encode()))
                }
            }
        }
    }

    @Test fun resetDoesNotInheritHiddenSelection() {
        val all = NoirDashboard(NoirDashboardMode.CUSTOM, NoirDashboardSection.entries.toSet())
        assertTrue(all.show(NoirDashboardSection.CATALOG, true, true, false))
        val reset = NoirDashboard()
        assertFalse(reset.show(NoirDashboardSection.CATALOG, true, true, false))
        assertTrue(reset.show(NoirDashboardSection.SERVICE_DIAGNOSTICS, true, true, true))
        assertTrue(reset.show(NoirDashboardSection.EDITOR, false, false, false))
    }
}
