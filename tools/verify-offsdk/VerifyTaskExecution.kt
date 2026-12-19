package verify

import android.content.Context
import com.example.clawcode.core.contract.EvidenceBundleJson
import com.example.clawcode.core.contract.VerificationVerdict
import com.example.clawcode.core.integrity.Sha256Verifier
import com.example.clawcode.core.storage.InMemoryOllamaConfigStore
import com.example.clawcode.data.model.Priority
import com.example.clawcode.data.model.TaskStatus
import com.example.clawcode.engine.ClawEngine
import com.example.clawcode.engine.OllamaChatReply
import com.example.clawcode.engine.OllamaChatRequest
import com.example.clawcode.engine.OllamaModelFootprint
import com.example.clawcode.engine.OllamaModelInfo
import com.example.clawcode.engine.ProveedorInferencia
import com.example.clawcode.engine.MobileActionEngine
import java.nio.file.Files
import kotlinx.coroutines.runBlocking

private var failures = 0

private fun check(name: String, condition: Boolean, detail: String) {
    if (condition) println("  PASS  $name -> $detail")
    else { failures++; println("  FAIL  $name -> $detail") }
}

private class TaskExecutionProvider(private val fail: Boolean = false) : ProveedorInferencia {
    override val nombre: String = "provider-task-execution"
    val prompts = mutableListOf<String>()

    override suspend fun chat(
        request: OllamaChatRequest,
        onToken: ((String) -> Unit)?
    ): Result<OllamaChatReply> {
        prompts += request.userText
        if (fail) return Result.failure(IllegalStateException("runtime de tarea caído"))
        return Result.success(
            OllamaChatReply(
                text = "Resultado real de la tarea 117",
                model = request.model,
                thinking = "",
                promptTokens = 20,
                completionTokens = 8,
                tokensPerSecond = 8f,
                latencyMs = 2L,
                stopReason = "stop"
            )
        )
    }

    override suspend fun listCompletionModels(hostUrl: String): Result<List<OllamaModelInfo>> =
        Result.success(emptyList())

    override suspend fun loadedModelFootprint(hostUrl: String, model: String): Result<OllamaModelFootprint> =
        Result.failure(UnsupportedOperationException("sin huella"))
}

private fun engine(
    root: java.io.File,
    provider: ProveedorInferencia,
    artifactVerifier: (java.io.File, String) -> Boolean = { file, expectedText ->
        file.isFile && file.length() > 0 && file.readText(Charsets.UTF_8) == expectedText
    }
): ClawEngine =
    ClawEngine(
        ollamaClient = provider,
        configStore = InMemoryOllamaConfigStore(),
        stagingRoot = root,
        taskArtifactVerifier = artifactVerifier
    ).apply {
        updateOllamaConfig("http://127.0.0.1:11434", "modelo-task-117", "https://example.invalid/webhook", false)
    }

