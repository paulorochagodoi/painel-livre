package br.painellivre.car

import android.content.Context
import br.painellivre.BuildConfig
import br.painellivre.debug.DebugLog
import br.painellivre.util.AppLog
import br.painellivre.util.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Telemetria por getters nomeados do SDK BYD enquanto há telas interessadas na leitura. */
object VehicleTelemetry {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var watchers = 0

    private val _state = MutableStateFlow(TelemetrySnapshot(TelemetrySnapshot.Status.OFF))
    val state: StateFlow<TelemetrySnapshot> = _state.asStateFlow()

    /** Só em build debug: dados falsos para ver as telas no emulador (sem `autoservice`). */
    @Volatile var simulated: TelemetrySnapshot? = null
        set(v) {
            check(BuildConfig.DEBUG) { "Simulação disponível só em build debug" }
            field = v
            // Limpa imediatamente os dados falsos ao desligar, mesmo sem observadores.
            _state.value = v ?: TelemetrySnapshot(TelemetrySnapshot.Status.WAITING)
        }

    private var lastStatus: TelemetrySnapshot.Status? = null
    private var lastDigest: String? = null

    /** Estado atual enquanto quem coleta estiver ativo; liga e desliga o polling sozinho. */
    fun observe(ctx: Context): Flow<TelemetrySnapshot> = flow {
        acquire(ctx.applicationContext)
        try { emitAll(state) } finally { release() }
    }

    @Synchronized
    private fun acquire(app: Context) {
        watchers++
        if (job?.isActive != true) job = scope.launch { loop(app) }
    }

    @Synchronized
    private fun release() {
        watchers = (watchers - 1).coerceAtLeast(0)
        if (watchers == 0) { job?.cancel(); job = null }
    }

    private suspend fun loop(app: Context) {
        val prefs = Prefs(app)
        while (true) {
            if (!prefs.telemetryEnabled) {
                publish(TelemetrySnapshot(TelemetrySnapshot.Status.OFF))
                delay(2_000)
                continue
            }
            if (_state.value.status == TelemetrySnapshot.Status.OFF) _state.value = TelemetrySnapshot(TelemetrySnapshot.Status.WAITING)
            val snap = simulated?.takeIf { BuildConfig.DEBUG } ?: run {
                val sdk = sweep(app, TelemetryCatalog.POLLED)
                val climate = Climate059.poll(app)
                if (climate.isEmpty()) sdk else sdk.copy(status = TelemetrySnapshot.Status.OK,
                    message = "Dados do carro disponíveis", readings = sdk.readings + climate)
            }
            publish(snap)
            // SDK ausente ou inacessível não muda sozinho: tenta de novo bem devagar.
            val wait = when (snap.status) {
                TelemetrySnapshot.Status.ERROR -> 120_000L
                else -> prefs.telemetryIntervalSec * 1000L
            }
            delay(wait)
        }
    }

    private fun publish(s: TelemetrySnapshot) {
        _state.value = s
        // Só registra mudança de estado, para não inundar o log a cada varredura.
        if (s.status != lastStatus) {
            lastStatus = s.status
            if (s.status != TelemetrySnapshot.Status.OFF) AppLog.i("Telemetria: ${s.message}")
        }
        if (s.status == TelemetrySnapshot.Status.OK) {
            val digest = TelemetryText.digest(s)
            if (digest != lastDigest) {
                lastDigest = digest
                AppLog.i("Telemetria: $digest")
            }
        } else lastDigest = null
    }

    /** Sinais sem getter nomeado conhecido ficam indisponíveis sem consultar o veículo. */
    suspend fun sweep(ctx: Context, signals: List<TelemetryCatalog.Signal>): TelemetrySnapshot = withContext(Dispatchers.IO) {
        val supported = signals.filter { hasNamedGetter(it.key) }
        val data = if (supported.isEmpty()) null else VehicleData.read(ctx)
        sdkSnapshot(supported, data, System.currentTimeMillis())
    }

