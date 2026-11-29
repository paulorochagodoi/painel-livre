package br.painellivre.car

// Formato histórico, usado apenas para testar amostras de transcrições.
private val READ_LINE = Regex("""service call autoservice [57] i32 10\d{2} i32 -?\d{1,10}""")

/** Comando de uma leitura. O fid vai em decimal com sinal (bit alto → negativo), como o shell pede. */
fun Autoservice.command(tx: Int, dev: Int, fid: Int): String {
    require(tx in READ_TRANSACTIONS) { "transação $tx bloqueada: só leitura (5/7)" }
    require(dev in DEVICE_RANGE) { "dispositivo $dev fora da faixa BYD" }
    return "service call $SERVICE $tx i32 $dev i32 $fid"
}

/** Defesa extra antes de mandar ao shell: a linha tem exatamente a forma de uma leitura. */
fun Autoservice.isReadOnly(cmd: String): Boolean = READ_LINE.matches(cmd)

// ── Lote: um comando de shell por varredura ─────────────────────────────

private const val MARK = "@@PL"
private const val END = "@@PLFIM"

/**
 * Junta as leituras num só comando de shell (uma ida ao ADB por varredura). Cada leitura vem
 * depois de um `echo @@PL<i>`: se uma delas não imprimir nada, as seguintes não escorregam para o
 * dado errado.
 */
fun Autoservice.batch(commands: List<String>): String {
    commands.forEach { require(isReadOnly(it)) { "comando fora da lista de leitura: $it" } }
    return commands.mapIndexed { i, c -> "echo $MARK$i; $c" }.plus("echo $END").joinToString("; ")
}

/** Separa a saída do [batch]: um texto por leitura, ou null se faltou. */
fun Autoservice.splitBatch(output: String, count: Int): List<String?> {
    val parts = arrayOfNulls<StringBuilder>(count)
    var current = -1
    for (line in output.lineSequence()) {
        val t = line.trim()
        if (t == END) { current = -1; continue }
        if (t.startsWith(MARK)) {
            current = t.removePrefix(MARK).toIntOrNull()?.takeIf { it in 0 until count } ?: -1
            if (current >= 0) parts[current] = StringBuilder()
            continue
        }
        if (current >= 0) parts[current]!!.append(line).append('\n')
    }
    return parts.map { it?.toString()?.trim() }
}


fun TelemetryCatalog.Signal.command(fid: Int = this.fid) = Autoservice.command(tx, dev, fid)
