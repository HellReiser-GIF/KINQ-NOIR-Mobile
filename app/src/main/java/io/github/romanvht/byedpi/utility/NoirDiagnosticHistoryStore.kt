package io.github.romanvht.byedpi.utility

import android.content.Context
import io.github.romanvht.byedpi.data.*

/** At most five completed full checks per service/slot, plus the existing latest/full/successful records. */
class NoirDiagnosticHistoryStore(context: Context) {
    private val prefs = context.getSharedPreferences("noir_diagnostic_history_v1", Context.MODE_PRIVATE)

    private fun key(service: NoirService, slot: NoirDiagnosticSlot, kind: String) =
        "${service.name}_${slot.name}_$kind"

    private fun read(key: String) = runCatching { prefs.getString(key, null) }.getOrNull()

    fun get(service: NoirService, slot: NoirDiagnosticSlot, success: Boolean = false): NoirDiagnosticSnapshot? =
        NoirDiagnosticHistory.decode(read(key(service, slot, if (success) "successful" else "latest")))?.takeIf {
            it.service == service && it.slot == slot && (!success || (!it.retried && it.successfulTransport))
        }

    fun full(service: NoirService, slot: NoirDiagnosticSlot): NoirDiagnosticSnapshot? =
        NoirDiagnosticHistory.decode(read(key(service, slot, "full")))?.takeIf {
            it.service == service && it.slot == slot && !it.retried
        }

    fun timeline(service: NoirService, slot: NoirDiagnosticSlot): List<NoirDiagnosticSnapshot> =
        NoirDiagnosticTimeline.decode(read(key(service, slot, "timeline")), service, slot)
            .ifEmpty { listOfNotNull(full(service, slot)) }

    fun save(snapshot: NoirDiagnosticSnapshot) {
        val encoded = NoirDiagnosticHistory.encode(snapshot)
        prefs.edit().apply {
            putString(key(snapshot.service, snapshot.slot, "latest"), encoded)
            if (!snapshot.retried) {
                val timeline = NoirDiagnosticTimeline.append(timeline(snapshot.service, snapshot.slot), snapshot)
                putString(key(snapshot.service, snapshot.slot, "timeline"), NoirDiagnosticTimeline.encode(timeline))
                putString(key(snapshot.service, snapshot.slot, "full"), encoded)
                if (snapshot.successfulTransport) putString(key(snapshot.service, snapshot.slot, "successful"), encoded)
            }
        }.apply()
    }

    fun latest(): List<NoirDiagnosticSnapshot> =
        NoirService.values().flatMap { service -> NoirDiagnosticSlot.values().mapNotNull { get(service, it) } }

    fun clear() { prefs.edit().clear().apply() }
}
