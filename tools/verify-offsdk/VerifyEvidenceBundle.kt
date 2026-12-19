package verify

import com.example.clawcode.core.contract.EvidenceBundleJson
import com.example.clawcode.core.contract.EvidenceCheck
import com.example.clawcode.core.contract.IndependentTaskVerifier
import com.example.clawcode.core.contract.TaskApproval
import com.example.clawcode.core.contract.TaskBudget
import com.example.clawcode.core.contract.TaskContract
import com.example.clawcode.core.contract.TaskContractStatus
import com.example.clawcode.core.contract.TaskPermissions
import com.example.clawcode.core.contract.TaskVerifier
import com.example.clawcode.core.contract.VerificationVerdict
import com.example.clawcode.core.integrity.Sha256Verifier
import java.io.File
import java.nio.file.Files

private var failures = 0

private fun check(name: String, condition: Boolean, detail: String) {
    if (condition) println("  PASS  $name -> $detail")
    else { failures++; println("  FAIL  $name -> $detail") }
}

private fun expectReject(name: String, fragment: String, block: () -> Unit) {
    val result = runCatching(block)
    val message = result.exceptionOrNull()?.message.orEmpty()
    check(name, result.isFailure && message.contains(fragment),
        "rechazado=${result.isFailure}; mensaje=${message.take(110)}")
}

private fun runningContract(): TaskContract = TaskContract(
    taskId = "task-evidence-116",
    projectId = "claw-android",
    requester = "Admin",
    goal = "Producir y verificar un artefacto",
    acceptanceCriteria = listOf("El artefacto existe", "El contenido coincide"),
    inputRefs = listOf("imports/entrada.txt"),
    agentId = "claw-android",
    modelId = "qwen2.5:0.5b",
    toolset = setOf("fs.read", "fs.write"),
    permissions = TaskPermissions(
        allowedTools = setOf("fs.read", "fs.write"),
        readPaths = setOf("imports"),
        writePaths = setOf("staging")
    ),
    budget = TaskBudget(maxIterations = 3, maxTokens = 1000, maxDurationSeconds = 60),
    outputRefs = listOf("resultado.txt"),
    status = TaskContractStatus.RUNNING
)

private fun validChecks() = listOf(
    EvidenceCheck("El artefacto existe", true, "Fichero no vacío", listOf("resultado.txt")),
    EvidenceCheck("El contenido coincide", true, "SHA-256 calculado", listOf("resultado.txt"))
)

