package br.painellivre.car

import br.painellivre.ui.aura.ClimateAdjustment
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class CarCommandsTest {
    private class Fake : CarCommands.Port {
        var enabled = true
        var allowed = true
        var environment = true
        var clock = 10000L
        var gear = CarCommands.Gear(1, true, true)
        var actual: Double? = 22.0
        var sends = mutableListOf<String>()
        var logs = mutableListOf<String>()
        var sent = true
        var withdrawOnEnvironment = false
        var reads = 0
        var readbackAvailable = true
        var withdrawAfterSend = false
        override fun canReadBack(key: String) = readbackAvailable
        override fun enabled() = enabled
        override fun allowed(key: String) = allowed
        override fun now() = clock
        override suspend fun gear() = gear
        override suspend fun environmentOk(): Boolean { if (withdrawOnEnvironment) enabled = false; return environment }
        override suspend fun sendOnce(command: String): Boolean {
            sends += command
            if (withdrawAfterSend) readbackAvailable = false
            return sent
        }
        override suspend fun read(key: String): Double? { reads++; return actual }
        override suspend fun media(key: String, value: Double) = "Android relido"
        override fun log(at: Long, key: String, value: Double, result: String) { logs += "$at $key $value $result" }
    }
    @Test fun disabledAndIndividualOffNeverSendAndLog() = runBlocking {
        val p = Fake(); val c = CarCommands(p)
        p.enabled = false
        assertTrue(c.execute("ac_temp_driver", 22.0).contains("desligados"))
        p.enabled = true; p.allowed = false
        assertTrue(c.execute("ac_temp_driver", 22.0).contains("Diagnóstico"))
        assertTrue(p.sends.isEmpty()); assertEquals(2, p.logs.size)
        assertTrue(p.logs.first().contains("10000 ac_temp_driver 22.0"))
    }
    @Test fun limitsRejectNanInfinityFractionsAndUnknown() = runBlocking {
        val p = Fake(); val c = CarCommands(p)
        for (v in listOf(15.5, 30.5, 22.5, Double.NaN, Double.POSITIVE_INFINITY)) c.execute("ac_temp_driver", v)
        for (v in listOf(-1.0, 8.0, 1.5)) c.execute("ac_fan", v)
        c.execute("arbitrary; reboot", 1.0)
        assertTrue(p.sends.isEmpty()); assertEquals(9, p.logs.size)
        val temp = CarCommands.CATALOG.first { it.key == "ac_temp_driver" }
        assertTrue(CarCommands.valid(temp, 16.0)); assertTrue(CarCommands.valid(temp, 30.0))
    }
    @Test fun sendsOnlyWhitelistedAddressReadsBackWithoutRateLimit() = runBlocking {
        // 0.5.7: sem limite de 1 envio/s — dois sends seguidos devem ir (confirm separado).
        val p = Fake(); val c = CarCommands(p)
        assertEquals("Confirmado pelo estado relido", c.execute("ac_temp_driver", 22.0))
        assertEquals(listOf("service call autoservice 6 i32 1000 i32 501219368 i32 22"), p.sends)
        assertEquals(2, p.reads)
        val sent = c.send("ac_temp_pass", 23.0) as CarCommands.Outcome.Sent
        p.actual = null
        assertTrue(c.confirm(sent.spec, "ac_temp_pass", 23.0).contains("Não confirmado"))
        assertEquals(2, p.sends.size)
        assertFalse(p.logs.any { it.contains("aguarde") })
    }
    @Test fun missingOrUnreliableStateBlocksEvenDirectSend() = runBlocking {
        val p = Fake()
        val commands = CarCommands(p)
        for (state in listOf(null, Double.NaN, Double.POSITIVE_INFINITY, 15.0, 22.5)) {
            p.actual = state
            val outcome = commands.send("ac_temp_driver", 22.0) as CarCommands.Outcome.Done
            assertTrue(outcome.message.contains("estado do controle indisponível"))
        }
        p.actual = 0.0 // AUTO só tem estado válido 1/2 no fio.
        assertTrue(commands.execute("ac_auto", 1.0).contains("estado do controle indisponível"))
        assertEquals(6, p.reads)
        assertTrue(p.sends.isEmpty())
    }

    @Test fun noAllowedReadbackBlocksDirectSendEvenWithKnownState() = runBlocking {
        val p = Fake()
        val commands = CarCommands(p)
        p.readbackAvailable = false
        assertTrue(commands.execute("ac_temp_driver", 22.0).contains("releitura indisponível"))
        p.readbackAvailable = true
        p.actual = 1.0
        assertTrue(commands.execute("ac_on", 1.0).contains("releitura indisponível"))
        assertEquals(0, p.reads)
        assertTrue(p.sends.isEmpty())
    }

    @Test fun oitoControlesDeClimaSemGetterPermitidoNaoEnviamNemReleem() = runBlocking {
        val keys = setOf("ac_temp_driver", "ac_temp_pass", "ac_fan", "ac_on",
            "ac_compressor", "ac_auto", "ac_recirc", "ac_defrost")
        val specs = CarCommands.CATALOG.filter { it.key in keys }
        assertEquals(keys, specs.map { it.key }.toSet())
        for (spec in specs) {
            val port = Fake().apply {
                readbackAvailable = CarCommandRuntime.canReadBack(spec.key)
            }
            val result = CarCommands(port).send(spec.key, spec.min) as CarCommands.Outcome.Done
            assertTrue(spec.key, result.message.contains("releitura indisponível"))
            assertEquals(spec.key, 0, port.reads)
            assertTrue(spec.key, port.sends.isEmpty())
        }
    }

    @Test fun compatibilityEnablesEightClimateCommandsWithoutOpeningOtherControls() = runBlocking {
        val p = Fake().apply {
            actual = null
            readbackAvailable = false
        }
        val commands = CarCommands(p, climate059 = true)
        val climate = CarCommands.CATALOG.filter { it.key in Climate059.keys }
        assertEquals(8, climate.size)
        for (spec in climate) {
            val initialValue = ClimateAdjustment().target(spec.key, null, spec.min) {
                if (spec.max == 1.0) CarCommands.toggleValue(it == 1.0)
                else CarCommands.stepValue(spec, it, up = true)
            } ?: error("Primeiro toque sem alvo para ${spec.key}")
            assertTrue(spec.key, commands.send(spec.key, initialValue) is CarCommands.Outcome.Sent)
            assertTrue(p.sends.last().endsWith("i32 ${CarCommands.toWire(spec, initialValue)}"))
        }
        assertEquals(8, p.sends.size)
        assertEquals(0, p.reads)
        p.sends.clear()
        assertTrue(commands.send("seat_heat_driver", 1.0) is CarCommands.Outcome.Done)
        p.gear = CarCommands.Gear(null, false, false)
        assertTrue((commands.send("trunk", 1.0) as CarCommands.Outcome.Done).message.contains("P não confirmado"))
        p.environment = false
        assertTrue((commands.send("ac_fan", 1.0) as CarCommands.Outcome.Done).message.contains("interface ou firmware"))
        assertTrue(p.sends.isEmpty())
    }

    @Test fun climateAfterRejectionOrInconclusiveSendUsesOnlyReadback() = runBlocking {
        val key = "ac_fan"
        val up: (Double) -> Double = { CarCommands.fanStep(it.toInt(), up = true) }
        for (rejected in listOf(true, false)) {
            val port = Fake().apply { environment = !rejected; sent = false }
            val commands = CarCommands(port, climate059 = true)
            val adjustment = ClimateAdjustment()
            val target = adjustment.target(key, null, 0.0, up) ?: error("Primeiro toque sem alvo")
            val outcome = commands.send(key, target) as CarCommands.Outcome.Done
            assertTrue(outcome.message.contains(if (rejected) "Rejeitado" else "inconclusiva"))
            assertNull(adjustment.target(key, null, 0.0, up))
            assertEquals(4.0, adjustment.target(key, 3.0, 0.0, up))
        }
    }

    @Test fun divergentReadbackIsTheNextBaseEvenWhenTheRequestWasDifferent() = runBlocking {
        val key = "ac_fan"
        val up: (Double) -> Double = { CarCommands.fanStep(it.toInt(), up = true) }
        val port = Fake()
        val commands = CarCommands(port, climate059 = true)
        val adjustment = ClimateAdjustment()
        val target = adjustment.target(key, 3.0, 0.0, up) ?: error("Sem alvo")
        val outcome = commands.send(key, target) as CarCommands.Outcome.Sent
        port.actual = 1.0
        assertTrue(commands.confirm(outcome.spec, key, target).contains("Não confirmado"))
        assertEquals(2.0, adjustment.target(key, CarCommands.observedState(outcome.spec, port.actual), 0.0, up))
        port.actual = null
        assertTrue(commands.confirm(outcome.spec, key, target).contains("sem dado"))
        assertNull(adjustment.target(key, null, 0.0, up))
    }

    @Test fun replacedRequestCannotLeaveAnInferredValueForItsControl() {
        val adjustment = ClimateAdjustment()
        val key = "ac_auto"
        val toggle: (Double) -> Double = { CarCommands.toggleValue(it == 1.0) }
        adjustment.discard(key)
        val restored = ClimateAdjustment(adjustment.requestedKeys())
        assertNull(restored.target(key, null, 0.0, toggle))
        assertEquals(0.0, restored.target(key, 1.0, 0.0, toggle))
        assertEquals(1.0, restored.target("ac_on", null, 0.0, toggle))
    }

    @Test fun nextAdjustmentReadsOnDemandEvenAfterOffClearsTheSnapshot() = runBlocking {
        val key = "ac_fan"
        val port = Fake().apply { actual = 2.0 }
        val adjustment = ClimateAdjustment()
        val up: (Double) -> Double = { CarCommands.fanStep(it.toInt(), up = true) }
        val off = TelemetrySnapshot(TelemetrySnapshot.Status.OFF)
        assertNull(off.value(key))
        assertEquals(3.0, adjustment.readTarget(key, 0.0, up) { port.read(key) })
        port.actual = 3.0
        assertNull(off.value(key))
        assertEquals(4.0, adjustment.readTarget(key, 0.0, up) { port.read(key) })
        assertEquals(2, port.reads)
    }

    @Test fun quickSecondAdjustmentWaitsForTheFirstReadback() = runBlocking {
        val key = "ac_fan"
        val port = Fake().apply { actual = 2.0 }
        val commands = CarCommands(port, climate059 = true)
        val adjustment = ClimateAdjustment()
        val up: (Double) -> Double = { CarCommands.fanStep(it.toInt(), up = true) }
        suspend fun sendNext(): Pair<Double, CarCommands.Outcome.Sent> {
            val target = adjustment.readTarget(key, 0.0, up) { port.read(key) } ?: error("Sem leitura")
            return target to (commands.send(key, target) as CarCommands.Outcome.Sent)
        }

        val (firstValue, firstSent) = sendNext()
        val readback = CompletableDeferred<String>()
        val queued = async(start = CoroutineStart.UNDISPATCHED) {
            CarCommandRuntime.confirmationFeedback(key, readback)
            sendNext().first
        }
        assertFalse(queued.isCompleted)
        assertEquals(1, port.sends.size)

        port.actual = firstValue
        readback.complete(commands.confirm(firstSent.spec, key, firstValue))
        assertEquals(3.0, firstValue, 0.0)
        assertEquals(4.0, queued.await(), 0.0)
        assertEquals(listOf("3", "4"), port.sends.map { it.substringAfterLast(' ') })
    }

    @Test fun compatibilityReadListContainsOnlyOriginalEightClimateSignals() {
        for (key in Climate059.keys) {
            val signal = TelemetryCatalog.byKey(key)
            assertEquals(Autoservice.command(signal.tx, signal.dev, signal.fid), Climate059.readCommand(key))
        }
        for (key in listOf("gear", "trunk", "seat_heat_driver", "soc", "ac_mode", "ac_fan; echo")) {
            assertNull(Climate059.readCommand(key))
        }
    }

    @Test fun climateRepliesStayAtTheirIndexWhenAnEntryIsMissingOrDuplicated() {
        val output = "ignorado\r\n@@CLIMA0\r\nResult: Parcel(00000000 00000003)\r\n" +
            "@@CLIMA2\r\nResult: Parcel(00000000 00000001)\r\n" +
            "@@CLIMA2\r\nResult: Parcel(00000000 00000000)\r\n" +
            "@@CLIMA3\r\nResult: Parcel(00000000 00000002)\r\n"
        val parts = Climate059.splitReplies(output)
        assertEquals(setOf(0, 3), parts.keys)
        assertEquals(Autoservice.Reply.Value(3), Autoservice.parse(parts[0]))
        assertEquals(Autoservice.Reply.Value(2), Autoservice.parse(parts[3]))
    }

    @Test fun noPhysicalCommandHasAReadbackInTheCurrentSdk() {
        val specs = CarCommands.CATALOG.filter { it.confirmed && !it.key.startsWith("media_") }
        assertTrue(specs.isNotEmpty())
        assertTrue(specs.none { CarCommandRuntime.canReadBack(it.key) })
    }

    @Test fun rejectsUnknownEnvironmentAndHypotheses() = runBlocking {
        val p = Fake(); val c = CarCommands(p)
        p.environment = false; c.execute("ac_temp_driver", 22.0)
        p.environment = true; c.execute("win_fl", 10.0) // vidros: ainda sem escrita confirmada
        assertTrue(p.sends.isEmpty())
    }
    @Test fun movementNeedsFreshRealParkThenTrunkOpens() = runBlocking {
        val p = Fake(); val c = CarCommands(p)
        for (g in listOf(CarCommands.Gear(null,true,true), CarCommands.Gear(2,true,true),
            CarCommands.Gear(3,true,true), CarCommands.Gear(4,true,true),
            CarCommands.Gear(1,false,true), CarCommands.Gear(1,true,false))) {
            p.gear = g
            assertFalse(CarCommands.parked(g))
            assertTrue(c.execute("trunk", 1.0).contains("P não confirmado"))
        }
        assertTrue(p.sends.isEmpty())
        p.gear = CarCommands.Gear(1,true,true); p.actual = 1.0
        assertTrue(CarCommands.parked(p.gear))
        assertEquals("Confirmado pelo estado relido", c.execute("trunk", 1.0))
        assertEquals(listOf("service call autoservice 6 i32 1001 i32 1125122080 i32 1"), p.sends)
    }
    @Test fun ambiguousSendIsNotRetriedAndSkipsConfirm() = runBlocking {
        // 0.5.7: se o send falhou, não há confirm/readback — não inventar segundo envio.
        val p = Fake(); p.sent = false
        val msg = CarCommands(p).execute("ac_temp_driver",22.0)
        assertEquals(1,p.sends.size); assertEquals(1,p.reads)
        assertTrue(msg.contains("inconclusiva"))
    }
    @Test fun autoEncodingSendsWireValueAndDecodesReadbackBeforeConfirming() = runBlocking {
        // Bug visto no carro em 29/10: o readback é o valor cru do fio (1=desliga, 2=liga para AUTO);
        // decodificar antes de comparar ao alvo lógico, senão nunca confirma.
        val p = Fake(); p.actual = 2.0
        assertEquals("Confirmado pelo estado relido", CarCommands(p).execute("ac_auto",1.0))
        assertTrue(p.sends.single().endsWith("501219352 i32 2"))
        val p2 = Fake(); p2.actual = 1.0
        assertTrue(CarCommands(p2).execute("ac_auto",1.0).startsWith("Não confirmado"))
    }
    @Test fun recircReadbackNowConfirmsLikeSeenOnTheCar() = runBlocking {
        val p = Fake(); p.actual = 1.0
        assertEquals("Confirmado pelo estado relido", CarCommands(p).execute("ac_recirc",1.0))
        p.clock += 1000; p.actual = 0.0
        assertEquals("Confirmado pelo estado relido", CarCommands(p).execute("ac_recirc",0.0))
    }
    @Test fun toWireAndFromWireAreInversesAndIdentityWithoutOnWire() {
        val auto = CarCommands.CATALOG.first { it.key == "ac_auto" }
        assertEquals(1, CarCommands.toWire(auto, 0.0)); assertEquals(2, CarCommands.toWire(auto, 1.0))
        assertEquals(0.0, CarCommands.fromWire(auto, 1.0), 0.0); assertEquals(1.0, CarCommands.fromWire(auto, 2.0), 0.0)
        val recirc = CarCommands.CATALOG.first { it.key == "ac_recirc" }
        assertEquals(1, CarCommands.toWire(recirc, 1.0)); assertEquals(1.0, CarCommands.fromWire(recirc, 1.0), 0.0)
    }
    @Test fun withdrawnPermissionWhileReadingEnvironmentBlocksSend() = runBlocking {
        val p = Fake(); p.withdrawOnEnvironment = true
        assertTrue(CarCommands(p).execute("ac_temp_driver",22.0).contains("retirada"))
        assertTrue(p.sends.isEmpty())
    }
    @Test fun mediaAlsoNeedsBothSwitchesAndBounds() = runBlocking {
        val p = Fake(); val c = CarCommands(p)
        p.enabled = false
        assertTrue(c.execute("media_play",1.0).contains("desligados"))
        p.enabled = true; p.allowed = false
        assertTrue(c.execute("media_play",1.0).contains("Diagnóstico"))
        p.allowed = true
        assertTrue(c.execute("media_volume",2.0).contains("limites"))
        p.readbackAvailable = false
        p.actual = null
        p.gear = CarCommands.Gear(null, false, false)
        assertEquals("Android relido",c.execute("media_play",1.0))
        assertTrue(p.sends.isEmpty())
        assertEquals(0, p.reads)
    }
    @Test fun toqueDiretoPassaPeloRuntimeSemConfirmacaoExtra() {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
        val ui = File(root, "br/painellivre/ui/LauncherActivity.kt").readText()
        assertFalse(ui.contains("Enviar ao carro?"))
        assertTrue(ui.contains("CarCommandRuntime.execute"))
        val runtime = File(root, "br/painellivre/car/CarCommandRuntime.kt").readText()
        assertTrue(runtime.contains("commands.send(key, value)"))
        assertTrue(runtime.contains("commands.confirm("))
        assertTrue(runtime.contains("AppLog.i(\"Comando"))
    }
    @Test fun toggleAndFanStepArePureAndClamped() {
        assertEquals(1.0, CarCommands.toggleValue(false), 0.0)
        assertEquals(0.0, CarCommands.toggleValue(true), 0.0)
        assertEquals(1.0, CarCommands.fanStep(0, up = true), 0.0)
        assertEquals(3.0, CarCommands.fanStep(4, up = false), 0.0)
        assertEquals(7.0, CarCommands.fanStep(7, up = true), 0.0) // não passa do máximo
        assertEquals(0.0, CarCommands.fanStep(0, up = false), 0.0) // não passa do mínimo
    }
    @Test fun stepValueUsaOsLimitesEOPassoDoProprioSpec() {
        // Achado extra do teste no carro de 29/10: temperatura e bancos também viram toque direto.
        val temp = CarCommands.CATALOG.first { it.key == "ac_temp_driver" }
        assertEquals(23.0, CarCommands.stepValue(temp, 22.0, up = true), 0.0)
        assertEquals(21.0, CarCommands.stepValue(temp, 22.0, up = false), 0.0)
        assertEquals(30.0, CarCommands.stepValue(temp, 30.0, up = true), 0.0) // não passa do máximo
        assertEquals(16.0, CarCommands.stepValue(temp, 16.0, up = false), 0.0) // não passa do mínimo
        val seat = CarCommands.CATALOG.first { it.key == "seat_heat_driver" }
        assertEquals(1.0, CarCommands.stepValue(seat, 0.0, up = true), 0.0)
        assertEquals(2.0, CarCommands.stepValue(seat, 2.0, up = true), 0.0) // max=2 níveis no carro
    }
    @Test fun modosDeArEVentilacaoViramToqueUnicoSemDialogoDeEscolha() {
        // issue #20: AUTO/A-C/recirculação/desembaçador/energia viram toggle; ventilação vira +/-.
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
        val ui = File(root, "br/painellivre/ui/LauncherActivity.kt").readText()
        assertTrue(ui.contains("mapOf(R.id.modeAuto to \"ac_auto\", R.id.modeAc to \"ac_compressor\", R.id.modeRecirc to \"ac_recirc\", R.id.modeDefrost to \"ac_defrost\")"))
        assertTrue(ui.contains("bind(clim.findViewById(id), key) { toggleClimate(key) } }"))
        assertTrue(ui.contains("R.id.fanDown), \"ac_fan\") { stepFan(up = false) }"))
        assertTrue(ui.contains("R.id.fanUp), \"ac_fan\") { stepFan(up = true) }"))
        assertTrue(ui.contains("R.id.popClimateState), \"ac_on\") { toggleClimate(\"ac_on\") }"))
    }
    @Test fun temperaturaEBancosTambemViramToqueDiretoSemListaNemDialogo() {
        // Achado extra do teste no carro de 29/10: a lista 16..30° e o diálogo dos bancos ainda abriam.
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
        val ui = File(root, "br/painellivre/ui/LauncherActivity.kt").readText()
        assertTrue(ui.contains("bind(card.findViewById(R.id.tempDown), key) { stepTemp(key, up = false) }"))
        assertTrue(ui.contains("bind(card.findViewById(R.id.tempUp), key) { stepTemp(key, up = true) }"))
        assertTrue(ui.contains("bind(seat.findViewById(R.id.seatHeat), \"seat_heat_\$side\") { toggleSeat(\"seat_heat_\$side\") }"))
        assertTrue(ui.contains("bind(seat.findViewById(R.id.seatVent), \"seat_vent_\$side\") { toggleSeat(\"seat_vent_\$side\") }"))
        assertTrue(ui.contains("if (available) v.setOnClickListener { toggleTrunk() }"))
        // Os atalhos do dock de temperatura só mostram leitura; tocar abre a Climatização (sem lista),
        // por cima da tela atual e com a seta no próprio botão (0.5.9).
        assertTrue(ui.contains("click(R.id.dockTempDriver) { togglePopover(PopoverState.Id.CLIMATE, CentralScreen.Anchor.DOCK_TEMP_DRIVER) }"))
        assertTrue(ui.contains("click(R.id.dockTempPassenger) { togglePopover(PopoverState.Id.CLIMATE, CentralScreen.Anchor.DOCK_TEMP_PASSENGER) }"))
    }
    @Test fun nenhumDialogoOuListaDeEscolhaSobrouParaComandosDoCarro() {
        // Extra 3 do teste no carro de 29/10: varredura total. Os únicos AlertDialog que sobram no
        // arquivo são de navegação/diagnóstico (route_end_question, setup_title), não de comando.
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
        val ui = File(root, "br/painellivre/ui/LauncherActivity.kt").readText()
        assertFalse(ui.contains("chooseCommand"))
        assertFalse(ui.contains(".setItems("))
        assertFalse(ui.contains("Comando ainda não confirmado; controle bloqueado"))
    }
    @Test fun filaMantemEnvioSemDebounceComCompatibilidadeDeClima() {
        // O fluxo usa a disponibilidade por controle e mantém a fila de um pedido.
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
        val ui = File(root, "br/painellivre/ui/LauncherActivity.kt").readText()
        val runtime = File(root, "br/painellivre/car/CarCommandRuntime.kt").readText()
        assertFalse(ui.contains("Aguarde o comando anterior"))
        assertFalse(ui.contains("rejeitado, outro comando em andamento"))
        assertFalse(ui.contains("delay(350)"))
        assertFalse(ui.contains("pendingStepTarget"))
        assertTrue(ui.contains("private var pendingCommand: Pair<String, suspend () -> Double?>? = null"))
        assertFalse(ui.contains("optimisticClimate"))
        assertTrue(ui.contains("climateAdjustment.readTarget(key, initial, adjust)"))
        assertTrue(ui.contains("CarCommandRuntime.readClimateState(this@LauncherActivity, key)"))
        assertTrue(runtime.contains("confirmationFeedback(key, confirmation)"))
        assertTrue(ui.contains("let(climateAdjustment::discard)"))
        assertTrue(ui.contains("view.isEnabled = commandAvailable(key)"))
        assertTrue(runtime.contains("commands.send(key, value)"))
        assertTrue(runtime.contains("commands.confirm("))
        assertFalse(File(root, "br/painellivre/car/CarCommands.kt").readText().contains("aguarde um segundo"))
    }

    @Test fun seatOnWireMapsLogicalToWireAndPassengerHeatPrepsSix() = runBlocking {
        // Confirmado no carro 29/10 ~16:00: fio 1=off, 2=nível1, 3=nível2; pass heat manda 6 antes.
        val heat = CarCommands.CATALOG.first { it.key == "seat_heat_driver" }
        assertEquals(1, CarCommands.toWire(heat, 0.0))
        assertEquals(2, CarCommands.toWire(heat, 1.0))
        assertEquals(3, CarCommands.toWire(heat, 2.0))
        assertEquals(0.0, CarCommands.fromWire(heat, 1.0), 0.0)
        assertEquals(1.0, CarCommands.fromWire(heat, 2.0), 0.0)
        assertEquals(2.0, CarCommands.fromWire(heat, 3.0), 0.0)
        assertEquals(2.0, heat.max, 0.0)
        assertTrue(heat.confirmed && heat.readbackKnown)
        val p = Fake(); p.actual = 2.0
        val c = CarCommands(p)
        assertEquals("Confirmado pelo estado relido", c.execute("seat_heat_driver", 1.0))
        assertEquals(listOf("service call autoservice 6 i32 1001 i32 1125122068 i32 2"), p.sends)
        p.sends.clear(); p.actual = 2.0
        assertEquals("Confirmado pelo estado relido", c.execute("seat_heat_pass", 1.0))
        assertEquals(
            listOf(
                "service call autoservice 6 i32 1001 i32 1125122076 i32 6",
                "service call autoservice 6 i32 1001 i32 1125122076 i32 2",
            ),
            p.sends,
        )
    }

    @Test fun lossOfReadbackAfterPreparationBlocksTheFinalSend() = runBlocking {
        val p = Fake()
        p.actual = 1.0
        p.withdrawAfterSend = true
        val outcome = CarCommands(p).send("seat_heat_pass", 1.0) as CarCommands.Outcome.Done
        assertTrue(outcome.message.contains("releitura indisponível"))
        assertEquals(1, p.sends.size)
    }

    @Test fun trunkOpenOnlyInParkSendsOneAndWindowsStayBlocked() = runBlocking {
        val p = Fake(); val c = CarCommands(p)
        p.gear = CarCommands.Gear(4, true, true) // D
        assertTrue(c.execute("trunk", 1.0).contains("câmbio P"))
        assertTrue(p.sends.isEmpty())
        p.gear = CarCommands.Gear(1, true, true); p.actual = 1.0
        assertEquals("Confirmado pelo estado relido", c.execute("trunk", 1.0))
        assertEquals(listOf("service call autoservice 6 i32 1001 i32 1125122080 i32 1"), p.sends)
        p.sends.clear()
        assertTrue(c.execute("trunk", 0.0).contains("fora dos limites")) // fechar sem contrato
        assertTrue(c.execute("win_fl", 10.0).contains("ainda não confirmado"))
        assertTrue(p.sends.isEmpty())
    }
    @Test fun todasAsHipotesesContinuamBloqueadasMesmoComChavesLigadas() = runBlocking {
        val p = Fake(); val c = CarCommands(p)
        for (spec in CarCommands.CATALOG.filter { !it.confirmed }) {
            assertTrue(c.execute(spec.key, spec.min).contains("ainda não confirmado"))
        }
        assertTrue(p.sends.isEmpty())
        assertEquals(CarCommands.CATALOG.count { !it.confirmed }, p.logs.size)
    }
    @Test fun transactionSixExistsOnlyAtCommandBoundaryAndReadBatchStillRejectsIt() {
        val root = listOf(File("src/main/java"),File("app/src/main/java")).first { it.exists() }
        val sources = root.walkTopDown().filter { it.extension == "kt" && it.readText().contains("service call autoservice 6 ") }.toList()
        assertEquals(listOf("CarCommands.kt"),sources.map { it.name })
        assertFalse(Autoservice.isReadOnly("service call autoservice 6 i32 1000 i32 501219368 i32 22"))
    }
}
