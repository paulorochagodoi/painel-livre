package br.painellivre.car

import android.content.Context
import android.os.Build
import br.painellivre.adb.SelfAdb

/** Exceção de compatibilidade com a prévia 0.5.9, restrita aos oito sinais de climatização. */
internal object Climate059 {
    private val featureIds = mapOf(
        "ac_temp_driver" to 0x40400028, "ac_temp_pass" to 0x40400030,
        "ac_fan" to 0x4040001C, "ac_on" to 0x40400010, "ac_compressor" to 0x40400009,
        "ac_auto" to 0x40400012, "ac_recirc" to 0x40400014, "ac_defrost" to 0x40400016,
    )

    val keys: Set<String> get() = featureIds.keys

    fun supported() = Build.VERSION.SDK_INT == 29 && VehicleTelemetry.simulated == null

    internal fun readCommand(key: String): String? =
        featureIds[key]?.let { "service call autoservice 5 i32 1000 i32 $it" }

    suspend fun read(context: Context, key: String): TelemetrySnapshot.Reading? =
        sample(context, listOf(key))[key]

    suspend fun poll(context: Context): Map<String, TelemetrySnapshot.Reading> =
        sample(context, keys.toList())

    private suspend fun sample(context: Context, requested: List<String>): Map<String, TelemetrySnapshot.Reading> {
        if (!supported()) return emptyMap()
        val reads = requested.mapNotNull { key -> readCommand(key)?.let { key to it } }
        if (reads.isEmpty()) return emptyMap()
        val environment = SelfAdb.shell(context, Autoservice.ENVIRONMENT_COMMAND) as? SelfAdb.Result.Ok
            ?: return emptyMap()
        if (environment.exitCode != 0 || !Autoservice.Environment.parse(environment.output).descriptorOk) return emptyMap()
        val batch = reads.mapIndexed { index, (_, command) -> "echo @@CLIMA$index; $command" }
            .joinToString("; ")
        val response = SelfAdb.shell(context, batch) as? SelfAdb.Result.Ok ?: return emptyMap()
        if (response.exitCode != 0) return emptyMap()
        val replies = splitReplies(response.output)
        return reads.mapIndexedNotNull { index, (key, _) ->
            val reply = replies[index]?.let(Autoservice::parse) ?: return@mapIndexedNotNull null
            val reading = TelemetrySnapshot.reading(TelemetryCatalog.byKey(key), featureIds.getValue(key), reply)
            if (reading.value == null) null else key to reading
        }.toMap()
    }
    internal fun splitReplies(output: String): Map<Int, String> {
        val markers = Regex("(?m)^@@CLIMA([0-9]+)\\r?$").findAll(output).toList()
        return markers.mapIndexedNotNull { index, marker ->
            val number = marker.groupValues[1].toIntOrNull() ?: return@mapIndexedNotNull null
            val end = markers.getOrNull(index + 1)?.range?.first ?: output.length
            number to output.substring(marker.range.last + 1, end).trim()
        }.groupBy({ it.first }, { it.second }).mapNotNull { (number, replies) ->
            replies.singleOrNull()?.let { number to it }
        }.toMap()
    }
}
