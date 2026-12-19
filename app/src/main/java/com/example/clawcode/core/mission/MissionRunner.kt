package com.example.clawcode.core.mission

import com.example.clawcode.core.contract.EvidenceBundle
import com.example.clawcode.core.contract.EvidenceBundleJson
import com.example.clawcode.core.contract.EvidenceCheck
import com.example.clawcode.core.contract.IndependentTaskVerifier
import com.example.clawcode.core.contract.TaskContract
import com.example.clawcode.core.contract.TaskContractJson
import com.example.clawcode.core.contract.TaskContractStatus
import com.example.clawcode.core.contract.TaskError
import com.example.clawcode.core.contract.VerificationVerdict
import java.io.File
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Orquestador de una misión con contrato: proveedor (SAGE) → trabajador externo (Cortana) →
 * evidencia verificada por un tercero → veredicto → rollback.
 *
 * Lo que NO hace, para que no se confunda con una capacidad que no existe:
 *  - No inventa la respuesta del proveedor: si SAGE no responde, la misión falla.
 *  - No se verifica a sí mismo: el verificador es un `agent_id` distinto del ejecutor.
 *  - No declara éxito sin evidencia: `SUCCEEDED` exige un bundle aceptado con SHA-256 del disco.
 *  - No sale de `staging`: los `output_refs` son relativos y no pueden escapar del directorio.
 *
 * Quién lo ejecuta hoy: el comando de consola `/mision <contrato JSON>` de la app (mismo
 * orquestador, con el runtime real y el motor de acciones real), `verify.VerifyMissionV0` (misión
 * v0 real contra SAGE y Cortana) y `verify.VerifyMissionRunner` (la misma orquestación con
 * dobles, sin red).
 */
data class MissionFacts(
    val providerText: String,
    val workerOutput: String,
    val artifactBytes: Long
)

/** Criterio de aceptación de la misión, evaluado contra los hechos observados. */
data class MissionCriterion(
    val criterion: String,
    val evaluate: (MissionFacts) -> Boolean,
    val detail: (MissionFacts) -> String
)

data class MissionProviderReply(val text: String, val providerId: String)

/** Proveedor de inferencia. `host` se contrasta con los permisos del contrato antes de llamar. */
interface MissionProvider {
    val host: String
    suspend fun complete(contract: TaskContract): MissionProviderReply
}

/** Trabajador externo. Escribe el artefacto declarado en `output_refs` dentro de `stagingDir`. */
interface MissionWorker {
    val tool: String
    fun run(contract: TaskContract, providerText: String, stagingDir: File): MissionWorkerResult
}

data class MissionWorkerResult(val ok: Boolean, val outputRef: String, val output: String)

data class MissionOutcome(
    val contract: TaskContract,
    val bundle: EvidenceBundle?,
    val facts: MissionFacts?,
    val error: TaskError?,
    val rolledBack: Boolean,
    val reportPath: String?
)

