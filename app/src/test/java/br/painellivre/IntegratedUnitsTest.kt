package br.painellivre

import br.painellivre.car.Autoservice
import br.painellivre.car.TelemetryCatalog
import br.painellivre.car.TelemetrySnapshot
import br.painellivre.car.TelemetryText
import br.painellivre.cluster.ClusterCue
import br.painellivre.nav.CentralGuide
import br.painellivre.nav.Maneuver
import br.painellivre.nav.NavParser
import br.painellivre.nav.NavRepository
import br.painellivre.nav.NavState
import br.painellivre.nav.native.GuideCue
import br.painellivre.units.Units
import org.junit.Assert.assertEquals
import org.junit.Test

class IntegratedUnitsTest {
    private val imperial = Units.Choice(distance = Units.Distance.MI, shortDistance = Units.ShortDistance.FT)

    @Test fun bannerConverteProximasManobrasEmPesEMilhas() {
        val cues = listOf(
            GuideCue(Maneuver.LEFT, null, 300, "Vire à esquerda", "Rua de Teste"),
            GuideCue(Maneuver.RIGHT, null, 10400, "Vire à direita", ""),
        )
        val short = Units.navDistance(300, null, imperial)
        assertEquals("$short Rua de Teste  ·  6,5 mi Vire à direita", CentralGuide.nextLine(cues, imperial))
    }

    @Test fun cartaoDoPainelConverteDistanciaEPreservaFonte() {
        val nav = checkNotNull(NavParser.parse("300 m", "Vire à direita na Rua de Teste", null, null))
            .copy(remainingMeters = 10400, remainingDistanceText = null)
        val card = ClusterCue.from(NavState(active = true, sourcePackage = NavRepository.PKG_WAZE, nav = nav), imperial)
        assertEquals(Units.navDistance(300, null, imperial), card.distance)
        assertEquals("6,5 mi", card.etaDistance)
        assertEquals(true, card.showEta)
        assertEquals("Waze · Vire à direita", ClusterCue.instructionLine(card))
    }

    @Test fun energiaDoPainelConverteAutonomiaEPreservaAlertas() {
        fun reading(key: String, word: Int): TelemetrySnapshot.Reading {
            val signal = TelemetryCatalog.byKey(key)
            return TelemetrySnapshot.reading(signal, signal.fid, Autoservice.Reply.Value(word))
        }
        val readings = mapOf("soc" to reading("soc", 63f.toRawBits()), "ev_range" to reading("ev_range", 71))
        val clean = TelemetrySnapshot(TelemetrySnapshot.Status.OK, readings = readings)
        assertEquals("63% · 71 km elétricos" to false, TelemetryText.cluster(clean))
        assertEquals("63% · 44 mi elétricos" to false, TelemetryText.cluster(clean, imperial))
        val door = clean.copy(readings = readings + ("door_fl" to reading("door_fl", 1)))
        assertEquals("Porta dianteira esquerda aberta" to true, TelemetryText.cluster(door, imperial))
    }
}
