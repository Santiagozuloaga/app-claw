package verify

import com.example.clawcode.core.contract.ApprovalStatus
import com.example.clawcode.core.contract.TaskApproval
import com.example.clawcode.core.contract.TaskBudget
import com.example.clawcode.core.contract.TaskContract
import com.example.clawcode.core.contract.TaskContractJson
import com.example.clawcode.core.contract.TaskContractStatus
import com.example.clawcode.core.contract.TaskPermissions
import com.example.clawcode.core.contract.TaskVerifier
import com.example.clawcode.core.contract.VerificationVerdict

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

private fun baseContract() = TaskContract(
    taskId = "task-115",
    projectId = "claw-android",
    requester = "Admin",
    goal = "Leer una entrada y producir un artefacto en staging",
    acceptanceCriteria = listOf("El artefacto existe", "El verificador lo acepta"),
    inputRefs = listOf("imports/entrada.txt"),
    agentId = "claw-android",
    modelId = "qwen2.5:0.5b",
    toolset = setOf("fs.read", "fs.write", "http.post"),
    permissions = TaskPermissions(
        allowedTools = setOf("fs.read", "fs.write", "http.post"),
        allowedNetworkHosts = setOf("127.0.0.1"),
        readPaths = setOf("imports"),
        writePaths = setOf("staging"),
        externalActionsAllowed = false
    ),
    budget = TaskBudget(maxIterations = 4, maxTokens = 2000, maxDurationSeconds = 120)
)

private fun TaskContract.withAcceptedVerification() = copy(
    outputRefs = listOf("staging/resultado.txt"),
    verifier = TaskVerifier(
        agentId = "verifier-independent",
        verdict = VerificationVerdict.ACCEPTED,
        evidenceRefs = listOf("staging/evidence.json")
    )
)

private fun awaitingContract(): TaskContract = baseContract().copy(
    approval = TaskApproval(required = true, status = ApprovalStatus.PENDING)
).transitionTo(TaskContractStatus.AWAITING_APPROVAL)

