package verify

import com.example.clawcode.core.config.PresetsProveedorGratuito
import com.example.clawcode.core.storage.AesGcmSecretCodec
import com.example.clawcode.core.storage.InMemoryOllamaConfigStore
import com.example.clawcode.core.storage.PrefsOllamaConfigStore
import com.example.clawcode.data.model.OllamaConfig
import com.example.clawcode.engine.ClawEngine
import com.example.clawcode.engine.OllamaChatMessage
import com.example.clawcode.engine.OllamaChatRequest
import com.example.clawcode.engine.OpenAiCompatibleClient
import com.example.clawcode.engine.rutaOpenAi
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlinx.coroutines.runBlocking
import javax.crypto.KeyGenerator

/**
 * Arnés de los presets de proveedores con tier gratuito (tarea #122-#124).
 *
 * Qué prueba y qué NO:
 *  - Prueba el catálogo (qué presets existen, qué URLs llevan y qué dicen), la regla de rutas
 *    `/v1` frente a bases ya versionadas, el comportamiento de la clave al cambiar de origen, los
 *    errores que el proveedor devuelve (401, 429) y la persistencia cifrada.
 *  - NO abre ninguna cuenta, no pide ninguna clave y NO contacta con los proveedores reales: todo
 *    el tráfico va a un servidor falso en 127.0.0.1. Las URLs de Gemini, NVIDIA, Groq y OpenRouter
 *    se comprueban como CADENAS, no con peticiones reales: la app no puede medir la cuota de un
 *    proveedor externo y este arnés tampoco finge que sí.
 *
 * Ejecutar: bash run.sh verify.VerifyPresetsGratisKt
 */

private var failures = 0

private fun check(nombre: String, condicion: Boolean, detalle: String) {
    if (condicion) println("  PASS  $nombre -> $detalle")
    else { failures++; println("  FAIL  $nombre -> $detalle") }
}

/** Servidor falso que responde a cualquier ruta y deja constancia de la que recibió. */
private class ServidorRuta {
    val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    var ultimaRuta = ""
    var ultimaAuthorization: String? = null
    var ultimoCuerpo = ""
    var codigoChat = 200
    var cuerpoChat = ""
    var codigoModelos = 200
    var cuerpoModelos = """{"object":"list","data":[{"id":"modelo-falso"}]}"""

    fun start() {
        server.createContext("/") { ex: HttpExchange ->
            ultimaRuta = ex.requestURI.path
            ultimoCuerpo = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            ultimaAuthorization = ex.requestHeaders.getFirst("Authorization")
            val esModelos = ultimaRuta.endsWith("/models")
            val codigo = if (esModelos) codigoModelos else codigoChat
            val cuerpo = if (esModelos) {
                if (codigo == 200) cuerpoModelos else """{"error":{"message":"sin acceso"}}"""
            } else {
                if (codigo == 200) sse() else cuerpoChat
            }
            val bytes = cuerpo.toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add(
                "Content-Type",
                if (esModelos) "application/json" else "text/event-stream"
            )
            ex.sendResponseHeaders(codigo, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes); it.flush() }
        }
        server.start()
    }

    fun url() = "http://127.0.0.1:${server.address.port}"

    fun stop() = server.stop(0)

    private fun sse(): String =
        "data: {\"model\":\"modelo-falso\",\"choices\":[{\"delta\":{\"content\":\"hola\"}}]}\n\n" +
            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]," +
            "\"usage\":{\"prompt_tokens\":5,\"completion_tokens\":3}}\n\n" +
            "data: [DONE]\n\n"
}

private fun peticion(hostUrl: String, modelo: String) = OllamaChatRequest(
    hostUrl = hostUrl,
    model = modelo,
    systemPrompt = "Eres CLAW.",
    history = listOf(OllamaChatMessage("user", "turno anterior")),
    userText = "hola",
    temperature = 0.7f,
    topP = 0.9f,
    stopTokens = emptyList(),
    maxTokens = 64
)

private val RAICES_APP = listOf(
    "../../app/src/main/java/com/example/clawcode",
    "../app-claw-main/app/src/main/java/com/example/clawcode",
    "app-claw-main/app/src/main/java/com/example/clawcode",
    "app/src/main/java/com/example/clawcode"
)

/**
 * Localiza el árbol de fuentes de la app subiendo desde el directorio de trabajo.
 *
 * Los otros arneses resuelven esto con rutas relativas, y eso obliga a lanzarlos desde
 * `tools/verify-offsdk`. Este se puede lanzar desde cualquier sitio: el chequeo de la fuente de
 * la pantalla no debe depender del cwd.
 */