fun main() = runBlocking {
    println("=== TE-1: runTask produce artefacto real y evidencia aceptada ===")
    val root = Files.createTempDirectory("claw-task-execution-117").toFile()
    try {
        val provider = TaskExecutionProvider()
        val engine = engine(root, provider)
        engine.addTask("EXECUTA:linterna", "Resultado de prueba", "JARVIS", Priority.HIGH)
        val id = engine.tasks.value.first().id
        val accepted = engine.runTask(id, MobileActionEngine(Context()))
        val task = engine.tasks.value.first { it.id == id }
        val artifact = root.listFiles()?.singleOrNull { it.name == "$id-resultado.txt" }

        check("runTask devuelve true con evidencia aceptada", accepted, "resultado=$accepted")
        check("la tarea queda COMPLETED", task.status == TaskStatus.COMPLETED && task.progress == 1.0f,
            "estado=${task.status} progreso=${task.progress}")
        check("se hizo exactamente una llamada real al proveedor", provider.prompts.size == 1,
            "llamadas=${provider.prompts.size}")
        check("el prompt contiene la tarea real", provider.prompts.single().contains("EXECUTA:linterna"),
            provider.prompts.single().take(100))
        check("el artefacto existe y contiene la respuesta",
            artifact?.isFile == true && artifact.readText() == "Resultado real de la tarea 117",
            "bytes=${artifact?.length()}")
        check("el log publica el SHA-256 real del artefacto",
            artifact != null && task.logs.any { it.contains(Sha256Verifier.sha256De(artifact).orEmpty()) },
            task.logs.last().take(180))
        check("el log identifica al verificador independiente",
            task.logs.any { it.contains("claw-evidence-verifier") },
            task.logs.last().take(180))
        val evidenceFile = java.io.File(root, "$id-evidence.json")
        check("el EvidenceBundle JSON existe junto al artefacto", evidenceFile.isFile,
            "evidence=${evidenceFile.name}; bytes=${evidenceFile.length()}")
        val decodedResult = runCatching { EvidenceBundleJson.decode(evidenceFile.readText()) }
        check("el EvidenceBundle JSON se puede decodificar",
            decodedResult.isSuccess,
            "error=${decodedResult.exceptionOrNull()?.message?.take(100)}")
        decodedResult.getOrNull()?.let { decoded ->
            check("el bundle persistido conserva veredicto y verificador",
                decoded.verdict == VerificationVerdict.ACCEPTED && decoded.verifierId == "claw-evidence-verifier",
                "verdict=${decoded.verdict}; verifier=${decoded.verifierId}")
            check("el hash del bundle coincide con el artefacto en disco",
                decoded.artifacts.single().sha256 == Sha256Verifier.sha256De(requireNotNull(artifact)),
                "sha256=${decoded.artifacts.single().sha256.take(16)}...")
        }
        check("el log declara la evidencia persistida",
            task.logs.any { it.contains("$id-evidence.json") },
            task.logs.last().take(180))
    } finally {
        root.deleteRecursively()
    }

    println()
    println("=== TE-2: runtime caído -> false, ERROR y cero artefactos ===")
    val failedRoot = Files.createTempDirectory("claw-task-execution-failed-117").toFile()
    try {
        val provider = TaskExecutionProvider(fail = true)
        val engine = engine(failedRoot, provider)
        engine.addTask("Tarea sin runtime", "No debe producir evidencia", "JARVIS", Priority.HIGH)
        val id = engine.tasks.value.first().id
        val accepted = engine.runTask(id, null)
        val task = engine.tasks.value.first { it.id == id }
        check("runTask devuelve false", !accepted, "resultado=$accepted")
        check("la tarea queda ERROR sin progreso completado", task.status == TaskStatus.ERROR && task.progress == 0.0f,
            "estado=${task.status} progreso=${task.progress}")
        check("no se crea ningún artefacto", failedRoot.listFiles().orEmpty().isEmpty(),
            "ficheros=${failedRoot.listFiles().orEmpty().size}")
        check("el fallo se declara sin fingir evidencia",
            task.logs.any { it.contains("[TASK_EVIDENCE_FAILED]") } &&
                    task.logs.none { it.contains("[TASK_EVIDENCE_ACCEPTED]") },
            task.logs.last().take(160))
    } finally {
        failedRoot.deleteRecursively()
    }

    println()
    println("=== TE-3: bundle rechazado -> false y ERROR aunque exista un archivo ===")
    val rejectedRoot = Files.createTempDirectory("claw-task-execution-rejected-117").toFile()
    try {
        val provider = TaskExecutionProvider()
        val engine = engine(rejectedRoot, provider) { _, _ -> false }
        engine.addTask("EXECUTA:evidencia-inválida", "Debe rechazarse", "JARVIS", Priority.HIGH)
        val id = engine.tasks.value.first().id
        val result = runCatching { engine.runTask(id, MobileActionEngine(Context())) }
        val accepted = result.getOrNull()
        check("un bundle rechazado devuelve false sin excepción",
            result.isSuccess && accepted == false,
            "éxito=${result.isSuccess}; resultado=$accepted; error=${result.exceptionOrNull()?.message}")
        if (result.isSuccess) {
            val task = engine.tasks.value.first { it.id == id }
            check("la tarea queda ERROR y no COMPLETED", task.status == TaskStatus.ERROR && task.progress == 0.5f,
                "estado=${task.status} progreso=${task.progress}")
            check("el rechazo se declara y no se publica aceptación",
                task.logs.any { it.contains("[TASK_EVIDENCE_FAILED]") } &&
                        task.logs.none { it.contains("[TASK_EVIDENCE_ACCEPTED]") },
                task.logs.last().take(160))
            check("un bundle rechazado no deja EvidenceBundle JSON",
                !java.io.File(rejectedRoot, "$id-evidence.json").exists(),
                "evidence ausente")
        }
    } finally {
        rejectedRoot.deleteRecursively()
    }

    println()
    println("=== TE-4: host inválido -> false antes de llamar al proveedor ===")
    val invalidRoot = Files.createTempDirectory("claw-task-execution-invalid-117").toFile()
    try {
        val provider = TaskExecutionProvider()
        val engine = engine(invalidRoot, provider)
        engine.updateOllamaConfig("://host-invalido", "modelo-task-117", "https://example.invalid/webhook", false)
        engine.addTask("EXECUTA:host-inválido", "No debe ejecutarse", "JARVIS", Priority.HIGH)
        val id = engine.tasks.value.first().id
        val accepted = engine.runTask(id, MobileActionEngine(Context()))
        val task = engine.tasks.value.first { it.id == id }
        check("host inválido devuelve false", !accepted, "resultado=$accepted")
        check("no se llama al proveedor ni se crea artefacto",
            provider.prompts.isEmpty() && invalidRoot.listFiles().orEmpty().isEmpty(),
            "llamadas=${provider.prompts.size}; ficheros=${invalidRoot.listFiles().orEmpty().size}")
        check("el contrato inválido queda declarado",
            task.status == TaskStatus.ERROR && task.logs.any { it.contains("[TASK_CONTRACT_INVALID]") },
            task.logs.last().take(150))
    } finally {
        invalidRoot.deleteRecursively()
    }

    println()
    if (failures == 0) println("RESULTADO TASK EXECUTION: TODAS LAS PRUEBAS PASARON")
    else println("RESULTADO TASK EXECUTION: $failures PRUEBA(S) FALLARON")
    if (failures != 0) kotlin.system.exitProcess(1)
}