fun main() {
    println("=== TC-1: JSON compartido, snake_case y validación de entrada ===")
    val base = baseContract()
    val encoded = TaskContractJson.encode(base)
    check("los campos usan el contrato snake_case",
        encoded.contains("\"task_id\"") && encoded.contains("\"acceptance_criteria\"") &&
                encoded.contains("\"max_iterations\"") && encoded.contains("\"status\":\"queued\""),
        encoded.take(150))
    check("los nulos opcionales no se inventan en el JSON", !encoded.contains("rollback_ref"), "sin rollback_ref")
    check("el JSON vuelve al mismo contrato", TaskContractJson.decode(encoded) == base, "round-trip igual")
    val withUnknownField = encoded.dropLast(1) + ",\"future_field\":true}"
    check("una versión con campos futuros se ignora sin perder validación",
        TaskContractJson.decode(withUnknownField) == base, "unknown field tolerado")
    expectReject("task_id vacío se rechaza al decodificar", "task_id") {
        TaskContractJson.decode(encoded.replace("\"task_id\":\"task-115\"", "\"task_id\":\"\""))
    }
    expectReject("schema_version desconocido se rechaza", "schema_version") {
        TaskContractJson.decode(encoded.replace("\"schema_version\":1", "\"schema_version\":2"))
    }
    expectReject("goal vacío se rechaza", "goal es obligatorio") { base.copy(goal = "").validated() }
    expectReject("acceptance_criteria vacío se rechaza", "acceptance_criteria") {
        base.copy(acceptanceCriteria = emptyList()).validated()
    }
    expectReject("presupuesto cero se rechaza", "max_iterations") {
        base.copy(budget = base.budget.copy(maxIterations = 0)).validated()
    }
    expectReject("permissions no amplía toolset", "fuera de toolset") {
        base.copy(permissions = base.permissions.copy(allowedTools = setOf("shell"))).validated()
    }

    println()
    println("=== TC-2: permisos exactos, sin accept-all implícito ===")
    check("herramienta incluida y permitida", base.permitsTool("fs.read"), "fs.read=true")
    check("herramienta declarada pero no permitida queda fuera",
        !base.copy(permissions = base.permissions.copy(allowedTools = setOf("fs.read"))).permitsTool("http.post"),
        "http.post=false")
    check("herramienta desconocida queda fuera", !base.permitsTool("shell"), "shell=false")
    check("host loopback permitido", base.permitsNetworkHost("127.0.0.1"), "127.0.0.1=true")
    check("otro host no se permite por defecto", !base.permitsNetworkHost("example.com"), "example.com=false")

    println()
    println("=== TC-3: estados y éxito sólo con evidencia independiente ===")
    val running = base.transitionTo(TaskContractStatus.RUNNING)
    check("queued pasa a running sin aprobación requerida", running.status == TaskContractStatus.RUNNING, "running")
    expectReject("no se puede saltar queued -> succeeded", "Transición") {
        base.transitionTo(TaskContractStatus.SUCCEEDED)
    }
    expectReject("running sin salidas no puede tener éxito", "output_refs") {
        running.transitionTo(TaskContractStatus.SUCCEEDED)
    }
    expectReject("salidas sin verificador no pueden tener éxito", "verificador") {
        running.copy(outputRefs = listOf("staging/resultado.txt")).transitionTo(TaskContractStatus.SUCCEEDED)
    }
    expectReject("el ejecutor no se auto-certifica", "no puede verificarse") {
        running.withAcceptedVerification().copy(
            verifier = TaskVerifier(
                agentId = running.agentId,
                verdict = VerificationVerdict.ACCEPTED,
                evidenceRefs = listOf("staging/evidence.json")
            )
        ).transitionTo(TaskContractStatus.SUCCEEDED)
    }
    expectReject("veredicto sin evidencia no basta", "evidence_refs") {
        running.withAcceptedVerification().let { candidato ->
            candidato.copy(verifier = candidato.verifier?.copy(evidenceRefs = emptyList()))
        }.transitionTo(TaskContractStatus.SUCCEEDED)
    }
    val succeeded = running.withAcceptedVerification().transitionTo(TaskContractStatus.SUCCEEDED)
    check("salidas + verificador independiente + evidencia permiten succeeded",
        succeeded.status == TaskContractStatus.SUCCEEDED, "succeeded")
    expectReject("un estado terminal no puede reabrirse", "Transición") {
        succeeded.transitionTo(TaskContractStatus.RUNNING)
    }

    println()
    println("=== TC-4: aprobación humana obligatoria y rechazo cerrado ===")
    val pending = base.copy(approval = TaskApproval(required = true, status = ApprovalStatus.PENDING))
    expectReject("running con aprobación pendiente se rechaza", "aprobación") {
        pending.transitionTo(TaskContractStatus.RUNNING)
    }
    expectReject("no se puede construir running inválido directamente", "running exige") {
        pending.copy(status = TaskContractStatus.RUNNING).validated()
    }
    val awaiting = awaitingContract()
    check("queued puede esperar aprobación", awaiting.status == TaskContractStatus.AWAITING_APPROVAL, "awaiting_approval")
    val approved = awaiting.decideApproval(true, "Admin", "Autorizo la prueba acotada")
    check("aprobar reanuda la ejecución",
        approved.status == TaskContractStatus.RUNNING && approved.approval.status == ApprovalStatus.APPROVED,
        "running + approved")
    val rejected = awaitingContract().decideApproval(false, "Admin", "No autorizo la acción externa")
    check("rechazar cierra como failed",
        rejected.status == TaskContractStatus.FAILED && rejected.approval.status == ApprovalStatus.REJECTED,
        "failed + rejected")
    expectReject("una decisión necesita approver", "approver") {
        awaiting.decideApproval(true, "", "Falta responsable")
    }
    expectReject("awaiting_approval exige pending", "aprobación pendiente") {
        base.copy(
            status = TaskContractStatus.AWAITING_APPROVAL,
            approval = TaskApproval(required = true, status = ApprovalStatus.APPROVED, approver = "Admin")
        ).validated()
    }
    check("una tarea aprobada también necesita evidencia para succeeded",
        approved.withAcceptedVerification().transitionTo(TaskContractStatus.SUCCEEDED).status == TaskContractStatus.SUCCEEDED,
        "succeeded")

    println()
    println("=== TC-5: acciones externas con aprobación y rollback ===")
    expectReject("acción externa sin aprobación requerida se rechaza", "aprobación humana") {
        base.copy(
            permissions = base.permissions.copy(externalActionsAllowed = true),
            rollbackRef = "staging/snapshot.json"
        ).validated()
    }
    expectReject("acción externa sin rollback se rechaza", "rollback_ref") {
        base.copy(
            permissions = base.permissions.copy(externalActionsAllowed = true),
            approval = TaskApproval(required = true, status = ApprovalStatus.PENDING)
        ).validated()
    }
    val external = base.copy(
        permissions = base.permissions.copy(externalActionsAllowed = true),
        approval = TaskApproval(required = true, status = ApprovalStatus.PENDING),
        rollbackRef = "staging/snapshot.json"
    ).validated()
    check("acción externa con aprobación y rollback es válida",
        external.permissions.externalActionsAllowed && external.rollbackRef == "staging/snapshot.json",
        "approval requerido + rollback presente")

    println()
    if (failures == 0) println("RESULTADO TASK CONTRACT: TODAS LAS PRUEBAS PASARON")
    else println("RESULTADO TASK CONTRACT: $failures PRUEBA(S) FALLARON")
    if (failures != 0) kotlin.system.exitProcess(1)
}
