package com.example.clawcode.core.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
enum class TaskContractStatus {
    @SerialName("queued") QUEUED,
    @SerialName("running") RUNNING,
    @SerialName("awaiting_approval") AWAITING_APPROVAL,
    @SerialName("succeeded") SUCCEEDED,
    @SerialName("failed") FAILED,
    @SerialName("cancelled") CANCELLED
}

@Serializable
enum class ApprovalStatus {
    @SerialName("not_required") NOT_REQUIRED,
    @SerialName("pending") PENDING,
    @SerialName("approved") APPROVED,
    @SerialName("rejected") REJECTED
}

@Serializable
enum class VerificationVerdict {
    @SerialName("pending") PENDING,
    @SerialName("accepted") ACCEPTED,
    @SerialName("rejected") REJECTED
}

@Serializable
data class TaskPermissions(
    @SerialName("allowed_tools") val allowedTools: Set<String> = emptySet(),
    @SerialName("allowed_network_hosts") val allowedNetworkHosts: Set<String> = emptySet(),
    @SerialName("read_paths") val readPaths: Set<String> = emptySet(),
    @SerialName("write_paths") val writePaths: Set<String> = emptySet(),
    @SerialName("external_actions_allowed") val externalActionsAllowed: Boolean = false
)

@Serializable
data class TaskBudget(
    @SerialName("max_iterations") val maxIterations: Int,
    @SerialName("max_tokens") val maxTokens: Int,
    @SerialName("max_duration_seconds") val maxDurationSeconds: Long,
    @SerialName("warning_percent") val warningPercent: Int = 80
)

@Serializable
data class TaskApproval(
    val required: Boolean = false,
    val status: ApprovalStatus = ApprovalStatus.NOT_REQUIRED,
    val approver: String? = null,
    val reason: String? = null
)

@Serializable
data class TaskError(
    val code: String,
    val message: String,
    val retryable: Boolean = false
)

@Serializable
data class TaskVerifier(
    @SerialName("agent_id") val agentId: String,
    val verdict: VerificationVerdict = VerificationVerdict.PENDING,
    @SerialName("evidence_refs") val evidenceRefs: List<String> = emptyList()
)

