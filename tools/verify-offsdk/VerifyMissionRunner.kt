package verify

import android.content.Context
import com.example.clawcode.core.contract.ApprovalStatus
import com.example.clawcode.core.contract.TaskApproval
import com.example.clawcode.core.contract.TaskBudget
import com.example.clawcode.core.contract.TaskContract
import com.example.clawcode.core.contract.TaskContractJson
import com.example.clawcode.core.contract.TaskContractStatus
import com.example.clawcode.core.contract.TaskPermissions
import com.example.clawcode.core.contract.VerificationVerdict
import com.example.clawcode.core.mission.MissionCriterion
import com.example.clawcode.core.mission.MissionOutcome
import com.example.clawcode.core.mission.MissionProvider
import com.example.clawcode.core.mission.MissionProviderReply
import com.example.clawcode.core.mission.MissionRunner
import com.example.clawcode.core.mission.MissionWorker
import com.example.clawcode.core.mission.MissionWorkerResult
import com.example.clawcode.core.storage.InMemoryOllamaConfigStore
import com.example.clawcode.data.model.TaskStatus
import com.example.clawcode.engine.ClawEngine
import com.example.clawcode.engine.MobileActionEngine
import com.example.clawcode.engine.OllamaChatReply
import com.example.clawcode.engine.OllamaChatRequest
import com.example.clawcode.engine.OllamaModelFootprint
import com.example.clawcode.engine.OllamaModelInfo
import com.example.clawcode.engine.ProveedorInferencia
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/**
 * Misión v0 ejecutada sin dispositivo y sin red: el orquestador REAL (`core/mission/MissionRunner`)
 * con un proveedor y un trabajador medidos en el disco. Lo que no se puede levantar aquí (SAGE real,
 * Cortana real) se comprueba en `VerifyMissionV0`, que sí los invoca.
 */
private var failures = 0

private fun check(nombre: String, condicion: Boolean, detalle: String) {
    if (condicion) println("  PASS  $nombre -> $detalle")
    else {
        failures++
        println("  FAIL  $nombre -> $detalle")
    }
}

private class ProveedorMisionFalso(
    override val host: String = "127.0.0.1",
    private val texto: String = "SALIDA DE SAGE",
    private val fallo: Throwable? = null
) : MissionProvider {
    var llamadas = 0
    override suspend fun complete(contract: TaskContract): MissionProviderReply {
        llamadas++
        fallo?.let { throw it }
        return MissionProviderReply(texto, "sage-falso")
    }
}

private class TrabajadorMisionFalso(
    override val tool: String = "process.exec",
    private val ok: Boolean = true,
    private val contenido: String? = null
) : MissionWorker {
    var llamadas = 0
    override fun run(contract: TaskContract, providerText: String, stagingDir: File): MissionWorkerResult {
        llamadas++
        if (!ok) return MissionWorkerResult(false, "", "el trabajador se negó")
        val ref = contract.outputRefs.first()
        val file = File(stagingDir, ref)
        file.parentFile?.mkdirs()
        val texto = contenido ?: "confirmación de cortana: $providerText"
        file.writeText(texto, Charsets.UTF_8)
        return MissionWorkerResult(true, ref, texto)
    }
}

private fun contrato(
    taskId: String = "mision-test-1",
    hosts: Set<String> = setOf("127.0.0.1"),
    tools: Set<String> = setOf("inference.http", "process.exec", "fs.write"),
    criteria: List<String> = listOf("SAGE respondió", "Cortana produjo un artefacto")
) = TaskContract(
    taskId = taskId,
    projectId = "claw-sage-cortana",
    requester = "Admin",
    goal = "Confirmar el flujo CLAW → SAGE → Cortana",
    acceptanceCriteria = criteria,
    agentId = "sage-control",
    modelId = "ollama",
    toolset = setOf("inference.http", "process.exec", "fs.write"),
    permissions = TaskPermissions(
        allowedTools = tools,
        allowedNetworkHosts = hosts,
        writePaths = setOf("staging")
    ),
    budget = TaskBudget(maxIterations = 1, maxTokens = 4096, maxDurationSeconds = 180),
    outputRefs = listOf("resultado.txt"),
    rollbackRef = "staging/rollback"
)

