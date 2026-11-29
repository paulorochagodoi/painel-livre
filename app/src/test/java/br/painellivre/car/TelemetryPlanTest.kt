package br.painellivre.car

import br.painellivre.car.Autoservice.Reply
import br.painellivre.car.TelemetryCatalog.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Endereços alternativos e overrides da issue #6/#16. Só leitura. */
class TelemetryPlanTest {

    private val NO_DATA = "Result: Parcel(00000000 ffffd8e5   '........')"
    private fun word(v: Int) = "Result: Parcel(00000000 %08x   '........')".format(v)

    @Test fun ambiguousBmsReadingIsExcludedFromThePolledSocPlan() {
        val soc = TelemetryCatalog.byKey("soc")
        for (protocol in Autoservice.Protocol.entries) {
            val plan = TelemetryPlan.probes(listOf(soc), protocol, mapOf("soc" to 0x44700028))
            assertEquals(soc.fidFor(protocol), plan.first().fid)
            assertTrue(plan.none { it.fid == 0x44700028 })
        }
        val overrides = TelemetryOverrides.parse("soc=1014:0x44700028:5, soc=1014:1148190760:7")
        assertFalse(overrides.containsKey("soc"))
        assertFalse(TelemetryOverrides.parse("probe_soc_bms=1014:0x44700028:5").isEmpty())
    }

    @Test fun bmsBoundaryStaysRawInDebugAndDoesNotReplaceValidOrMissingSoc() {
        val soc = TelemetryCatalog.byKey("soc")
        val bms = TelemetryCatalog.byKey("probe_soc_bms")
        val signals = listOf(soc, bms)
        val plan = TelemetryPlan.probes(signals, Autoservice.Protocol.CANFD, emptyMap())
        assertFalse(bms.poll)
        assertEquals(Kind.RAW, plan.single { it.fid == 0x44700028 }.kind)
        for (raw in listOf(100, 101)) {
            for (hasPrimary in listOf(false, true)) {
                val replies = plan.map {
                    Autoservice.parse(when {
                        it.key == bms.key -> word(raw)
                        it.primary && hasPrimary -> word(43f.toRawBits())
                        else -> NO_DATA
                    })
                }
                val readings = TelemetryPlan.assemble(signals, plan, replies)
                assertEquals(raw.toDouble(), readings.getValue(bms.key).value)
                val reading = readings.getValue(soc.key)
                assertEquals(if (hasPrimary) 43.0 else null, reading.value)
                assertEquals(soc.fid, reading.fid)
                assertFalse(reading.alternate)
            }
        }
    }

    @Test fun canSocRemainsAnAlternateWhenCanFdIsUnavailable() {
        val soc = TelemetryCatalog.byKey("soc")
        val plan = TelemetryPlan.probes(listOf(soc), Autoservice.Protocol.CANFD, emptyMap())
        val replies = plan.map { Autoservice.parse(if (it.primary) NO_DATA else word(43f.toRawBits())) }
        val reading = TelemetryPlan.assemble(listOf(soc), plan, replies).getValue(soc.key)
        assertEquals(43.0, reading.value!!, 0.0)
        assertEquals(soc.canFid, reading.fid)
        assertTrue(reading.alternate)
    }

    @Test fun primaryWinsWhenItHasAValue() {
        val soc = TelemetryCatalog.byKey("soc")
        val plan = TelemetryPlan.probes(listOf(soc), Autoservice.Protocol.CANFD, emptyMap())
        val replies = plan.map { Autoservice.parse(word(if (it.primary) 43f.toRawBits() else 16f.toRawBits())) }
        val reading = TelemetryPlan.assemble(listOf(soc), plan, replies).getValue(soc.key)
        assertEquals(43.0, reading.value!!, 0.0)
        assertFalse(reading.alternate)
    }

    @Test fun doorsHaveNoAlternateThatCouldFakeAnOpenDoor() {
        for (key in TelemetrySnapshot.OPENING_KEYS + listOf("lock", "charge_lid")) {
            val signal = TelemetryCatalog.byKey(key)
            assertTrue(key, signal.alternates.isEmpty())
            val plan = TelemetryPlan.probes(listOf(signal), Autoservice.Protocol.UNKNOWN, emptyMap())
            assertEquals(key, 1, plan.size)
        }
    }

    @Test fun overrideReplacesOnlyThePrimaryAndRejectsWrites() {
        val text = "soc=1014:0x4A505038:5, porta=1001:1:5, soc=1014:1:6, fuel_pct=1999:10:5, ev_range=1014:99:7"
        val parsed = TelemetryOverrides.parse(text)
        assertEquals(setOf("soc", "ev_range"), parsed.keys)
        assertEquals(5, parsed.getValue("soc").tx)
        assertEquals(0x4A505038, parsed.getValue("soc").fid)
        assertEquals(7, parsed.getValue("ev_range").tx)
        val soc = TelemetryCatalog.byKey("soc")
        val plan = TelemetryPlan.probes(listOf(soc), Autoservice.Protocol.UNKNOWN, emptyMap(), parsed)
        assertEquals(1, plan.size)
        assertEquals(5, plan.single().tx)
        assertTrue(Autoservice.isReadOnly(plan.single().command()))
        assertTrue(TelemetryOverrides.parse(null).isEmpty())
        assertTrue(TelemetryOverrides.parse("lixo").isEmpty())
    }

    @Test fun everyProbeInThePolledPlanIsARead() {
        val plan = TelemetryPlan.probes(TelemetryCatalog.POLLED, Autoservice.Protocol.UNKNOWN, emptyMap())
        assertTrue(plan.size > TelemetryCatalog.POLLED.size) // soc e autonomias ganham endereço extra
        for (probe in plan) {
            assertTrue(probe.key, probe.tx in setOf(5, 7))
            assertTrue(Autoservice.isReadOnly(probe.command()))
        }
        val batch = Autoservice.batch(plan.map { it.command() })
        assertFalse(batch.contains("autoservice 6 "))
    }
}
