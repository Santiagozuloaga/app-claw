package verify

import com.example.clawcode.core.contract.TaskBudget
import com.example.clawcode.core.contract.TaskContract
import com.example.clawcode.core.contract.TaskContractStatus
import com.example.clawcode.core.contract.TaskPermissions
import com.example.clawcode.core.contract.VerificationVerdict
import com.example.clawcode.core.mission.MissionCriterion
import com.example.clawcode.core.mission.MissionProvider
import com.example.clawcode.core.mission.MissionProviderReply
import com.example.clawcode.core.mission.MissionRunner
import com.example.clawcode.core.mission.MissionWorker
import com.example.clawcode.core.mission.MissionWorkerResult
import com.example.clawcode.engine.OllamaChatRequest
import com.example.clawcode.engine.SageClient
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * Misión v0 real: SAGE responde por HTTP, Cortana (Python) produce el artefacto y el verificador
 * independiente calcula el SHA-256 del disco. Exige un entorno externo (SAGE, Ollama y el checkout de
 * Cortana); si no está montado, la arnés lo declara como SKIP en vez de fingir un éxito o reventar.
 */
private const val RESULT_REF = "resultado.txt"

private fun hostDe(url: String): String =
    url.substringAfter("://", url).substringBefore('/').substringBefore(':')

private class ProveedorSage(private val url: String) : MissionProvider {
    override val host: String = hostDe(url)
    override suspend fun complete(contract: TaskContract): MissionProviderReply {
        val reply = SageClient().chat(
            OllamaChatRequest(
                hostUrl = url,
                model = contract.modelId,
                systemPrompt = "Responde con una confirmación breve de funcionamiento, sin inventar acciones.",
                history = emptyList(),
                userText = contract.goal,
                temperature = 0.2f,
                topP = 0.9f,
                stopTokens = emptyList(),
                maxTokens = 128
            )
        ).getOrThrow()
        return MissionProviderReply(reply.text, reply.modelSelector)
    }
}

private class TrabajadorCortana(
    private val cortanaDir: File,
    private val depsDir: File,
    private val python: String
) : MissionWorker {
    override val tool: String = "process.exec"

    override fun run(contract: TaskContract, providerText: String, stagingDir: File): MissionWorkerResult {
        val ref = contract.outputRefs.first()
        val prompt = "Revisa este resultado de SAGE y produce un artefacto breve de confirmación. " +
            "No ejecutes herramientas ni modifiques archivos. Contenido:\n${providerText.take(2000)}"
        val process = ProcessBuilder(
            python,
            "-c",
            "import importlib, sys; core=importlib.import_module('2024-06-19_CLAW_CLAWSPRING_CORE_V01'); " +
                "sys.argv=['run_claw.py','-p',sys.argv[1],'-m','ollama/qwen2.5:0.5b','--no-tools']; core.main()",
            prompt
        )
            .directory(cortanaDir)
            .redirectErrorStream(true)
        val env = process.environment()
        env["PYTHONNOUSERSITE"] = "1"
        env["PYTHONDONTWRITEBYTECODE"] = "1"
        env["PYTHONPATH"] = listOf(depsDir, File(cortanaDir, "01_SRC"), File(cortanaDir, "00_SOPORTE"))
            .joinToString(File.pathSeparator) { it.absolutePath }
        val started = process.start()
        val output = started.inputStream.bufferedReader().use { it.readText() }
        if (!started.waitFor(180, TimeUnit.SECONDS)) {
            started.destroyForcibly()
            return MissionWorkerResult(false, "", "Cortana excedió 180 segundos")
        }
        if (started.exitValue() != 0) {
            return MissionWorkerResult(
                false,
                "",
                "Cortana terminó con código ${started.exitValue()}: ${output.takeLast(600)}"
            )
        }
        if (output.isBlank()) return MissionWorkerResult(false, "", "Cortana no produjo salida")
        val artefacto = File(stagingDir, ref)
        artefacto.parentFile?.mkdirs()
        artefacto.writeText(output, Charsets.UTF_8)
        return MissionWorkerResult(true, ref, output)
    }
}

/** Motivo para no ejecutar la misión, o null si el entorno está completo. */
private fun motivoDeSalto(): String? {
    val cortanaDir = System.getenv("MISSION_CORTANA_DIR")
        ?: return "falta MISSION_CORTANA_DIR (checkout de Cortana)"
    val depsDir = System.getenv("MISSION_CORTANA_DEPS")
        ?: return "falta MISSION_CORTANA_DEPS (dependencias de Python)"
    if (!File(cortanaDir).isDirectory) return "MISSION_CORTANA_DIR no es un directorio: $cortanaDir"
    if (!File(depsDir).isDirectory) return "MISSION_CORTANA_DEPS no es un directorio: $depsDir"
    val python = intrepretePython() ?: return "no hay intérprete python en el PATH"
    val sageUrl = System.getenv("MISSION_SAGE_URL") ?: "http://127.0.0.1:8000"
    if (!responde(sageUrl)) return "SAGE no responde en $sageUrl"
    if (!responde("http://127.0.0.1:11434")) return "Ollama no responde en http://127.0.0.1:11434"
    return null
}

private fun intrepretePython(): String? {
    for (nombre in listOf("python", "python3")) {
        try {
            val proceso = ProcessBuilder(nombre, "--version").redirectErrorStream(true).start()
            proceso.inputStream.bufferedReader().use { it.readText() }
            if (proceso.waitFor(20, TimeUnit.SECONDS) && proceso.exitValue() == 0) return nombre
        } catch (e: Exception) {
            continue
        }
    }
    return null
}

