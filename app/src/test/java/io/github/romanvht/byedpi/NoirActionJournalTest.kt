package io.github.romanvht.byedpi

import io.github.romanvht.byedpi.data.NoirActionEvent
import io.github.romanvht.byedpi.data.NoirActionCategory
import io.github.romanvht.byedpi.data.NoirActionJournal
import org.junit.Assert.*
import org.junit.Test

class NoirActionJournalTest {
    @Test fun boundedNewestFirstRoundTripPreservesRepeatedEvents() {
        var events = emptyList<NoirActionEvent>()
        repeat(30) { events = NoirActionJournal.append(events, NoirActionEvent.UPDATE_CURRENT) }
        events = NoirActionJournal.append(events, NoirActionEvent.CHECK_FAILED)
        assertEquals(24, events.size)
        assertEquals(NoirActionEvent.CHECK_FAILED, events.first())
        assertTrue(events.drop(1).all { it == NoirActionEvent.UPDATE_CURRENT })
        assertEquals(events, NoirActionJournal.decode(NoirActionJournal.encode(events)))
        assertTrue(NoirActionJournal.encode(events).length <= NoirActionJournal.MAX_CHARS)
    }

    @Test fun mixedDiagnosticAndUpdateCodesRoundTripWithoutDetails() {
        var entries = NoirActionJournal.decode("UPDATE_CURRENT")!!
        for (event in listOf(NoirActionEvent.DIAGNOSTIC_COMPLETED,
            NoirActionEvent.DIAGNOSTIC_FAILED, NoirActionEvent.DIAGNOSTIC_CANCELLED))
            entries = NoirActionJournal.append(entries, event)
        val raw = "DIAGNOSTIC_CANCELLED\nDIAGNOSTIC_FAILED\nDIAGNOSTIC_COMPLETED\nUPDATE_CURRENT"
        assertEquals(raw, NoirActionJournal.encode(entries))
        assertEquals(entries, NoirActionJournal.decode(raw))
        assertNull(NoirActionJournal.decode("DIAGNOSTIC_COMPLETED private-target"))
        assertTrue(NoirActionJournal.encode(List(24) { NoirActionEvent.DIAGNOSTIC_COMPLETED }).length <= NoirActionJournal.MAX_CHARS)
    }

    @Test fun emptyOrAbsentIsEmpty() {
        assertEquals(emptyList<NoirActionEvent>(), NoirActionJournal.decode(null))
        assertEquals(emptyList<NoirActionEvent>(), NoirActionJournal.decode(""))
    }

    @Test fun rejectsUnknownRawValuesNumericOversizedAndNoncanonical() {
        for (raw in listOf("UPDATE_CURRENT\nhttps://private.invalid/secret","0","UPDATE_CURRENT\n",
            "A".repeat(NoirActionJournal.MAX_CHARS + 1), List(25) { "UPDATE_CURRENT" }.joinToString("\n"))) {
            assertNull(NoirActionJournal.decode(raw))
        }
    }
    @Test fun actionFiltersKeepOrderDuplicatesAndOriginalJournal() {
        val original = listOf(NoirActionEvent.UPDATE_CURRENT, NoirActionEvent.DIAGNOSTIC_COMPLETED,
            NoirActionEvent.CHECK_FAILED, NoirActionEvent.DIAGNOSTIC_COMPLETED)
        val copy = original.toList()
        assertEquals(listOf(NoirActionEvent.UPDATE_CURRENT, NoirActionEvent.CHECK_FAILED),
            NoirActionJournal.filter(original, NoirActionCategory.UPDATES))
        assertEquals(listOf(NoirActionEvent.DIAGNOSTIC_COMPLETED, NoirActionEvent.DIAGNOSTIC_COMPLETED),
            NoirActionJournal.filter(original, NoirActionCategory.DIAGNOSTICS))
        assertEquals(copy, NoirActionJournal.filter(original, NoirActionCategory.ALL))
        assertEquals(copy, original)
    }

    @Test fun allKnownCodesAreCategorizedOnceAndEmptyCategoriesStayEmpty() {
        val all = NoirActionEvent.entries.toList()
        val diagnostics = NoirActionJournal.filter(all, NoirActionCategory.DIAGNOSTICS)
        val updates = NoirActionJournal.filter(all, NoirActionCategory.UPDATES)
        assertEquals(3, diagnostics.size)
        assertEquals(all.toSet(), (diagnostics + updates).toSet())
        assertTrue(diagnostics.intersect(updates.toSet()).isEmpty())
        assertTrue(NoirActionJournal.filter(updates, NoirActionCategory.DIAGNOSTICS).isEmpty())
        assertTrue(NoirActionJournal.filter(emptyList(), NoirActionCategory.ALL).isEmpty())
    }
}
