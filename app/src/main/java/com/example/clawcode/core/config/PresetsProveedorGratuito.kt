package com.example.clawcode.core.config

import com.example.clawcode.data.model.OllamaConfig
import com.example.clawcode.engine.mismoOrigenHttp

/**
 * Proveedores con tier gratuito que la app puede usar por HTTP compatible con OpenAI.
 *
 * Qué es un preset: host base, modelo de ejemplo y una nota con las condiciones del tier. NO es
 * una credencial, NO comprueba la cuota y NO afirma que hoy respondan: la app no puede medir los
 * límites de un proveedor externo, así que el preset sólo evita que haya que escribir la URL a
 * mano. La clave la pone el usuario en su cuenta del proveedor.
 *
 * Por qué no está Cloudflare Workers AI: su API no es compatible con OpenAI (habla
 * `POST /{modelo}/ai` con su propia cabecera), así que necesitaría otro cliente. Por qué no está
 * Mistral: su API pide recarga, así que un preset sin coste real no sería cierto.
 */
data class PresetProveedor(
    val id: String,
    val nombre: String,
    val nombreCorto: String,
    /** Base del endpoint: sin `/v1` salvo que el proveedor ya versione su ruta (Gemini). */
    val hostUrl: String,
    /** Modelo de ejemplo. El catálogo real se ve en `/models` con la clave del usuario. */
    val modeloSugerido: String,
    /** Pista para el usuario: así empieza su clave. No se valida ni se guarda aquí. */
    val prefijoClave: String,
    /** Condiciones del tier gratuito, con lo que la app NO puede comprobar. */
    val nota: String
)

/** Lo que el formulario de Ajustes hace al pulsar un preset. */
data class AplicacionPreset(
    val hostUrl: String,
    val modelName: String,
    val proveedor: String,
    /** true = la clave del formulario era de otro host y se ha retirado del campo. */
    val claveRetirada: Boolean,
    val aviso: String
)

object PresetsProveedorGratuito {

    val GEMINI = PresetProveedor(
        id = "gemini",
        nombre = "Gemini (Google AI Studio)",
        nombreCorto = "Gemini",
        hostUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
        modeloSugerido = "gemini-2.5-flash",
        prefijoClave = "AIza",
        nota = "Tier gratuito sin tarjeta y sin límite de gasto: si se agota la cuota responde 429, " +
            "no cobra. Los límites por modelo (requests/min, tokens/min, requests/día) sólo están en " +
            "el panel de AI Studio; la app no comprueba esta cuota."
    )

    val NVIDIA = PresetProveedor(
        id = "nvidia",
        nombre = "NVIDIA NIM (build.nvidia.com)",
        nombreCorto = "NVIDIA",
        hostUrl = "https://integrate.api.nvidia.com",
        modeloSugerido = "meta/llama-3.1-8b-instruct",
        prefijoClave = "nvapi-",
        nota = "Gratis para prototipado con el Developer Program. Los créditos y los límites por " +
            "modelo no se publican de forma uniforme y han cambiado durante 2026; la app no comprueba " +
            "ni los créditos ni el RPM."
    )

    val GROQ = PresetProveedor(
        id = "groq",
        nombre = "Groq (console.groq.com)",
        nombreCorto = "Groq",
        hostUrl = "https://api.groq.com/openai",
        modeloSugerido = "llama-3.1-8b-instant",
        prefijoClave = "gsk_",
        nota = "Sin tarjeta, con límites por modelo y por día que se han recortado varias veces en " +
            "2026. Al agotar la cuota responde 429; la app no comprueba esta cuota ni qué modelos " +
            "siguen disponibles en tu cuenta."
    )

    val OPENROUTER = PresetProveedor(
        id = "openrouter",
        nombre = "OpenRouter (openrouter.ai)",
        nombreCorto = "OpenRouter",
        hostUrl = "https://openrouter.ai/api",
        modeloSugerido = "meta-llama/llama-3.3-70b-instruct:free",
        prefijoClave = "sk-or-v1-",
        nota = "Los modelos marcados ':free' tienen un cupo diario muy bajo y OpenRouter enruta a " +
            "proveedores de pago: revisa el precio del modelo que elijas. La app no comprueba el " +
            "cupo ni el coste de cada turno."
    )

    val TODOS: List<PresetProveedor> = listOf(GEMINI, NVIDIA, GROQ, OPENROUTER)

    fun de(id: String): PresetProveedor? = TODOS.firstOrNull { it.id == id.trim().lowercase() }

    /**
     * Aplica un preset al formulario. No toca la clave salvo que el host cambie de origen: una
     * credencial pertenece a su proveedor, y reenviar la de Gemini a NVIDIA sería filtrarla.
     */
    fun aplicar(
        preset: PresetProveedor,
        hostActual: String,
        modelActual: String,
        claveActual: String
    ): AplicacionPreset {
        val cambiaOrigen = !mismoOrigenHttp(hostActual, preset.hostUrl)
        val claveRetirada = cambiaOrigen && claveActual.isNotBlank()
        val aviso = buildString {
            append("Preset ${preset.nombre}: host y modelo rellenados, conexión no comprobada. ")
            append("Tu clave en este proveedor empieza por '${preset.prefijoClave}'. ")
            append(preset.nota)
            if (claveRetirada) {
                append(" La clave que estaba en el formulario era de otro host: se ha retirado del " +
                    "campo; escribe la de este proveedor.")
            }
        }
        return AplicacionPreset(
            hostUrl = preset.hostUrl,
            modelName = preset.modeloSugerido,
            proveedor = OllamaConfig.PROVEEDOR_OPENAI,
            claveRetirada = claveRetirada,
            aviso = aviso
        )
    }
}
