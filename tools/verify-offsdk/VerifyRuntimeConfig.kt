package verify

import android.app.Application
import android.content.FakePrefsDisk
import com.example.clawcode.core.repository.ModelRepository
import com.example.clawcode.core.storage.ModelRuntimeConfigStore
import java.io.File

/**
 * Persistencia de [com.example.clawcode.core.config.ModelRuntimeConfig] sin dispositivo:
 * se mide sobre el código real de la app, contra el `SharedPreferences` funcional del arnés.
 *
 * "Reiniciar la app" aquí es construir otro `ModelRepository` sobre otro `Application`: el disco de
 * preferencias es el mismo (`FakePrefsDisk` indexa por nombre de fichero), igual que en el proceso
 * real, donde las preferencias sobreviven al cierre.
 */
private var failures = 0

private fun check(nombre: String, condicion: Boolean, detalle: String) {
    if (condicion) println("  PASS  $nombre -> $detalle")
    else {
        failures++
        println("  FAIL  $nombre -> $detalle")
    }
}

private const val PREFS = ModelRuntimeConfigStore.PREFS_NAME

/** Raíz del repo: el arnés se puede lanzar desde tools/verify-offsdk o desde la raíz. */
private fun raizAppSrc(): File {
    var actual = File("").absoluteFile
    while (true) {
        val candidato = File(actual, "app/src/main/java/com/example/clawcode")
        if (candidato.isDirectory) return candidato
        actual = actual.parentFile ?: error("No se localiza app/src/main/java/com/example/clawcode")
    }
}

private fun reiniciarApp(): ModelRepository = ModelRepository(Application())

