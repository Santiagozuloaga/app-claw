package com.example.clawcode.core.mission

import com.example.clawcode.core.contract.TaskContract
import com.example.clawcode.engine.MobileActionEngine
import com.example.clawcode.engine.OllamaChatRequest
import com.example.clawcode.engine.ProveedorInferencia
import java.io.File

/**
 * Vocabulario cerrado de criterios que la app sabe MEDIR. Un contrato de misión sólo es
 * ejecutable si sus `acceptance_criteria` usan estas claves: un criterio en lenguaje libre no se
 * puede comprobar, y el orquestador no publica veredicto sin evidencia.
 */
enum class CriterioMision(val clave: String) {
    /** La acción del sistema terminó en OK, medido en el artefacto. */
    ACCION_EJECUTADA("accion_ejecutada"),

    /** El artefacto existe y tiene bytes en disco. */
    ARTEFACTO_ESCRITO("artefacto_escrito"),

    /** El texto del modelo llegó al artefacto que se verifica. */
    PLAN_DEL_MODELO_EN_EL_ARTEFACTO("plan_del_modelo_en_el_artefacto");

    companion object {
        val CLAVES: List<String> = entries.map { it.clave }

        fun de(clave: String): CriterioMision? =
            entries.firstOrNull { it.clave == clave.trim().lowercase() }
    }
}

/**
 * Proveedor de misión sobre el runtime real de la app (Ollama, SAGE o compatible OpenAI).
 * No inventa texto: si el runtime no responde, la misión falla con ese motivo.
 */
class ProveedorMisionInferencia(
    private val cliente: ProveedorInferencia,
    override val host: String,
    private val modelo: String,
    private val maxTokens: Int = 512
) : MissionProvider {

    override suspend fun complete(contract: TaskContract): MissionProviderReply {
        val peticion = OllamaChatRequest(
            hostUrl = host,
            model = modelo,
            systemPrompt = "Eres el proveedor de una misión con contrato. Resume el objetivo en una frase " +
                "y no inventes acciones que no se hayan ejecutado.",
            history = emptyList(),
            userText = "Objetivo de la misión: \"${contract.goal}\"\n" +
                "Criterios de aceptación: ${contract.acceptanceCriteria.joinToString(", ")}",
            temperature = 0.2f,
            topP = 0.9f,
            stopTokens = emptyList(),
            maxTokens = maxTokens
        )
        val reply = cliente.chat(peticion, null).getOrElse { error ->
            throw IllegalStateException("el runtime '${cliente.nombre}' no respondió: ${error.message}")
        }
        if (reply.text.isBlank()) {
            throw IllegalStateException("el runtime '${cliente.nombre}' respondió sin texto")
        }
        return MissionProviderReply(reply.text, cliente.nombre)
    }
}

/**
 * Trabajador de misión: traduce el objetivo a una acción del sistema, la ejecuta y deja el
 * resultado medido en el artefacto declarado por el contrato. Si la acción falla, el artefacto lo
 * dice (`estado_accion=FALLO`) y el verificador lo rechaza; no se maquilla el resultado.
 */
class TrabajadorMisionAccion(
    private val motor: MobileActionEngine?,
    override val tool: String = HERRAMIENTA
) : MissionWorker {

    override fun run(
        contract: TaskContract,
        providerText: String,
        stagingDir: File
    ): MissionWorkerResult {
        if (motor == null) {
            return MissionWorkerResult(false, "", "esta ruta no recibió el motor de acciones del sistema")
        }
        if (!contract.permissions.externalActionsAllowed) {
            return MissionWorkerResult(
                false,
                "",
                "el contrato no autoriza acciones externas (permissions.external_actions_allowed=false)"
            )
        }
        val ref = contract.outputRefs.firstOrNull()
            ?: return MissionWorkerResult(false, "", "el contrato no declara output_refs")
        val (accion, params) = motor.parseNaturalLanguageToFunctionCall(contract.goal)
        if (accion.isBlank()) {
            return MissionWorkerResult(false, ref, "el objetivo no se tradujo a ninguna acción del catálogo")
        }
        val (ok, detalle) = motor.executeActionIntent(accion, params)
        val texto = buildString {
            appendLine("accion=$accion")
            appendLine("params=$params")
            appendLine("estado_accion=${if (ok) "OK" else "FALLO"}")
            appendLine("resultado=$detalle")
            appendLine("plan_del_modelo=$providerText")
        }
        try {
            val root = stagingDir.canonicalFile
            val destino = File(root, ref).canonicalFile
            require(destino.path.startsWith(root.path + File.separator)) {
                "la salida se sale de staging"
            }
            destino.parentFile?.mkdirs()
            destino.writeText(texto, Charsets.UTF_8)
        } catch (e: Exception) {
            return MissionWorkerResult(false, ref, "no se pudo escribir el artefacto: ${e.message}")
        }
        return MissionWorkerResult(true, ref, texto)
    }

    companion object {
        const val HERRAMIENTA = "mobile_action"
    }
}