class MissionRunner(
    private val stagingDir: File,
    private val verifierId: String,
    private val provider: MissionProvider,
    private val worker: MissionWorker,
    private val criteria: List<MissionCriterion>
) {

    suspend fun run(contract: TaskContract): MissionOutcome {
        val inicial = contract.validated()
        require(inicial.status == TaskContractStatus.QUEUED || inicial.status == TaskContractStatus.RUNNING) {
            "Una misión sólo arranca desde queued o running: ${inicial.status}"
        }
        require(criteria.map { it.criterion }.toSet() == inicial.acceptanceCriteria.toSet()) {
            "Los criterios de la misión no coinciden con acceptance_criteria del contrato"
        }
        val ejecutando = if (inicial.status == TaskContractStatus.QUEUED) {
            inicial.transitionTo(TaskContractStatus.RUNNING)
        } else {
            inicial
        }
        if (!stagingDir.exists() && !stagingDir.mkdirs()) {
            return fallo(ejecutando, "STAGING", "No se pudo crear el directorio de staging: $stagingDir")
        }
        val refsFuera = ejecutando.outputRefs.filter { !refDentroDeStaging(stagingDir, it) }
        if (refsFuera.isNotEmpty()) {
            return fallo(
                ejecutando,
                "ARTEFACTO",
                "output_refs fuera de staging: ${refsFuera.joinToString()}"
            )
        }
        if (!ejecutando.permitsNetworkHost(provider.host)) {
            return fallo(
                ejecutando,
                "PERMISO_HOST",
                "El host ${provider.host} no está autorizado en permissions.allowed_network_hosts"
            )
        }
        if (!ejecutando.permitsTool(worker.tool)) {
            return fallo(
                ejecutando,
                "PERMISO_TOOL",
                "La herramienta ${worker.tool} no está autorizada en permissions.allowed_tools"
            )
        }

        val reply = try {
            provider.complete(ejecutando)
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Exception) {
            return fallo(ejecutando, "PROVEEDOR", "El proveedor falló: ${e.javaClass.simpleName}: ${e.message}")
        }
        if (reply.text.isBlank()) {
            return fallo(ejecutando, "PROVEEDOR_VACIO", "El proveedor respondió sin texto")
        }

        val workerResult = try {
            worker.run(ejecutando, reply.text, stagingDir)
        } catch (e: Exception) {
            return fallo(ejecutando, "TRABAJADOR", "El trabajador falló: ${e.javaClass.simpleName}: ${e.message}")
        }
        if (!workerResult.ok) {
            return fallo(ejecutando, "TRABAJADOR", "El trabajador no produjo el artefacto: ${workerResult.output}")
        }
        if (workerResult.outputRef !in ejecutando.outputRefs) {
            return fallo(
                ejecutando,
                "ARTEFACTO",
                "El trabajador escribió '${workerResult.outputRef}', que no figura en output_refs"
            )
        }
        val artefacto = File(stagingDir, workerResult.outputRef)
        if (!artefacto.isFile || artefacto.length() <= 0) {
            return fallo(
                ejecutando,
                "ARTEFACTO",
                "El artefacto '${workerResult.outputRef}' no existe o está vacío"
            )
        }

        val facts = MissionFacts(
            providerText = reply.text,
            workerOutput = workerResult.output,
            artifactBytes = artefacto.length()
        )
        val checks = criteria.map { criterio ->
            EvidenceCheck(
                criterion = criterio.criterion,
                passed = criterio.evaluate(facts),
                detail = criterio.detail(facts),
                evidenceRefs = listOf(workerResult.outputRef)
            )
        }
        val bundle = try {
            IndependentTaskVerifier(verifierId, stagingDir).verify(ejecutando, checks)
        } catch (e: Exception) {
            return fallo(ejecutando, "EVIDENCIA", "La evidencia no se pudo construir: ${e.message}")
        }

        File(stagingDir, EVIDENCE_REF).writeText(EvidenceBundleJson.encode(bundle), Charsets.UTF_8)
        val aceptado = bundle.verdict == VerificationVerdict.ACCEPTED
        val finalizado = if (aceptado) {
            try {
                ejecutando.copy(verifier = bundle.toTaskVerifier())
                    .transitionTo(TaskContractStatus.SUCCEEDED)
            } catch (e: Exception) {
                return fallo(
                    ejecutando,
                    "VEREDICTO",
                    "El verificador no pudo validar el contrato: ${e.message}"
                )
            }
        } else {
            ejecutando.transitionTo(TaskContractStatus.FAILED)
                .copy(errors = listOf(TaskError("VEREDICTO", "El verificador rechazó la evidencia")))
                .validated()
        }

        val report = File(stagingDir, REPORT_REF)
        report.writeText(
            buildJsonObject {
                put("task", TaskContractJson.encode(finalizado))
                put("evidence", EvidenceBundleJson.encode(bundle))
                put("provider", reply.providerId)
                put("rollback", if (finalizado.rollbackRef != null) "artefactos eliminados tras verificar" else "no solicitado")
            }.toString(),
            Charsets.UTF_8
        )

        val rollback = if (finalizado.rollbackRef != null) rollbackArtifacts(finalizado) else false
        return MissionOutcome(
            contract = finalizado,
            bundle = bundle,
            facts = facts,
            error = finalizado.errors.firstOrNull(),
            rolledBack = rollback,
            reportPath = report.absolutePath
        )
    }

    /** Una referencia sólo vale si es relativa y su ruta resuelta sigue dentro de staging. */
    private fun refDentroDeStaging(stagingDir: File, ref: String): Boolean = runCatching {
        if (ref.isBlank() || File(ref).isAbsolute) return false
        val root = stagingDir.canonicalFile
        val destino = File(root, ref).canonicalFile
        destino.path.startsWith(root.path + File.separator)
    }.getOrDefault(false)

    private fun fallo(contract: TaskContract, code: String, message: String): MissionOutcome {
        val fallido = contract.transitionTo(TaskContractStatus.FAILED)
            .copy(errors = contract.errors + TaskError(code, message))
            .validated()
        val rollback = rollbackArtifacts(fallido)
        return MissionOutcome(
            contract = fallido,
            bundle = null,
            facts = null,
            error = fallido.errors.last(),
            rolledBack = rollback,
            reportPath = null
        )
    }

    /** Borra los artefactos de la misión y la evidencia; el informe se conserva. */
    private fun rollbackArtifacts(contract: TaskContract): Boolean {
        val root = stagingDir.canonicalFile
        val objetivo = contract.outputRefs.map { File(root, it) } + File(root, EVIDENCE_REF)
        val borrables = objetivo.filter { candidate ->
            val path = candidate.canonicalFile.path
            path.startsWith(root.path + File.separator) && candidate.isFile
        }
        borrables.forEach { it.delete() }
        return borrables.all { !it.exists() }
    }

    companion object {
        const val EVIDENCE_REF = "evidence.json"
        const val REPORT_REF = "mision-report.json"
    }
}