private fun raizApp(): java.io.File {
    RAICES_APP.map { java.io.File(it) }.firstOrNull { it.isDirectory }?.let { return it }
    var dir: java.io.File? = java.io.File(System.getProperty("user.dir")).absoluteFile
    while (dir != null) {
        val candidato = java.io.File(dir, "app/src/main/java/com/example/clawcode")
        if (candidato.isDirectory) return candidato
        val hermano = java.io.File(dir, "app-claw-main/app/src/main/java/com/example/clawcode")
        if (hermano.isDirectory) return hermano
        dir = dir.parentFile
    }
    error("no se encuentra el arbol de la app desde ${System.getProperty("user.dir")}")
}

fun main() {
    println("=== VerifyPresetsGratis: presets de tier gratuito, sin tocar cuentas ===")

    // ---------------------------------------------------------------- catálogo
    val todos = PresetsProveedorGratuito.TODOS
    check(
        "PG-1 el catálogo tiene exactamente los cuatro presets pedidos",
        todos.size == 4 && todos.map { it.id } == listOf("gemini", "nvidia", "groq", "openrouter"),
        todos.joinToString { it.id }
    )
    check(
        "PG-2 Mistral no está en el catálogo (su API pide recarga)",
        todos.none { p ->
            listOf(p.id, p.nombre, p.nombreCorto, p.hostUrl).any { it.lowercase().contains("mistral") }
        },
        "0 presets con 'mistral'"
    )
    check(
        "PG-3 cada preset tiene host https, modelo y pista de clave no vacíos",
        todos.all { p ->
            p.hostUrl.startsWith("https://") && p.modeloSugerido.isNotBlank() &&
                p.prefijoClave.isNotBlank() && p.prefijoClave.length <= 12
        },
        todos.joinToString { "${it.id}=${it.prefijoClave}" }
    )
    check(
        "PG-3b los cuatro hosts son distintos: un preset no puede ser otro",
        todos.map { it.hostUrl }.toSet().size == 4,
        todos.map { it.hostUrl }.joinToString(" | ")
    )

    // ------------------------------------------------- rutas /v1 y versionado
    check(
        "PG-4 Gemini conserva su base versionada y no repite /v1",
        rutaOpenAi(PresetsProveedorGratuito.GEMINI.hostUrl, "chat/completions") ==
            "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
        rutaOpenAi(PresetsProveedorGratuito.GEMINI.hostUrl, "chat/completions")
    )
    check(
        "PG-5 Groq, NVIDIA y OpenRouter añaden /v1 a su base",
        rutaOpenAi(PresetsProveedorGratuito.GROQ.hostUrl, "chat/completions") ==
            "https://api.groq.com/openai/v1/chat/completions" &&
            rutaOpenAi(PresetsProveedorGratuito.NVIDIA.hostUrl, "chat/completions") ==
            "https://integrate.api.nvidia.com/v1/chat/completions" &&
            rutaOpenAi(PresetsProveedorGratuito.OPENROUTER.hostUrl, "chat/completions") ==
            "https://openrouter.ai/api/v1/chat/completions",
        "Groq/NVIDIA/OpenRouter con /v1"
    )

    // La regla se comprueba contra un servidor real: no basta con leer la función.
    val srv = ServidorRuta()
    srv.start()
    try {
        val cliente = OpenAiCompatibleClient(apiKey = "clave-de-prueba")
        runBlocking {
            cliente.chat(peticion(srv.url() + "/v1beta/openai", "modelo-falso"))
        }
        check(
            "PG-6 una base ya versionada se sirve en esa misma ruta, sin /v1 de más",
            srv.ultimaRuta == "/v1beta/openai/chat/completions",
            srv.ultimaRuta
        )
        runBlocking { cliente.chat(peticion(srv.url(), "modelo-falso")) }
        check(
            "PG-6b una base sin versionar recibe /v1/chat/completions",
            srv.ultimaRuta == "/v1/chat/completions",
            srv.ultimaRuta
        )
        runBlocking { cliente.chat(peticion(srv.url() + "/openai", "modelo-falso")) }
        check(
            "PG-6c una base con su propio segmento conserva la ruta que el proveedor usa",
            srv.ultimaRuta == "/openai/v1/chat/completions",
            srv.ultimaRuta
        )
        runBlocking { cliente.listCompletionModels(srv.url() + "/v1beta/openai") }
        check(
            "PG-6d el catálogo usa la misma regla de versionado",
            srv.ultimaRuta == "/v1beta/openai/models",
            srv.ultimaRuta
        )

        // ---------------------------------------------------- aplicar un preset
        val gemini = PresetsProveedorGratuito.GEMINI
        val aplicado = PresetsProveedorGratuito.aplicar(
            gemini,
            hostActual = "http://127.0.0.1:11434",
            modelActual = "qwen3.5:custom-claw",
            claveActual = "AIza-clave-ajena"
        )
        check(
            "PG-7 aplicar un preset deja host, modelo y el proveedor compatible con OpenAI",
            aplicado.hostUrl == gemini.hostUrl &&
                aplicado.modelName == gemini.modeloSugerido &&
                aplicado.proveedor == OllamaConfig.PROVEEDOR_OPENAI,
            "${aplicado.hostUrl} | ${aplicado.modelName} | ${aplicado.proveedor}"
        )
        check(
            "PG-8 cambiar de origen retira la clave que era de otro host",
            aplicado.claveRetirada && aplicado.aviso.contains("retirado"),
            "claveRetirada=${aplicado.claveRetirada}"
        )
        check(
            "PG-8b el aviso del preset no afirma una conexión verificada",
            aplicado.aviso.contains("conexión no comprobada") &&
                !aplicado.aviso.lowercase().contains("conectado") &&
                !aplicado.aviso.lowercase().contains("verificad"),
            aplicado.aviso.take(78)
        )
        val mismoOrigen = PresetsProveedorGratuito.aplicar(
            gemini,
            hostActual = "https://generativelanguage.googleapis.com:443/v1beta/openai",
            modelActual = gemini.modeloSugerido,
            claveActual = "AIza-clave-mia"
        )
        check(
            "PG-9 el mismo origen conserva la clave: no se borra lo que sí es suyo",
            !mismoOrigen.claveRetirada,
            "claveRetirada=${mismoOrigen.claveRetirada}"
        )
        check(
            "PG-10 ningún preset lleva una credencial de ejemplo",
            todos.none { p ->
                listOf(p.id, p.nombre, p.nombreCorto, p.hostUrl, p.modeloSugerido, p.nota).any { campo ->
                    Regex("""(AIza[0-9A-Za-z\-_]{8,}|gsk_[0-9A-Za-z]{8,}|nvapi-[0-9A-Za-z\-_]{8,}|sk-or-v1-[0-9a-f]{8,})""")
                        .containsMatchIn(campo)
                }
            },
            "0 campos con forma de clave"
        )
        check(
            "PG-10b cada nota dice qué NO puede comprobar la app",
            todos.all { it.nota.lowercase().contains("no comprueba") },
            todos.joinToString { "${it.id}='${it.nota.take(40)}...'" }
        )

        // ----------------------------------------------- errores del proveedor
        srv.codigoChat = 401
        srv.cuerpoChat = """{"error":{"message":"invalid api key"}}"""
        val fallo401 = runBlocking { cliente.chat(peticion(srv.url(), "modelo-falso")) }
        check(
            "PG-11 un 401 se propaga con el mensaje real del proveedor",
            fallo401.isFailure &&
                fallo401.exceptionOrNull()?.message?.contains("401") == true &&
                fallo401.exceptionOrNull()?.message?.contains("invalid api key") == true,
            fallo401.exceptionOrNull()?.message?.take(100) ?: "sin excepcion"
        )
        srv.codigoChat = 429
        srv.cuerpoChat = """{"error":{"message":"quota exceeded for this model"}}"""
        val fallo429 = runBlocking { cliente.chat(peticion(srv.url(), "modelo-falso")) }
        check(
            "PG-12 un 429 de cuota se propaga con su código y su mensaje",
            fallo429.isFailure &&
                fallo429.exceptionOrNull()?.message?.contains("429") == true &&
                fallo429.exceptionOrNull()?.message?.contains("quota exceeded") == true,
            fallo429.exceptionOrNull()?.message?.take(100) ?: "sin excepcion"
        )
        srv.codigoChat = 200
        srv.cuerpoChat = ""
    } finally {
        srv.stop()
    }

    // ------------------------------------------------- motor: turno y sonda
    run {
        val destino = ServidorRuta()
        val otro = ServidorRuta()
        destino.start()
        otro.start()
        try {
            val store = InMemoryOllamaConfigStore()
            store.save(
                OllamaConfig(
                    hostUrl = destino.url() + "/v1beta/openai",
                    modelName = "modelo-falso",
                    proveedor = OllamaConfig.PROVEEDOR_OPENAI,
                    apiKey = "clave-del-motor",
                    isConnected = false
                )
            )
            val engine = ClawEngine(configStore = store)
            runBlocking { engine.sendChatMessage("hola motor", null, null, null) }
            check(
                "PG-13 el motor sirve el turno por la ruta del preset con su Bearer",
                destino.ultimaRuta == "/v1beta/openai/chat/completions" &&
                    destino.ultimaAuthorization == "Bearer clave-del-motor",
                "${destino.ultimaRuta} | ${destino.ultimaAuthorization}"
            )

            // Cambiar de host sin escribir clave nueva debe retirar la vieja, y la nueva no
            // puede recibir la credencial del origen anterior.
            val guardado = engine.updateOllamaConfig(
                otro.url(), "modelo-falso", "w", false,
                OllamaConfig.PROVEEDOR_OPENAI, null
            )
            check(
                "PG-14 cambiar de host sin clave nueva retira la clave guardada",
                guardado && engine.ollamaConfig.value.apiKey.isEmpty(),
                "clave='${engine.ollamaConfig.value.apiKey}'"
            )
            otro.ultimaAuthorization = "sin-tocar"
            runBlocking { engine.sendChatMessage("otro host", null, null, null) }
            check(
                "PG-15 la clave del origen anterior no viaja al host nuevo",
                otro.ultimaAuthorization == null,
                "${otro.ultimaAuthorization}"
            )

            // La sonda debe usar la ruta del catálogo, no una suposición.
            engine.updateOllamaConfig(
                destino.url() + "/v1beta/openai", "modelo-falso", "w", false,
                OllamaConfig.PROVEEDOR_OPENAI, "clave-del-motor"
            )
            val sonda = runBlocking { engine.sondaRuntime(destino.url() + "/v1beta/openai") }
            check(
                "PG-16 la sonda lista el catálogo por la ruta versionada y devuelve modelos reales",
                destino.ultimaRuta == "/v1beta/openai/models" && sonda != null && sonda.first == 1,
                "${destino.ultimaRuta} | ${sonda?.first ?: "null"} modelo(s)"
            )
        } finally {
            destino.stop()
            otro.stop()
        }
    }

    // ------------------------------------------------------- persistencia
    run {
        android.content.FakePrefsDisk.reset()
        val codec = AesGcmSecretCodec(
            KeyGenerator.getInstance("AES").apply { init(128) }.generateKey()
        )
        fun nuevoStore() = PrefsOllamaConfigStore(
            android.content.FakePrefsDisk.open("claw_ollama_config"),
            codec
        )
        val disco = nuevoStore()
        disco.save(
            OllamaConfig(
                hostUrl = PresetsProveedorGratuito.GROQ.hostUrl,
                modelName = PresetsProveedorGratuito.GROQ.modeloSugerido,
                proveedor = OllamaConfig.PROVEEDOR_OPENAI,
                apiKey = "gsk-clave-secreta-de-prueba"
            )
        )
        val crudo = android.content.FakePrefsDisk.snapshot("claw_ollama_config")
        check(
            "PG-17 el host, el modelo y el proveedor del preset sobreviven al reinicio",
            nuevoStore().load()?.let {
                it.hostUrl == PresetsProveedorGratuito.GROQ.hostUrl &&
                    it.modelName == PresetsProveedorGratuito.GROQ.modeloSugerido &&
                    it.proveedor == OllamaConfig.PROVEEDOR_OPENAI
            } == true,
            nuevoStore().load()?.hostUrl ?: "null"
        )
        check(
            "PG-18 la clave guardada no está en claro en las preferencias",
            crudo.isNotEmpty() && crudo.values.none { valor ->
                (valor as? String)?.contains("gsk-clave-secreta-de-prueba") == true
            } && crudo.containsKey("api_key_ciphertext") && !crudo.containsKey("api_key"),
            "claves en disco: ${crudo.keys.joinToString()}"
        )
        check(
            "PG-18b la clave sí se recupera al releer (cifrada, no perdida)",
            nuevoStore().load()?.apiKey == "gsk-clave-secreta-de-prueba",
            nuevoStore().load()?.apiKey?.take(8) ?: "null"
        )
    }

    // ------------------------------------------------- fuente de la pantalla
    run {
        val pantalla = java.io.File(raizApp(), "ui/screens/OpenClawOllamaScreen.kt")
        val texto = if (pantalla.isFile) pantalla.readText() else ""
        check(
            "PG-19 la pantalla de Ajustes monta el catálogo de presets",
            texto.contains("PresetsProveedorGratuito.TODOS") && texto.contains(".aplicar("),
            "TODOS + aplicar en OpenClawOllamaScreen.kt"
        )
        check(
            "PG-20 la pantalla no lleva ninguna credencial escrita a mano",
            !Regex("""(AIza[0-9A-Za-z\-_]{8,}|gsk_[0-9A-Za-z]{8,}|nvapi-[0-9A-Za-z\-_]{8,}|sk-or-v1-[0-9a-f]{8,})""")
                .containsMatchIn(texto),
            "0 credenciales en la pantalla"
        )
    }

    println()
    println(if (failures == 0) "RESULTADO PRESETS: 0 FAIL" else "RESULTADO PRESETS: $failures FAIL")
    if (failures != 0) kotlin.system.exitProcess(1)
}