fun main() {
    println("=== MRC-1: instalación limpia -> los valores de fábrica, sin inventar nada ===")
    FakePrefsDisk.reset()
    val repo = ModelRepository(Application())
    val limpio = repo.runtimeConfig.value
    check("MRC-1a no hay modelo activo de fábrica", limpio.activeModelId.isEmpty(), "id='${limpio.activeModelId}'")
    check("MRC-1b el nombre declara que no hay modelo activo",
        limpio.activeModelName.contains("sin modelo activo"), limpio.activeModelName)
    check("MRC-1c temperatura de fábrica", limpio.temperature == 0.7f, "${limpio.temperature}")
    check("MRC-1d top_p de fábrica", limpio.topP == 0.9f, "${limpio.topP}")
    check("MRC-1e repeat_penalty de fábrica", limpio.repeatPenalty == 1.1f, "${limpio.repeatPenalty}")
    check("MRC-1f contexto de fábrica", limpio.contextLength == 8192, "${limpio.contextLength}")
    check("MRC-1g ahorro de batería apagado de fábrica", !limpio.powerSavingMode, "${limpio.powerSavingMode}")
    check("MRC-1h nada queda escrito antes de editar",
        FakePrefsDisk.snapshot(PREFS).isEmpty(), "claves=${FakePrefsDisk.snapshot(PREFS).keys}")

    println()
    println("=== MRC-2: updateRuntimeConfig() escribe en disco ===")
    repo.updateRuntimeConfig(
        systemPrompt = "SYSTEM PROMPT DE PRUEBA",
        temperature = 0.25f,
        topP = 0.55f,
        repeatPenalty = 1.35f,
        contextLength = 4096,
        powerSavingMode = true
    )
    val disco = FakePrefsDisk.snapshot(PREFS)
    println("    ---- CONTENIDO PERSISTIDO ----")
    disco.forEach { (k, v) -> println("    $k = $v") }
    check("MRC-2a system_prompt guardado", disco["system_prompt"] == "SYSTEM PROMPT DE PRUEBA", "${disco["system_prompt"]}")
    check("MRC-2b temperature guardada", disco["temperature"] == "0.25", "${disco["temperature"]}")
    check("MRC-2c top_p guardado", disco["top_p"] == "0.55", "${disco["top_p"]}")
    check("MRC-2d repeat_penalty guardada", disco["repeat_penalty"] == "1.35", "${disco["repeat_penalty"]}")
    check("MRC-2e context_length guardado", disco["context_length"] == "4096", "${disco["context_length"]}")
    check("MRC-2f power_saving_mode guardado", disco["power_saving_mode"] == true, "${disco["power_saving_mode"]}")

    println()
    println("=== MRC-3: reinicio simulado -> el nuevo repositorio lee lo persistido ===")
    val recuperado = reiniciarApp().runtimeConfig.value
    check("MRC-3a el system prompt sobrevive al reinicio",
        recuperado.systemPrompt == "SYSTEM PROMPT DE PRUEBA", recuperado.systemPrompt)
    check("MRC-3b la temperatura sobrevive al reinicio", recuperado.temperature == 0.25f, "${recuperado.temperature}")
    check("MRC-3c top_p sobrevive al reinicio", recuperado.topP == 0.55f, "${recuperado.topP}")
    check("MRC-3d repeat_penalty sobrevive al reinicio", recuperado.repeatPenalty == 1.35f, "${recuperado.repeatPenalty}")
    check("MRC-3e el contexto sobrevive al reinicio", recuperado.contextLength == 4096, "${recuperado.contextLength}")
    check("MRC-3f el ahorro de batería sobrevive al reinicio", recuperado.powerSavingMode, "${recuperado.powerSavingMode}")

    println()
    println("=== MRC-4: setActiveModel() persiste id, nombre y contexto del modelo ===")
    val modelo = repo.availableModels.value.first { it.id == "qwen-3.5-0.5b-gguf" }
    check("MRC-4a el modelo de prueba tiene un contexto propio, no el de fábrica",
        modelo.contextLength != 8192, "contexto=${modelo.contextLength}")
    repo.setActiveModel(modelo)
    val discoModelo = FakePrefsDisk.snapshot(PREFS)
    check("MRC-4b active_model_id guardado", discoModelo["active_model_id"] == modelo.id, "${discoModelo["active_model_id"]}")
    check("MRC-4c active_model_name guardado", discoModelo["active_model_name"] == modelo.name, "${discoModelo["active_model_name"]}")
    check("MRC-4d el contexto guardado pasa a ser el del modelo",
        discoModelo["context_length"] == modelo.contextLength.toString(), "${discoModelo["context_length"]}")
    val trasActivar = reiniciarApp().runtimeConfig.value
    check("MRC-4e el modelo activo sobrevive al reinicio", trasActivar.activeModelId == modelo.id, trasActivar.activeModelId)
    check("MRC-4f el nombre del modelo sobrevive al reinicio", trasActivar.activeModelName == modelo.name, trasActivar.activeModelName)
    check("MRC-4g el contexto del modelo sobrevive al reinicio",
        trasActivar.contextLength == modelo.contextLength, "${trasActivar.contextLength}")
    check("MRC-4h el resto de parámetros no se pierde al activar un modelo",
        trasActivar.systemPrompt == "SYSTEM PROMPT DE PRUEBA" && trasActivar.temperature == 0.25f,
        "prompt=${trasActivar.systemPrompt}; temperatura=${trasActivar.temperature}")

    println()
    println("=== MRC-5: deleteModel() del modelo activo limpia y persiste ===")
    val repoBorrador = reiniciarApp()
    repoBorrador.deleteModel(modelo.id)
    check("MRC-5a el id del modelo activo se limpia", repoBorrador.runtimeConfig.value.activeModelId.isEmpty(),
        "id='${repoBorrador.runtimeConfig.value.activeModelId}'")
    check("MRC-5b el nombre dice 'Sin modelo activo'",
        repoBorrador.runtimeConfig.value.activeModelName == "Sin modelo activo",
        repoBorrador.runtimeConfig.value.activeModelName)
    val discoBorrado = FakePrefsDisk.snapshot(PREFS)
    check("MRC-5c el id vacío queda escrito en disco", discoBorrado["active_model_id"] == "", "${discoBorrado["active_model_id"]}")
    val trasBorrar = reiniciarApp().runtimeConfig.value
    check("MRC-5d el borrado sobrevive al reinicio", trasBorrar.activeModelId.isEmpty(), "id='${trasBorrar.activeModelId}'")
    check("MRC-5e el nombre limpio sobrevive al reinicio",
        trasBorrar.activeModelName == "Sin modelo activo", trasBorrar.activeModelName)

    println()
    println("=== MRC-6: valores ilegibles en disco -> los valores de fábrica, no inventados ===")
    FakePrefsDisk.reset()
    FakePrefsDisk.open(PREFS).edit()
        .putString("temperature", "no-es-un-float")
        .putString("context_length", "no-es-un-int")
        .apply()
    val corrupto = reiniciarApp().runtimeConfig.value
    check("MRC-6a una temperatura ilegible cae al valor de fábrica", corrupto.temperature == 0.7f, "${corrupto.temperature}")
    check("MRC-6b un contexto ilegible cae al valor de fábrica", corrupto.contextLength == 8192, "${corrupto.contextLength}")
    check("MRC-6c los parámetros ausentes no se inventan",
        corrupto.topP == 0.9f && corrupto.repeatPenalty == 1.1f && !corrupto.powerSavingMode,
        "topP=${corrupto.topP}; penalty=${corrupto.repeatPenalty}; ahorro=${corrupto.powerSavingMode}")

    println()
    println("=== MRC-7: una actualización parcial conserva el resto y persiste el conjunto ===")
    FakePrefsDisk.reset()
    val repoParcial = ModelRepository(Application())
    repoParcial.updateRuntimeConfig(systemPrompt = "PROMPT A")
    repoParcial.updateRuntimeConfig(temperature = 0.33f)
    val parcial = repoParcial.runtimeConfig.value
    check("MRC-7a una actualización parcial conserva el prompt", parcial.systemPrompt == "PROMPT A", parcial.systemPrompt)
    check("MRC-7b una actualización parcial cambia la temperatura", parcial.temperature == 0.33f, "${parcial.temperature}")
    val discoParcial = FakePrefsDisk.snapshot(PREFS)
    check("MRC-7c el prompt anterior sigue en disco", discoParcial["system_prompt"] == "PROMPT A", "${discoParcial["system_prompt"]}")
    check("MRC-7d la temperatura nueva está en disco", discoParcial["temperature"] == "0.33", "${discoParcial["temperature"]}")
    val parcialReiniciado = reiniciarApp().runtimeConfig.value
    check("MRC-7e el estado combinado sobrevive al reinicio",
        parcialReiniciado.systemPrompt == "PROMPT A" && parcialReiniciado.temperature == 0.33f,
        "prompt=${parcialReiniciado.systemPrompt}; temperatura=${parcialReiniciado.temperature}")

    println()
    println("=== MRC-8: el código dice la verdad sobre lo que persiste ===")
    val fuenteConfig = File(raizAppSrc(), "core/config/ModelRuntimeConfig.kt").readText()
    val fuenteRepo = File(raizAppSrc(), "core/repository/ModelRepository.kt").readText()
    check("MRC-8a la documentación apunta al almacén que la persiste",
        fuenteConfig.contains("ModelRuntimeConfigStore"), "menciona ModelRuntimeConfigStore")
    check("MRC-8b la documentación ya no afirma que no se persiste",
        !fuenteConfig.contains("No se persiste") && !fuenteConfig.contains("sólo en la sesión"),
        "sin la afirmación contraria")
    val cuerpoUpdate = fuenteRepo.substringAfter("fun updateRuntimeConfig(").substringBefore("\n    }")
    check("MRC-8c updateRuntimeConfig() guarda en disco, no sólo en memoria",
        cuerpoUpdate.contains("runtimeConfigStore.save("), "guarda=${cuerpoUpdate.contains("runtimeConfigStore.save(")}")

    println()
    if (failures == 0) println("RESULTADO CONFIG DE MODELO: 0 FAIL")
    else println("RESULTADO CONFIG DE MODELO: $failures FAIL")
    if (failures != 0) kotlin.system.exitProcess(1)
}