private fun criterios(aceptar: Boolean = true) = listOf(
    MissionCriterion(
        criterion = "SAGE respondió",
        evaluate = { facts -> facts.providerText.isNotBlank() && aceptar },
        detail = { facts -> "Proveedor: ${facts.providerText.take(80)}" }
    ),
    MissionCriterion(
        criterion = "Cortana produjo un artefacto",
        evaluate = { facts -> facts.artifactBytes > 0 },
        detail = { facts -> "Artefacto de ${facts.artifactBytes} bytes" }
    )
)

private fun staging(): File = Files.createTempDirectory("claw-mision-runner").toFile()

private fun ejecutar(
    contrato: TaskContract,
    proveedor: ProveedorMisionFalso = ProveedorMisionFalso(),
    trabajador: TrabajadorMisionFalso = TrabajadorMisionFalso(),
    criterios: List<MissionCriterion> = criterios(),
    dir: File = staging()
): Pair<MissionOutcome, File> {
    val runner = MissionRunner(dir, "claw-evidence-verifier", proveedor, trabajador, criterios)
    return runBlocking { runner.run(contrato) } to dir
}

private const val HOST_CONSOLA = "http://127.0.0.1:11434"
private const val MODEL_CONSOLA = "qwen2.5:0.5b"

private class ProveedorConsolaFalso(
    private val texto: String = "PLAN DEL MODELO: enciende la linterna y comprueba el resultado medido."
) : ProveedorInferencia {
    val peticiones = java.util.Collections.synchronizedList(mutableListOf<String>())
    override val nombre: String = "consola-falsa"

    override suspend fun chat(
        request: OllamaChatRequest,
        onToken: ((String) -> Unit)?
    ): Result<OllamaChatReply> {
        peticiones.add(request.userText)
        return Result.success(
            OllamaChatReply(
                text = texto,
                model = request.model,
                thinking = "",
                promptTokens = 12,
                completionTokens = 6,
                tokensPerSecond = 10f,
                latencyMs = 1L,
                stopReason = "stop"
            )
        )
    }

    override suspend fun listCompletionModels(hostUrl: String): Result<List<OllamaModelInfo>> =
        Result.success(emptyList())

    override suspend fun loadedModelFootprint(
        hostUrl: String,
        model: String
    ): Result<OllamaModelFootprint> =
        Result.failure(UnsupportedOperationException("sin huella"))
}

private fun motorConsola(proveedor: ProveedorConsolaFalso, dir: File): ClawEngine =
    ClawEngine(
        ollamaClient = proveedor,
        configStore = InMemoryOllamaConfigStore(),
        stagingRoot = dir
    ).apply {
        updateOllamaConfig(
            HOST_CONSOLA,
            MODEL_CONSOLA,
            "https://api.openclaw.io/v1/whatsapp/webhook",
            false
        )
    }

private fun contratoConsola(
    taskId: String = "mision-consola-1",
    hosts: Set<String> = setOf(HOST_CONSOLA),
    criteria: List<String> = listOf(
        "accion_ejecutada",
        "artefacto_escrito",
        "plan_del_modelo_en_el_artefacto"
    ),
    goal: String = "EXECUTA:enciende la linterna",
    outputRefs: List<String> = listOf("mision-consola-1.txt"),
    externalActionsAllowed: Boolean = true
) = TaskContract(
    taskId = taskId,
    projectId = "claw-consola",
    requester = "Admin",
    goal = goal,
    acceptanceCriteria = criteria,
    agentId = "jarvis",
    modelId = MODEL_CONSOLA,
    toolset = setOf("mobile_action"),
    permissions = TaskPermissions(
        allowedTools = setOf("mobile_action"),
        allowedNetworkHosts = hosts,
        writePaths = setOf("staging"),
        externalActionsAllowed = externalActionsAllowed
    ),
    budget = TaskBudget(maxIterations = 1, maxTokens = 2048, maxDurationSeconds = 120),
    approval = if (externalActionsAllowed) {
        TaskApproval(
            required = true,
            status = ApprovalStatus.APPROVED,
            approver = "Admin",
            reason = "misión lanzada desde la consola"
        )
    } else {
        TaskApproval()
    },
    outputRefs = outputRefs,
    rollbackRef = "staging/rollback"
)

