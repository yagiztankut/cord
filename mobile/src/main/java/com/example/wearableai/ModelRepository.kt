package com.example.wearableai

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class ModelRepository(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _selectedModelPath = MutableStateFlow(prefs.getString(KEY_SELECTED_MODEL_PATH, null))
    val selectedModelPath: StateFlow<String?> = _selectedModelPath.asStateFlow()

    // Compatibility for selectedModelId
    val selectedModelId: StateFlow<String?> = _selectedModelPath.asStateFlow()

    private val _installedModelPaths = MutableStateFlow<Map<String, String>>(emptyMap())
    val installedModelPaths: StateFlow<Map<String, String>> = _installedModelPaths.asStateFlow()

    fun getSelectedModelPath(): String? = _selectedModelPath.value

    fun getSelectedModelId(): String? = _selectedModelPath.value

    fun setSelectedModelPath(path: String?) {
        prefs.edit().apply {
            if (path == null) remove(KEY_SELECTED_MODEL_PATH) else putString(KEY_SELECTED_MODEL_PATH, path)
            apply()
        }
        _selectedModelPath.value = path
    }

    fun setSelectedModelId(modelId: String?) {
        setSelectedModelPath(modelId)
    }

    fun getInstalledModelPath(modelId: String): String? = _selectedModelPath.value

    fun setInstalledModelPath(modelId: String, absolutePath: String?) {
        setSelectedModelPath(absolutePath)
    }

    fun isInstalled(modelId: String): Boolean = !getSelectedModelPath().isNullOrBlank()

    fun getInstalledPathsSnapshot(): Map<String, String> =
        _selectedModelPath.value?.let { mapOf("selected" to it) } ?: emptyMap()

    companion object {
        private const val PREFS_NAME = "wearableai_models"
        private const val KEY_SELECTED_MODEL_PATH = "selected_model_path"
    }
}
