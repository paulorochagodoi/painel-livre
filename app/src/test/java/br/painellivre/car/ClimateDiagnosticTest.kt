package br.painellivre.car

import java.lang.reflect.InvocationTargetException
import org.junit.Assert.*
import org.junit.Test

class ClimateDiagnosticTest {
    class SyntheticClimate {
        var attempts = 0
        var physicalSends = 0
        var unapprovedReads = 0
        fun getAcStartState(): Int { attempts++; return 0 }
        fun getAcWindLevel(): Int { attempts++; return -10011 }
        fun getAcControlMode(): Int { attempts++; throw SecurityException("mensagem interna") }
        fun getAcCompressorMode(): Int { attempts++; return 85 }
        // Recirculação ausente para cobrir método não implementado no SDK.
        fun getTemprature(side: Int): Int { unapprovedReads++; return side }
        fun getAcDefrostState(zone: Int): Int { unapprovedReads++; return zone }
        fun setAcWindLevel(level: Int) { physicalSends += level + 1 }
    }

    @Test fun keepsRawValuesAndSkipsUnknownArgumentsAndWrites() {
        val fixture = SyntheticClimate()
        val text = ClimateDiagnostic.sample { fixture }
        assertTrue(text.contains("getAcStartState): Leitura bruta: 0"))
        assertTrue(text.contains("getAcWindLevel): Leitura bruta: -10011"))
        assertTrue(text.contains("getAcControlMode): Permissão recusada"))
        assertTrue(text.contains("getAcCycleMode): Indisponível"))
        assertTrue(text.contains("getAcCompressorMode): Leitura bruta: 85"))
        assertEquals(3, text.lineSequence().count { "argumento não confirmado" in it })
        assertFalse(text.contains("mensagem interna"))
        assertEquals(4, fixture.attempts)
        assertEquals(0, fixture.unapprovedReads)
        assertEquals(0, fixture.physicalSends)
    }

    @Test fun unavailableAndDeniedAcquisitionNeverInventData() {
        assertEquals(8, ClimateDiagnostic.sample { null }.lineSequence().count { "Indisponível" in it })
        val denied = ClimateDiagnostic.sample { throw InvocationTargetException(SecurityException()) }
        assertEquals(5, denied.lineSequence().count { "Permissão recusada" in it })
        assertFalse(denied.contains("Leitura bruta"))
    }
}
