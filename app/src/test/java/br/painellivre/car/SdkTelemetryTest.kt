package br.painellivre.car

import br.painellivre.cluster.PanelMenu
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class SdkTelemetryTest {
    @Test fun partialSdkDataNeverInventsMissingSignals() {
        val data = VehicleData.Snapshot(63.5, 71, null, 650, 1000, "permissão recusada")
        val result = VehicleTelemetry.sdkSnapshot(TelemetryCatalog.SIGNALS, data, 42)
        assertEquals(TelemetrySnapshot.Status.OK, result.status)
        assertEquals("permissão recusada", result.message)
        assertEquals(mapOf("soc" to 63.5, "ev_range" to 71.0, "fuel_range" to 650.0),
            result.readings.mapValues { it.value.value })
        assertNull(result.isOpen("door_fl"))
        assertNull(result.value("gear"))
        assertEquals(42L, result.atMillis)
    }

    @Test fun unsupportedAndMissingSdkDataStayUnavailable() {
        val gear = listOf(TelemetryCatalog.byKey("gear"))
        val data = VehicleData.Snapshot(58.0, 72, null, null, null)
        assertEquals(TelemetrySnapshot.Status.ERROR, VehicleTelemetry.sdkSnapshot(gear, data, 0).status)
        val missing = VehicleTelemetry.sdkSnapshot(TelemetryCatalog.POLLED, null, 0)
        assertEquals(TelemetrySnapshot.Status.ERROR, missing.status)
        assertTrue(missing.readings.isEmpty())
    }

    @Test fun productionTelemetryHasNoShellOrOverridePath() {
        val root = File("src/main/java/br/painellivre/car")
        val runtime = File(root, "VehicleTelemetry.kt").readText()
        listOf("SelfAdb", "TelemetryPlan", "TelemetryOverrides", "service call").forEach {
            assertFalse(runtime.contains(it))
        }
        assertFalse(File(root, "TelemetryPlan.kt").exists())
        assertFalse(File(root, "TelemetryOverrides.kt").exists())
        val preferences = File("src/main/res/xml/preferences.xml").readText()
        assertFalse(preferences.contains("telemetry_overrides"))
        assertEquals("service call autoservice 5 i32 1007 i32 1086337074", PanelMenu.ADB_READ_COMMAND)
    }
}
