package br.painellivre.car

import android.content.Context
import java.lang.reflect.InvocationTargetException

/** Amostra avulsa do SDK, somente no processo do app. */
object ClimateDiagnostic {
    private const val DEVICE_CLASS = "android.hardware.bydauto.ac.BYDAutoAcDevice"
    private const val UNAVAILABLE = "Indisponível"

    fun read(context: Context): String = sample {
        Class.forName(DEVICE_CLASS).getMethod("getInstance", Context::class.java)
            .invoke(null, context.applicationContext)
    }

    internal fun sample(openDevice: () -> Any?): String {
        var device: Any? = null
        val unavailable = try {
            device = openDevice()
            UNAVAILABLE
        } catch (error: Exception) {
            failure(error)
        } catch (_: LinkageError) {
            UNAVAILABLE
        }
        val ac = device
        return buildString {
            appendLine("Climatização · retornos brutos do SDK")
            for ((name, getter) in getters) {
                val result = if (ac == null) unavailable else readGetter(ac, getter)
                appendLine("$name ($getter): $result")
            }
            appendLine("Temperatura motorista (getTemprature): Indisponível · argumento não confirmado")
            appendLine("Temperatura passageiro (getTemprature): Indisponível · argumento não confirmado")
            append("Desembaçador dianteiro (getAcDefrostState): Indisponível · argumento não confirmado")
        }
    }

    private fun readGetter(device: Any, getter: String): String = try {
        val value = device.javaClass.getMethod(getter).invoke(device) as? Int
        if (value == null) UNAVAILABLE else "Leitura bruta: $value"
    } catch (error: Exception) {
        failure(error)
    } catch (_: LinkageError) {
        UNAVAILABLE
    }

    private fun failure(error: Exception): String {
        val cause = (error as? InvocationTargetException)?.targetException ?: error
        return if (cause is SecurityException) "Permissão recusada" else UNAVAILABLE
    }

    private val getters = listOf(
        "Liga/desliga" to "getAcStartState",
        "Ventilador" to "getAcWindLevel",
        "AUTO" to "getAcControlMode",
        "Recirculação" to "getAcCycleMode",
        "A/C" to "getAcCompressorMode",
    )
}
