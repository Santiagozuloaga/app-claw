package com.example.clawcode.core.storage

import android.content.SharedPreferences
import com.example.clawcode.core.config.ModelRuntimeConfig

class ModelRuntimeConfigStore(private val prefs: SharedPreferences) {

    fun load(): ModelRuntimeConfig {
        val defaults = ModelRuntimeConfig()
        return ModelRuntimeConfig(
            activeModelId = prefs.getString(KEY_ACTIVE_MODEL_ID, defaults.activeModelId)
                ?: defaults.activeModelId,
            activeModelName = prefs.getString(KEY_ACTIVE_MODEL_NAME, defaults.activeModelName)
                ?: defaults.activeModelName,
            systemPrompt = prefs.getString(KEY_SYSTEM_PROMPT, defaults.systemPrompt)
                ?: defaults.systemPrompt,
            temperature = prefs.getString(KEY_TEMPERATURE, null)?.toFloatOrNull()
                ?: defaults.temperature,
            topP = prefs.getString(KEY_TOP_P, null)?.toFloatOrNull() ?: defaults.topP,
            repeatPenalty = prefs.getString(KEY_REPEAT_PENALTY, null)?.toFloatOrNull()
                ?: defaults.repeatPenalty,
            contextLength = prefs.getString(KEY_CONTEXT_LENGTH, null)?.toIntOrNull()
                ?: defaults.contextLength,
            powerSavingMode = prefs.getBoolean(KEY_POWER_SAVING, defaults.powerSavingMode)
        )
    }

    fun save(config: ModelRuntimeConfig) {
        prefs.edit()
            .putString(KEY_ACTIVE_MODEL_ID, config.activeModelId)
            .putString(KEY_ACTIVE_MODEL_NAME, config.activeModelName)
            .putString(KEY_SYSTEM_PROMPT, config.systemPrompt)
            .putString(KEY_TEMPERATURE, config.temperature.toString())
            .putString(KEY_TOP_P, config.topP.toString())
            .putString(KEY_REPEAT_PENALTY, config.repeatPenalty.toString())
            .putString(KEY_CONTEXT_LENGTH, config.contextLength.toString())
            .putBoolean(KEY_POWER_SAVING, config.powerSavingMode)
            .apply()
    }

    companion object {
        const val PREFS_NAME = "claw_model_runtime_config"
        private const val KEY_ACTIVE_MODEL_ID = "active_model_id"
        private const val KEY_ACTIVE_MODEL_NAME = "active_model_name"
        private const val KEY_SYSTEM_PROMPT = "system_prompt"
        private const val KEY_TEMPERATURE = "temperature"
        private const val KEY_TOP_P = "top_p"
        private const val KEY_REPEAT_PENALTY = "repeat_penalty"
        private const val KEY_CONTEXT_LENGTH = "context_length"
        private const val KEY_POWER_SAVING = "power_saving_mode"
    }
}