@Serializable
data class TaskContract(
    @SerialName("schema_version") val schemaVersion: Int = 1,
    @SerialName("task_id") val taskId: String,
    @SerialName("project_id") val projectId: String,
    val requester: String,
    val goal: String,
    @SerialName("acceptance_criteria") val acceptanceCriteria: List<String>,
    @SerialName("input_refs") val inputRefs: List<String> = emptyList(),
    @SerialName("agent_id") val agentId: String,
    @SerialName("model_id") val modelId: String,
    val toolset: Set<String> = emptySet(),
    val permissions: TaskPermissions = TaskPermissions(),
    val budget: TaskBudget,
    val status: TaskContractStatus = TaskContractStatus.QUEUED,
    @SerialName("output_refs") val outputRefs: List<String> = emptyList(),
    val logs: List<String> = emptyList(),
    val errors: List<TaskError> = emptyList(),
    val approval: TaskApproval = TaskApproval(),
    val verifier: TaskVerifier? = null,
    @SerialName("rollback_ref") val rollbackRef: String? = null
) {
    fun validated(): TaskContract {
        require(schemaVersion == 1) { "schema_version no soportado: $schemaVersion" }
        require(taskId.isNotBlank()) { "task_id es obligatorio" }
        require(projectId.isNotBlank()) { "project_id es obligatorio" }
        require(requester.isNotBlank()) { "requester es obligatorio" }
        require(goal.isNotBlank()) { "goal es obligatorio" }
        require(agentId.isNotBlank()) { "agent_id es obligatorio" }
        require(modelId.isNotBlank()) { "model_id es obligatorio" }
        require(acceptanceCriteria.isNotEmpty() && acceptanceCriteria.all { it.isNotBlank() }) {
            "acceptance_criteria necesita al menos un criterio no vacío"
        }
        require(toolset.all { it.isNotBlank() }) { "toolset contiene una herramienta vacía" }
        require(permissions.allowedTools.all { it.isNotBlank() }) { "permissions contiene una herramienta vacía" }
        require(permissions.allowedNetworkHosts.all { it.isNotBlank() }) { "permissions contiene un host vacío" }
        require(permissions.readPaths.all { it.isNotBlank() } && permissions.writePaths.all { it.isNotBlank() }) {
            "permissions contiene una ruta vacía"
        }
        require(rollbackRef == null || rollbackRef.isNotBlank()) { "rollback_ref no puede estar vacío" }
        require(!permissions.externalActionsAllowed || approval.required) {
            "Las acciones externas exigen aprobación humana"
        }
        require(!permissions.externalActionsAllowed || !rollbackRef.isNullOrBlank()) {
            "Las acciones externas exigen rollback_ref"
        }
        require(permissions.allowedTools.all { it in toolset }) {
            "permissions no puede autorizar herramientas fuera de toolset"
        }
        require(inputRefs.all { it.isNotBlank() } && outputRefs.all { it.isNotBlank() }) {
            "Las referencias de entrada y salida no pueden estar vacías"
        }
        require(verifier == null || verifier.agentId.isNotBlank()) { "verifier.agent_id es obligatorio" }
        require(verifier == null || verifier.evidenceRefs.all { it.isNotBlank() }) {
            "evidence_refs contiene una referencia vacía"
        }
        require(budget.maxIterations > 0) { "max_iterations debe ser positivo" }
        require(budget.maxTokens > 0) { "max_tokens debe ser positivo" }
        require(budget.maxDurationSeconds > 0) { "max_duration_seconds debe ser positivo" }
        require(budget.warningPercent in 1..100) { "warning_percent debe estar entre 1 y 100" }
        require(approval.status != ApprovalStatus.APPROVED || !approval.approver.isNullOrBlank()) {
            "Una aprobación necesita approver"
        }
        require(approval.required || approval.status == ApprovalStatus.NOT_REQUIRED) {
            "Una aprobación no requerida no puede estar pendiente ni decidida"
        }
        require(!approval.required || approval.status != ApprovalStatus.NOT_REQUIRED) {
            "Una aprobación requerida no puede tener estado not_required"
        }
        require(status != TaskContractStatus.AWAITING_APPROVAL ||
                (approval.required && approval.status == ApprovalStatus.PENDING)) {
            "awaiting_approval exige una aprobación pendiente"
        }
        require(status != TaskContractStatus.RUNNING ||
                !approval.required || approval.status == ApprovalStatus.APPROVED) {
            "running exige una aprobación previa cuando approval.required=true"
        }
        if (status == TaskContractStatus.SUCCEEDED) {
            require(!approval.required || approval.status == ApprovalStatus.APPROVED) {
                "succeeded exige una aprobación previa cuando approval.required=true"
            }
            require(outputRefs.isNotEmpty()) { "succeeded exige output_refs" }
            require(verifier?.verdict == VerificationVerdict.ACCEPTED) {
                "succeeded exige un verificador que aceptó el resultado"
            }
            require(verifier.agentId != agentId) {
                "El ejecutor no puede verificarse a sí mismo"
            }
            require(verifier.evidenceRefs.isNotEmpty()) { "El veredicto necesita evidence_refs" }
        }
        return this
    }

    fun transitionTo(target: TaskContractStatus): TaskContract {
        val allowed = when (status) {
            TaskContractStatus.QUEUED -> setOf(
                TaskContractStatus.RUNNING,
                TaskContractStatus.AWAITING_APPROVAL,
                TaskContractStatus.CANCELLED
            )
            TaskContractStatus.RUNNING -> setOf(
                TaskContractStatus.AWAITING_APPROVAL,
                TaskContractStatus.SUCCEEDED,
                TaskContractStatus.FAILED,
                TaskContractStatus.CANCELLED
            )
            TaskContractStatus.AWAITING_APPROVAL -> setOf(
                TaskContractStatus.RUNNING,
                TaskContractStatus.FAILED,
                TaskContractStatus.CANCELLED
            )
            TaskContractStatus.SUCCEEDED,
            TaskContractStatus.FAILED,
            TaskContractStatus.CANCELLED -> emptySet()
        }
        require(target in allowed) { "Transición no permitida: $status -> $target" }
        when (target) {
            TaskContractStatus.RUNNING -> require(!approval.required || approval.status == ApprovalStatus.APPROVED) {
                "La ejecución necesita aprobación humana"
            }
            TaskContractStatus.AWAITING_APPROVAL -> require(approval.required &&
                    approval.status == ApprovalStatus.PENDING) {
                "awaiting_approval exige approval.pending"
            }
            TaskContractStatus.SUCCEEDED -> Unit
            TaskContractStatus.FAILED,
            TaskContractStatus.CANCELLED -> Unit
            TaskContractStatus.QUEUED -> error("No se puede volver a queued")
        }
        return copy(status = target).validated()
    }

    fun decideApproval(approved: Boolean, approver: String, reason: String): TaskContract {
        require(approval.required && approval.status == ApprovalStatus.PENDING) {
            "No hay una aprobación pendiente"
        }
        require(approver.isNotBlank()) { "approver es obligatorio" }
        require(reason.isNotBlank()) { "La decisión necesita una razón" }
        val decidido = copy(
            approval = approval.copy(
                status = if (approved) ApprovalStatus.APPROVED else ApprovalStatus.REJECTED,
                approver = approver,
                reason = reason
            )
        )
        return when {
            status != TaskContractStatus.AWAITING_APPROVAL -> decidido.validated()
            approved -> decidido.copy(status = TaskContractStatus.RUNNING).validated()
            else -> decidido.copy(status = TaskContractStatus.FAILED).validated()
        }
    }

    fun permitsTool(tool: String): Boolean = tool in toolset && tool in permissions.allowedTools

    fun permitsNetworkHost(host: String): Boolean = host in permissions.allowedNetworkHosts
}

object TaskContractJson {
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
    }

    fun encode(contract: TaskContract): String =
        json.encodeToString(TaskContract.serializer(), contract.validated())

    fun decode(value: String): TaskContract =
        json.decodeFromString(TaskContract.serializer(), value).validated()
}