/** true si hay respuesta HTTP (incluso 404): lo que importa es que el servidor esté escuchando. */
private fun responde(url: String): Boolean = try {
    val conexion = URL(url).openConnection() as HttpURLConnection
    conexion.connectTimeout = 2000
    conexion.readTimeout = 2000
    conexion.requestMethod = "GET"
    conexion.responseCode
    conexion.disconnect()
    true
} catch (e: Exception) {
    false
}

fun main() = kotlinx.coroutines.runBlocking {
    val salto = motivoDeSalto()
    if (salto != null) {
        omitirLive("MISSION_V0", salto)
        println("RESULTADO MISION V0: SKIP (entorno externo no montado)")
        return@runBlocking
    }

    val cortanaDir = File(System.getenv("MISSION_CORTANA_DIR"))
    val depsDir = File(System.getenv("MISSION_CORTANA_DEPS"))
    val sageUrl = System.getenv("MISSION_SAGE_URL") ?: "http://127.0.0.1:8000"
    val workDir = System.getenv("MISSION_WORK_DIR")
        ?.let { File(it) }
        ?: Files.createTempDirectory("claw-mission-v0").toFile()
    if (!workDir.exists() && !workDir.mkdirs()) {
        println("MISSION_V0_FAILED No se pudo crear el staging de la misión")
        kotlin.system.exitProcess(1)
    }

    val contract = TaskContract(
        taskId = "mision-v0-${System.currentTimeMillis()}",
        projectId = "claw-sage-cortana",
        requester = "Admin",
        goal = "Producir una confirmación breve mediante SAGE y Cortana",
        acceptanceCriteria = listOf(
            "SAGE respondió por HTTP",
            "Cortana produjo un artefacto",
            "La evidencia fue verificada en staging"
        ),
        agentId = "sage-control",
        modelId = "ollama",
        toolset = setOf("inference.http", "process.exec", "fs.write"),
        permissions = TaskPermissions(
            allowedTools = setOf("inference.http", "process.exec", "fs.write"),
            allowedNetworkHosts = setOf(hostDe(sageUrl)),
            writePaths = setOf("staging")
        ),
        budget = TaskBudget(maxIterations = 1, maxTokens = 4096, maxDurationSeconds = 180),
        outputRefs = listOf(RESULT_REF),
        rollbackRef = "staging/rollback",
        status = TaskContractStatus.QUEUED
    ).validated()

    val criteria = listOf(
        MissionCriterion(
            criterion = "SAGE respondió por HTTP",
            evaluate = { facts -> facts.providerText.isNotBlank() },
            detail = { facts -> "Proveedor: ${facts.providerText.take(80)}" }
        ),
        MissionCriterion(
            criterion = "Cortana produjo un artefacto",
            evaluate = { facts -> facts.workerOutput.isNotBlank() && facts.artifactBytes > 0 },
            detail = { facts -> "Artefacto de ${facts.artifactBytes} bytes" }
        ),
        MissionCriterion(
            criterion = "La evidencia fue verificada en staging",
            evaluate = { facts -> facts.artifactBytes > 0 },
            detail = { facts -> "SHA-256 calculado sobre ${facts.artifactBytes} bytes en disco" }
        )
    )

    val runner = MissionRunner(
        stagingDir = workDir,
        verifierId = "claw-evidence-verifier",
        provider = ProveedorSage(sageUrl),
        worker = TrabajadorCortana(cortanaDir, depsDir, intrepretePython() ?: "python"),
        criteria = criteria
    )

    val outcome = try {
        runner.run(contract)
    } catch (e: Exception) {
        println("MISSION_V0_FAILED ${e.javaClass.simpleName}: ${e.message}")
        kotlin.system.exitProcess(1)
    }

    println("MISSION_SAGE_OK provider=${outcome.facts?.providerText?.take(60)}")
    println("MISSION_CORTANA_OK bytes=${outcome.facts?.artifactBytes}")
    outcome.error?.let { println("MISSION_ERROR code=${it.code} message=${it.message}") }
    println("MISSION_V0 task=${outcome.contract.taskId} status=${outcome.contract.status}")
    println("MISSION_EVIDENCE verdict=${outcome.bundle?.verdict} sha256=${outcome.bundle?.artifacts?.single()?.sha256}")
    println("MISSION_ROLLBACK rolledBack=${outcome.rolledBack} report=${outcome.reportPath}")

    var fallos = 0
    fun exigir(nombre: String, condicion: Boolean, detalle: String) {
        if (condicion) println("  PASS  $nombre -> $detalle")
        else {
            fallos++
            println("  FAIL  $nombre -> $detalle")
        }
    }

    exigir("la misión termina en succeeded", outcome.contract.status == TaskContractStatus.SUCCEEDED, "${outcome.contract.status}")
    exigir("el verificador acepta la evidencia", outcome.bundle?.verdict == VerificationVerdict.ACCEPTED, "${outcome.bundle?.verdict}")
    exigir("el artefacto tiene SHA-256 real",
        outcome.bundle?.artifacts?.single()?.sha256?.matches(Regex("^[0-9a-f]{64}$")) == true,
        "${outcome.bundle?.artifacts?.single()?.sha256}")
    exigir("el rollback limpió el staging",
        outcome.rolledBack && !File(workDir, RESULT_REF).exists() &&
                !File(workDir, MissionRunner.EVIDENCE_REF).exists(),
        "rolledBack=${outcome.rolledBack}")
    exigir("el informe de la misión queda escrito",
        outcome.reportPath != null && File(outcome.reportPath!!).isFile,
        "${outcome.reportPath}")

    println()
    if (fallos == 0) println("RESULTADO MISION V0: 0 FAIL")
    else println("RESULTADO MISION V0: $fallos FAIL")
    if (fallos != 0) kotlin.system.exitProcess(1)
}