private fun lanzar(motor: ClawEngine, contrato: TaskContract): String = runBlocking {
    motor.sendConsolePrompt("/mision ${TaskContractJson.encode(contrato)}", MobileActionEngine(Context()))
    motor.consoleLogs.value.last().message
}

fun main() {
    println("=== MMR-1: misión aceptada -> contrato SUCCEEDED con evidencia real ===")
    run {
        val (outcome, dir) = ejecutar(contrato())
        check("MMR-1a el contrato queda en succeeded",
            outcome.contract.status == TaskContractStatus.SUCCEEDED, "${outcome.contract.status}")
        check("MMR-1b el verificador acepta",
            outcome.bundle?.verdict == VerificationVerdict.ACCEPTED, "${outcome.bundle?.verdict}")
        check("MMR-1c el artefacto tiene SHA-256 real",
            outcome.bundle?.artifacts?.single()?.sha256?.matches(Regex("^[0-9a-f]{64}$")) == true,
            "${outcome.bundle?.artifacts?.single()?.sha256}")
        check("MMR-1d el verificador es un agente distinto del ejecutor",
            outcome.contract.verifier?.agentId == "claw-evidence-verifier" &&
                    outcome.contract.agentId != outcome.contract.verifier?.agentId,
            "verificador=${outcome.contract.verifier?.agentId}")
        check("MMR-1e la evidencia enlaza el artefacto",
            outcome.contract.verifier?.evidenceRefs == listOf("resultado.txt"),
            "${outcome.contract.verifier?.evidenceRefs}")
        check("MMR-1f el informe queda escrito", outcome.reportPath != null && File(outcome.reportPath!!).isFile,
            "${outcome.reportPath}")
        val informe = Json.parseToJsonElement(File(outcome.reportPath!!).readText()).jsonObject
        check("MMR-1g el informe lleva tarea y evidencia",
            informe.containsKey("task") && informe.containsKey("evidence"),
            "claves=${informe.keys}")
        check("MMR-1h el rollback borró el artefacto y la evidencia",
            outcome.rolledBack &&
                    !File(dir, "resultado.txt").exists() &&
                    !File(dir, MissionRunner.EVIDENCE_REF).exists(),
            "rolledBack=${outcome.rolledBack}")
        check("MMR-1i el rollback conserva el informe",
            File(outcome.reportPath!!).isFile, "informe presente")
    }

    println()
    println("=== MMR-2: un criterio que no se cumple -> REJECTED y contrato FAILED ===")
    run {
        val (outcome, _) = ejecutar(contrato(), criterios = criterios(aceptar = false))
        check("MMR-2a el verificador rechaza",
            outcome.bundle?.verdict == VerificationVerdict.REJECTED, "${outcome.bundle?.verdict}")
        check("MMR-2b el contrato queda en failed",
            outcome.contract.status == TaskContractStatus.FAILED, "${outcome.contract.status}")
        check("MMR-2c el error dice que el verificador rechazó",
            outcome.error?.code == "VEREDICTO", "${outcome.error?.code}")
        check("MMR-2d no se declara un verificador aceptado",
            outcome.contract.verifier?.verdict != VerificationVerdict.ACCEPTED,
            "${outcome.contract.verifier?.verdict}")
    }

    println()
    println("=== MMR-3: el proveedor falla -> la misión falla, sin inventar respuesta ===")
    run {
        val proveedor = ProveedorMisionFalso(fallo = IllegalStateException("SAGE no responde"))
        val trabajador = TrabajadorMisionFalso()
        val (outcome, dir) = ejecutar(contrato(), proveedor, trabajador)
        check("MMR-3a el contrato queda en failed",
            outcome.contract.status == TaskContractStatus.FAILED, "${outcome.contract.status}")
        check("MMR-3b el error nombra al proveedor",
            outcome.error?.code == "PROVEEDOR", "${outcome.error?.code}")
        check("MMR-3c no se llega a ejecutar al trabajador", trabajador.llamadas == 0, "${trabajador.llamadas}")
        check("MMR-3d no hay artefacto", !File(dir, "resultado.txt").exists(), "sin artefacto")
        check("MMR-3e no se afirma éxito", outcome.bundle == null, "bundle=${outcome.bundle}")
    }

    println()
    println("=== MMR-4: host no autorizado -> ni se llama al proveedor ===")
    run {
        val proveedor = ProveedorMisionFalso()
        val (outcome, _) = ejecutar(contrato(hosts = setOf("10.0.0.1")), proveedor)
        check("MMR-4a el contrato queda en failed",
            outcome.contract.status == TaskContractStatus.FAILED, "${outcome.contract.status}")
        check("MMR-4b el error es de permisos de host",
            outcome.error?.code == "PERMISO_HOST", "${outcome.error?.code}")
        check("MMR-4c el proveedor no fue invocado", proveedor.llamadas == 0, "${proveedor.llamadas}")
    }

    println()
    println("=== MMR-5: herramienta no autorizada -> ni se llama al trabajador ===")
    run {
        val trabajador = TrabajadorMisionFalso()
        val (outcome, _) = ejecutar(contrato(tools = setOf("inference.http")), trabajador = trabajador)
        check("MMR-5a el contrato queda en failed",
            outcome.contract.status == TaskContractStatus.FAILED, "${outcome.contract.status}")
        check("MMR-5b el error es de permisos de herramienta",
            outcome.error?.code == "PERMISO_TOOL", "${outcome.error?.code}")
        check("MMR-5c el trabajador no fue invocado", trabajador.llamadas == 0, "${trabajador.llamadas}")
    }

    println()
    println("=== MMR-6: el trabajador falla -> la misión falla ===")
    run {
        val (outcome, dir) = ejecutar(contrato(), trabajador = TrabajadorMisionFalso(ok = false))
        check("MMR-6a el contrato queda en failed",
            outcome.contract.status == TaskContractStatus.FAILED, "${outcome.contract.status}")
        check("MMR-6b el error nombra al trabajador", outcome.error?.code == "TRABAJADOR", "${outcome.error?.code}")
        check("MMR-6c no hay artefacto", !File(dir, "resultado.txt").exists(), "sin artefacto")
    }

    println()
    println("=== MMR-7: el ejecutor no puede verificarse a sí mismo ===")
    run {
        val dir = staging()
        val runner = MissionRunner(dir, "sage-control", ProveedorMisionFalso(), TrabajadorMisionFalso(), criterios())
        val resultado = runCatching { runBlocking { runner.run(contrato()) } }
        val outcome = resultado.getOrNull()
        check("MMR-7a la misión no llega a declararse aceptada",
            outcome?.bundle == null && outcome?.contract?.status == TaskContractStatus.FAILED,
            "estado=${outcome?.contract?.status}")
        check("MMR-7b el motivo es la autoverificación",
            outcome?.error?.message?.contains("verificarse a sí mismo") == true,
            "${outcome?.error?.message}")
    }

    println()
    println("=== MMR-8: los criterios deben coincidir con acceptance_criteria ===")
    run {
        val otros = listOf(
            MissionCriterion(
                criterion = "criterio que no está en el contrato",
                evaluate = { true },
                detail = { "x" }
            )
        )
        val dir = staging()
        val runner = MissionRunner(dir, "claw-evidence-verifier", ProveedorMisionFalso(), TrabajadorMisionFalso(), otros)
        val resultado = runCatching { runBlocking { runner.run(contrato()) } }
        check("MMR-8a el desajuste se rechaza", resultado.isFailure, "excepción=${resultado.exceptionOrNull()?.javaClass?.simpleName}")
        check("MMR-8b el motivo nombra acceptance_criteria",
            resultado.exceptionOrNull()?.message?.contains("acceptance_criteria") == true,
            "${resultado.exceptionOrNull()?.message}")
    }

    println()
    println("=== MMR-9: un artefacto vacío no se acepta como evidencia ===")
    run {
        val (outcome, dir) = ejecutar(contrato(), trabajador = TrabajadorMisionFalso(contenido = ""))
        check("MMR-9a la misión falla con un artefacto vacío",
            outcome.contract.status == TaskContractStatus.FAILED &&
                    outcome.error?.code == "ARTEFACTO",
            "estado=${outcome.contract.status}; error=${outcome.error?.code}")
        check("MMR-9b no hay bundle aceptado", outcome.bundle == null, "bundle=${outcome.bundle}")
        check("MMR-9c el artefacto vacío se limpia",
            !File(dir, "resultado.txt").exists(), "sin artefacto")
    }

    println()
    println("=== MMR-10: la consola ejecuta una misión con contrato real ===")
    run {
        val dir = staging()
        val proveedor = ProveedorConsolaFalso()
        val motor = motorConsola(proveedor, dir)
        val respuesta = lanzar(motor, contratoConsola())
        check("MMR-10a la consola dice que la misión fue aceptada",
            respuesta.contains("[MISIÓN ACEPTADA]"), respuesta.lines().first())
        check("MMR-10b el proveedor real recibió el objetivo del contrato",
            proveedor.peticiones.size == 1 && proveedor.peticiones.single().contains("enciende la linterna"),
            "peticiones=${proveedor.peticiones.size}")
        check("MMR-10c el verificador dio la razón con SHA-256 del disco",
            respuesta.contains(Regex("SHA-256 [0-9a-f]{64}")), respuesta.lines().first { it.contains("SHA-256") })
        check("MMR-10d la tarea queda COMPLETED con progreso 1.0",
            motor.tasks.value.first().status == TaskStatus.COMPLETED && motor.tasks.value.first().progress == 1.0f,
            "estado=${motor.tasks.value.first().status} progreso=${motor.tasks.value.first().progress}")
        check("MMR-10e la tarea registra el veredicto y el hash",
            motor.tasks.value.first().logs.any { it.contains("MISSION_VERDICT") && it.contains("ACCEPTED") } &&
                    motor.tasks.value.first().logs.any { it.contains("SHA-256") },
            motor.tasks.value.first().logs.last().take(150))
        check("MMR-10f el informe de la misión existe en disco",
            File(respuesta.lines().first { it.contains("Informe:") }.substringAfter("Informe:").trim()).isFile,
            respuesta.lines().first { it.contains("Informe:") }.take(140))
        check("MMR-10g el rollback borró el artefacto tras verificarlo",
            !File(dir, "mision-consola-1.txt").exists(), "artefacto fuera de staging")
    }

    println()
    println("=== MMR-11: la consola rechaza contrato inválido, criterio no medible y permisos ===")
    run {
        val proveedorSinJson = ProveedorConsolaFalso()
        val motorSinJson = motorConsola(proveedorSinJson, staging())
        val uso = runBlocking {
            motorSinJson.sendConsolePrompt("/mision", MobileActionEngine(Context()))
            motorSinJson.consoleLogs.value.last().message
        }
        check("MMR-11a sin contrato la consola explica el uso",
            uso.contains("[MISIÓN]") && uso.contains("accion_ejecutada"), uso.take(120))
        check("MMR-11b sin contrato no se llama al proveedor",
            proveedorSinJson.peticiones.isEmpty(), "peticiones=${proveedorSinJson.peticiones.size}")
        check("MMR-11c sin contrato no se crea ninguna tarea",
            motorSinJson.tasks.value.none { it.id.startsWith("mision-") }, "tareas=${motorSinJson.tasks.value.size}")
        val plantilla = uso.substringAfter("Plantilla: ", "").substringBefore("\n").trim()
        val plantillaValida = runCatching { TaskContractJson.decode(plantilla) }.getOrNull()
        check("MMR-11h la plantilla que imprime la consola es un contrato válido",
            plantillaValida != null && plantillaValida.acceptanceCriteria.isNotEmpty(),
            plantillaValida?.taskId ?: "no decodifica")

        val proveedorMalo = ProveedorConsolaFalso()
        val motorMalo = motorConsola(proveedorMalo, staging())
        val malo = lanzar(motorMalo, contratoConsola(criteria = listOf("el objetivo se cumplio")))
        check("MMR-11d un criterio que la app no mide no se ejecuta",
            malo.contains("[MISIÓN NO EJECUTADA]") && malo.contains("no medible"), malo.take(150))
        check("MMR-11e el criterio no medible no llega al proveedor",
            proveedorMalo.peticiones.isEmpty(), "peticiones=${proveedorMalo.peticiones.size}")

        val proveedorHost = ProveedorConsolaFalso()
        val motorHost = motorConsola(proveedorHost, staging())
        val host = lanzar(motorHost, contratoConsola(hosts = setOf("http://10.0.0.1:11434")))
        check("MMR-11f un host no autorizado hace fallar la misión",
            host.contains("[MISIÓN RECHAZADA]") && host.contains("PERMISO_HOST"), host.take(200))
        check("MMR-11g el host no autorizado no llega al proveedor",
            proveedorHost.peticiones.isEmpty(), "peticiones=${proveedorHost.peticiones.size}")
    }

    println()
    println("=== MMR-12: la acción fallida o sin permiso deja veredicto RECHAZADO ===")
    run {
        val proveedorFallo = ProveedorConsolaFalso()
        val motorFallo = motorConsola(proveedorFallo, staging())
        val fallo = lanzar(motorFallo, contratoConsola(goal = "FALLA:lee una imagen"))
        check("MMR-12a la consola dice que la misión fue rechazada",
            fallo.contains("[MISIÓN RECHAZADA]"), fallo.lines().first())
        check("MMR-12b el veredicto fue REJECTED",
            fallo.contains("REJECTED"), fallo.lines().first { it.contains("Veredicto") })
        check("MMR-12c la tarea queda ERROR",
            motorFallo.tasks.value.first().status == TaskStatus.ERROR,
            "estado=${motorFallo.tasks.value.first().status}")
        check("MMR-12d el motivo dice que el verificador rechazó la evidencia",
            fallo.contains("VEREDICTO"), fallo.lines().firstOrNull { it.contains("Error") } ?: fallo.lines().first())

        val proveedorSinPermiso = ProveedorConsolaFalso()
        val motorSinPermiso = motorConsola(proveedorSinPermiso, staging())
        val sinPermiso = lanzar(
            motorSinPermiso,
            contratoConsola(externalActionsAllowed = false)
        )
        check("MMR-12e sin permiso de acción externa la misión no se ejecuta",
            sinPermiso.contains("[MISIÓN RECHAZADA]") && sinPermiso.contains("acciones externas"),
            sinPermiso.lines().firstOrNull { it.contains("Error") } ?: sinPermiso.lines().first())
    }

    println()
    println("=== MMR-13: un output_ref fuera de staging no se escribe ===")
    run {
        val dir = staging()
        val proveedor = ProveedorConsolaFalso()
        val motor = motorConsola(proveedor, dir)
        val fuera = lanzar(motor, contratoConsola(outputRefs = listOf("../fuera-de-staging.txt")))
        check("MMR-13a la consola reporta el artefacto fuera de staging",
            fuera.contains("[MISIÓN RECHAZADA]") && fuera.contains("fuera de staging"), fuera.take(200))
        check("MMR-13b no se escribió ningún fichero fuera de staging",
            !File(dir.parentFile, "fuera-de-staging.txt").exists(), "sin escapes")
        check("MMR-13c la tarea queda ERROR",
            motor.tasks.value.first().status == TaskStatus.ERROR, "estado=${motor.tasks.value.first().status}")
    }

    println()
    if (failures == 0) println("RESULTADO MISSION RUNNER: 0 FAIL")
    else println("RESULTADO MISSION RUNNER: $failures FAIL")
    if (failures != 0) kotlin.system.exitProcess(1)
}
