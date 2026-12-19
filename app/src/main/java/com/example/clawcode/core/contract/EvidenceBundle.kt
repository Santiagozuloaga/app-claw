package com.example.clawcode.core.contract

import com.example.clawcode.core.integrity.Sha256Verifier
import java.io.File
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class EvidenceCheck(
    val criterion: String,
    val passed: Boolean,
    val detail: String,
    @SerialName("evidence_refs") val evidenceRefs: List<String>
)

@Serializable
data class EvidenceArtifact(
    val ref: String,
    val sha256: String,
    @SerialName("size_bytes") val sizeBytes: Long
)

@Serializable
data class EvidenceBundle(
    @SerialName("schema_version") val schemaVersion: Int = 1,
    @SerialName("task_id") val taskId: String,
    @SerialName("executor_id") val executorId: String,
    @SerialName("verifier_id") val verifierId: String,
    val checks: List<EvidenceCheck>,
    val artifacts: List<EvidenceArtifact>,
    val verdict: VerificationVerdict
) {
    fun validated(): EvidenceBundle {
        require(schemaVersion == 1) { "schema_version no soportado: $schemaVersion" }
        require(taskId.isNotBlank()) { "task_id es obligatorio" }
        require(executorId.isNotBlank()) { "executor_id es obligatorio" }
        require(verifierId.isNotBlank()) { "verifier_id es obligatorio" }
        require(verifierId != executorId) { "El ejecutor no puede verificarse a sí mismo" }
        require(checks.isNotEmpty()) { "EvidenceBundle necesita checks" }
        require(checks.all { it.criterion.isNotBlank() && it.detail.isNotBlank() }) {
            "Cada check necesita criterion y detail"
        }
        require(artifacts.isNotEmpty()) { "EvidenceBundle necesita artifacts" }
        require(artifacts.map { it.ref }.distinct().size == artifacts.size) {
            "Hay artefactos duplicados"
        }
        require(artifacts.all { it.ref.isNotBlank() && it.sizeBytes > 0 }) {
            "Cada artefacto necesita ref y tamaño positivo"
        }
        require(artifacts.all { it.sha256.matches(Regex("^[0-9a-f]{64}$")) }) {
            "Cada artefacto necesita un SHA-256 hexadecimal en minúscula"
        }
        val refs = artifacts.map { it.ref }.toSet()
        require(checks.all { check -> check.evidenceRefs.isNotEmpty() && check.evidenceRefs.all { it in refs } }) {
            "Cada check debe enlazar artefactos del bundle"
        }
        require(verdict != VerificationVerdict.ACCEPTED || checks.all { it.passed }) {
            "accepted exige que todos los checks hayan pasado"
        }
        return this
    }

    fun toTaskVerifier(): TaskVerifier = TaskVerifier(
        agentId = verifierId,
        verdict = verdict,
        evidenceRefs = artifacts.map { it.ref }
    )
}

class IndependentTaskVerifier(
    private val verifierId: String,
    private val stagingRoot: File
) {
    private val root = stagingRoot.canonicalFile

    fun verify(contract: TaskContract, checks: List<EvidenceCheck>): EvidenceBundle {
        require(contract.status == TaskContractStatus.RUNNING) {
            "Sólo se puede verificar una tarea running"
        }
        require(verifierId.isNotBlank()) { "verifier_id es obligatorio" }
        require(verifierId != contract.agentId) { "El ejecutor no puede verificarse a sí mismo" }
        require(contract.outputRefs.isNotEmpty()) { "No hay output_refs que verificar" }
        require(contract.outputRefs.distinct().size == contract.outputRefs.size) {
            "output_refs contiene duplicados"
        }
        val expectedCriteria = contract.acceptanceCriteria.toSet()
        require(expectedCriteria.size == contract.acceptanceCriteria.size) {
            "acceptance_criteria contiene duplicados"
        }
        require(checks.map { it.criterion }.toSet() == expectedCriteria &&
                checks.size == expectedCriteria.size) {
            "Debe existir exactamente un check por criterio de aceptación"
        }
        val refs = contract.outputRefs.toSet()
        require(checks.all { check ->
            check.evidenceRefs.isNotEmpty() && check.evidenceRefs.all { it in refs }
        }) {
            "Cada check debe enlazar output_refs de la tarea"
        }

        val artifacts = contract.outputRefs.map { ref -> artifact(ref) }
        val bundle = EvidenceBundle(
            taskId = contract.taskId,
            executorId = contract.agentId,
            verifierId = verifierId,
            checks = checks,
            artifacts = artifacts,
            verdict = if (checks.all { it.passed }) {
                VerificationVerdict.ACCEPTED
            } else {
                VerificationVerdict.REJECTED
            }
        )
        return bundle.validated()
    }

    private fun artifact(ref: String): EvidenceArtifact {
        require(ref.isNotBlank() && !File(ref).isAbsolute) { "output_ref debe ser relativo: $ref" }
        val file = File(root, ref).canonicalFile
        val rootPath = root.path + File.separator
        require(file.path.startsWith(rootPath)) { "output_ref se sale de staging: $ref" }
        require(file.isFile) { "El artefacto no existe o no es un fichero: $ref" }
        require(file.length() > 0) { "El artefacto está vacío: $ref" }
        val hash = Sha256Verifier.sha256De(file)
        require(hash != null) { "No se pudo calcular SHA-256: $ref" }
        return EvidenceArtifact(ref = ref, sha256 = hash, sizeBytes = file.length())
    }
}

object EvidenceBundleJson {
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
    }

    fun encode(bundle: EvidenceBundle): String =
        json.encodeToString(EvidenceBundle.serializer(), bundle.validated())

    fun decode(value: String): EvidenceBundle =
        json.decodeFromString(EvidenceBundle.serializer(), value).validated()
}