    suspend fun refresh(ctx: Context, signals: List<TelemetryCatalog.Signal>): TelemetrySnapshot {
        val fresh = sweep(ctx, signals)
        if (fresh.status == TelemetrySnapshot.Status.OK) {
            publish(fresh.copy(readings = state.value.readings + fresh.readings))
        }
        return fresh
    }

    internal fun publishClimateReadback(reading: TelemetrySnapshot.Reading) {
        _state.update { current ->
            current.copy(status = TelemetrySnapshot.Status.OK,
                readings = current.readings + (reading.signal.key to reading))
        }
    }

    /** Os mesmos getters do SDK, consultados uma vez pelo usuário do debug. */
    suspend fun debugReadAll(ctx: Context) {
        val data = withContext(Dispatchers.IO) { VehicleData.read(ctx) }
        data.diagnosticText().lineSequence().forEach { DebugLog.add("carro", it) }
    }

    /** Cenários do debug: combinado, padrão, carga, pneu, vidros/teto, tampa e aberturas individuais. */
    fun simulation(step: Int): TelemetrySnapshot {
        fun word(v: Int) = Autoservice.Reply.Value(v)
        fun float(f: Float) = Autoservice.Reply.Value(java.lang.Float.floatToIntBits(f))
        val open = step == 0
        val charging = step == 0 || step == 2
        val values = mapOf(
            "door_fl" to word(if (open) 1 else 0), "door_fr" to word(0), "door_rl" to word(0), "door_rr" to word(0),
            "hood" to word(0), "trunk" to word(if (open) 1 else 0), "lock" to word(if (open) 1 else 2),
            "charge_lid" to word(if (charging || step == 5) 1 else 0), "gun" to word(if (charging) 2 else 1), "bms" to word(if (charging) 1 else 2),
            "charge_kw" to float(6.6f), "charge_h" to word(1), "charge_min" to word(20),
            "soc" to float(63f), "ev_range" to word(71), "fuel_range" to word(612),
            "ac_temp_driver" to word(22), "ac_temp_pass" to word(23), "temp_out" to word(29), "ac_fan" to word(3),
            "seat_vent_driver" to word(3), "tyre_p_fl" to word(if (step == 3) 180 else 250), "tyre_p_fr" to word(251),
            "tyre_p_rl" to word(248), "tyre_p_rr" to word(249), "win_fl" to word(if (open || step == 4) 30 else 0), "win_fr" to word(0),
            "win_rl" to word(0), "win_rr" to word(0), "sunroof" to word(if (step == 4) 40 else 0),
            "sunshade" to word(0),
        )
        val adjusted = values.toMutableMap()
        if (step in 6..11) adjusted[TelemetrySnapshot.OPENING_KEYS[step-6]] = word(1)
        val readings = adjusted.mapValues { (k, r) -> TelemetryCatalog.byKey(k).let { TelemetrySnapshot.reading(it, it.fid, r) } }
        return TelemetrySnapshot(TelemetrySnapshot.Status.OK, "SIMULAÇÃO dos dados do carro", readings, System.currentTimeMillis())
    }

    internal fun hasNamedGetter(key: String): Boolean = key in SDK_TELEMETRY_KEYS

    private val SDK_TELEMETRY_KEYS = setOf("soc", "ev_range", "fuel_pct", "fuel_range")

    internal fun sdkSnapshot(
        signals: List<TelemetryCatalog.Signal>,
        data: VehicleData.Snapshot?,
        atMillis: Long,
    ): TelemetrySnapshot {
        val values = mapOf(
            "soc" to data?.batteryPercent,
            "ev_range" to data?.evRangeKm?.toDouble(),
            "fuel_pct" to data?.fuelPercent?.toDouble(),
            "fuel_range" to data?.fuelRangeKm?.toDouble(),
        )
        val readings = signals.mapNotNull { signal ->
            val value = values[signal.key] ?: return@mapNotNull null
            signal.key to TelemetrySnapshot.Reading(signal, signal.fid, reply = null, value = value)
        }.toMap()
        val status = if (readings.isEmpty()) TelemetrySnapshot.Status.ERROR else TelemetrySnapshot.Status.OK
        return TelemetrySnapshot(status, data?.error ?: status.label, readings, atMillis)
    }
}