fun main() {
    val root = Files.createTempDirectory("claw-evidence-116").toFile()
    try {
        val contract = runningContract()
        val verifier = IndependentTaskVerifier("verifier-116", root)

        println("=== EB-1: fixture válido con SHA-256 real ===")
        val artifact = File(root, "resultado.txt")
        artifact.writeText("artefacto-verificable-116")
        val expectedHash = Sha256Verifier.sha256De(artifact).orEmpty()
        val accepted = verifier.verify(contract, validChecks())
        check("el veredicto válido es accepted", accepted.verdict == VerificationVerdict.ACCEPTED,
            "verdict=${accepted.verdict}")
        check("el hash coincide con el fichero", accepted.artifacts.single().sha256 == expectedHash,
            "sha256=${accepted.artifacts.single().sha256.take(16)}...")
        check("el tamaño se mide, no se inventa", accepted.artifacts.single().sizeBytes == artifact.length(),
            "bytes=${accepted.artifacts.single().sizeBytes}")
        check("el bundle se serializa y conserva el veredicto",
            EvidenceBundleJson.decode(EvidenceBundleJson.encode(accepted)) == accepted,
            "round-trip igual")
        val succeeded = contract.copy(verifier = accepted.toTaskVerifier())
            .transitionTo(TaskContractStatus.SUCCEEDED)
        check("TaskContract acepta la evidencia independiente",
            succeeded.status == TaskContractStatus.SUCCEEDED &&
                    succeeded.verifier?.agentId == "verifier-116",
            "succeeded con verifier-116")

        println()
        println("=== EB-2: un criterio fallido produce rejected y no permite succeeded ===")
        val rejectedChecks = validChecks().mapIndexed { index, check ->
            if (index == 1) check.copy(passed = false, detail = "Contenido distinto") else check
        }
        val rejected = verifier.verify(contract, rejectedChecks)
        check("el bundle declara rejected", rejected.verdict == VerificationVerdict.REJECTED,
            "verdict=${rejected.verdict}")
        expectReject("TaskContract no acepta un bundle rejected", "verificador") {
            contract.copy(verifier = rejected.toTaskVerifier()).transitionTo(TaskContractStatus.SUCCEEDED)
        }

        println()
        println("=== EB-3: fixture malo, rutas y cobertura de criterios ===")
        artifact.writeText("contenido-modificado")
        val changed = verifier.verify(contract, validChecks())
        check("modificar el fichero cambia su SHA-256",
            changed.artifacts.single().sha256 != expectedHash,
            "antes=${expectedHash.take(12)} ahora=${changed.artifacts.single().sha256.take(12)}")
        File(root, "vacio.txt").writeBytes(ByteArray(0))
        expectReject("un artefacto vacío no sirve como evidencia", "vacío") {
            verifier.verify(
                contract.copy(outputRefs = listOf("vacio.txt")),
                validChecks().map { it.copy(evidenceRefs = listOf("vacio.txt")) }
            )
        }
        File(root.parentFile, "fuera-evidence-116.txt").writeText("fuera")
        expectReject("una ruta .. no puede escapar de staging", "se sale de staging") {
            verifier.verify(
                contract.copy(outputRefs = listOf("../fuera-evidence-116.txt")),
                validChecks().map { it.copy(evidenceRefs = listOf("../fuera-evidence-116.txt")) }
            )
        }
        expectReject("una ruta absoluta se rechaza", "relativo") {
            verifier.verify(
                contract.copy(outputRefs = listOf(artifact.absolutePath)),
                validChecks().map { it.copy(evidenceRefs = listOf(artifact.absolutePath)) }
            )
        }
        expectReject("falta un criterio de aceptación", "exactamente un check") {
            verifier.verify(contract, validChecks().take(1))
        }
        expectReject("un check no puede enlazar otro artefacto", "output_refs") {
            verifier.verify(contract, validChecks().map { it.copy(evidenceRefs = listOf("inexistente.txt")) })
        }
        expectReject("no se puede verificar una tarea queued", "running") {
            verifier.verify(contract.copy(status = TaskContractStatus.QUEUED), validChecks())
        }
        expectReject("el ejecutor no se auto-certifica", "no puede verificarse") {
            IndependentTaskVerifier(contract.agentId, root).verify(contract, validChecks())
        }

        println()
        println("=== EB-4: la validación JSON no acepta evidencia inventada ===")
        expectReject("hash truncado se rechaza", "SHA-256") {
            accepted.copy(artifacts = accepted.artifacts.map { it.copy(sha256 = "abc123") }).validated()
        }
        expectReject("check sin evidencia se rechaza", "enlazar artefactos") {
            accepted.copy(checks = accepted.checks.map { it.copy(evidenceRefs = emptyList()) }).validated()
        }
        expectReject("bundle accepted con un check falso se rechaza", "todos los checks") {
            accepted.copy(checks = rejectedChecks).validated()
        }
        expectReject("verifier_id igual al ejecutor se rechaza", "no puede verificarse") {
            accepted.copy(verifierId = accepted.executorId).validated()
        }
        expectReject("un TaskVerifier aceptado sin evidencia no cierra la tarea", "evidence_refs") {
            contract.copy(
                verifier = TaskVerifier(
                    agentId = "verifier-116",
                    verdict = VerificationVerdict.ACCEPTED,
                    evidenceRefs = emptyList()
                )
            ).transitionTo(TaskContractStatus.SUCCEEDED)
        }
    } finally {
        File(root.parentFile, "fuera-evidence-116.txt").delete()
        root.deleteRecursively()
    }

    println()
    if (failures == 0) println("RESULTADO EVIDENCE BUNDLE: TODAS LAS PRUEBAS PASARON")
    else println("RESULTADO EVIDENCE BUNDLE: $failures PRUEBA(S) FALLARON")
    if (failures != 0) kotlin.system.exitProcess(1)
}
