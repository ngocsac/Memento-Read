package com.example.data.storage

import android.content.Context
import com.example.data.model.ScanEnhanceMode

/**
 * Cấu hình quét sách mặc định được lưu bền vững trên thiết bị:
 * - Chụp thủ công (isAutoCapture = false)
 * - Chuẩn khổ A4 (normalizeA4 = true)
 * - Bộ lọc Siêu nét (enhanceMode = SHARP_DOC)
 * - Tự động làm phẳng & khử bóng (autoFlattenShadowRemoval = true)
 */
data class ScannerConfig(
    val isAutoCapture: Boolean = DEFAULT_AUTO_CAPTURE,
    val normalizeA4: Boolean = DEFAULT_NORMALIZE_A4,
    val enhanceMode: ScanEnhanceMode = DEFAULT_ENHANCE_MODE,
    val autoFlattenShadowRemoval: Boolean = DEFAULT_AUTO_FLATTEN_SHADOW_REMOVAL
) {
    companion object {
        const val DEFAULT_AUTO_CAPTURE = false
        const val DEFAULT_NORMALIZE_A4 = true
        val DEFAULT_ENHANCE_MODE: ScanEnhanceMode = ScanEnhanceMode.SHARP_DOC
        const val DEFAULT_AUTO_FLATTEN_SHADOW_REMOVAL = true
    }
}

interface ScannerPreferences {
    fun load(): ScannerConfig
    fun save(config: ScannerConfig)
}

class SharedPreferencesScannerPreferences(
    context: Context
) : ScannerPreferences {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(): ScannerConfig {
        if (!prefs.getBoolean(KEY_INITIALIZED, false)) {
            val defaults = ScannerConfig()
            save(defaults)
            return defaults
        }

        val modeName = prefs.getString(KEY_ENHANCE_MODE, ScannerConfig.DEFAULT_ENHANCE_MODE.name)
        val enhanceMode = runCatching {
            ScanEnhanceMode.valueOf(modeName ?: ScannerConfig.DEFAULT_ENHANCE_MODE.name)
        }.getOrDefault(ScannerConfig.DEFAULT_ENHANCE_MODE)

        return ScannerConfig(
            isAutoCapture = prefs.getBoolean(KEY_AUTO_CAPTURE, ScannerConfig.DEFAULT_AUTO_CAPTURE),
            normalizeA4 = prefs.getBoolean(KEY_NORMALIZE_A4, ScannerConfig.DEFAULT_NORMALIZE_A4),
            enhanceMode = enhanceMode,
            autoFlattenShadowRemoval = prefs.getBoolean(
                KEY_AUTO_FLATTEN_SHADOW_REMOVAL,
                ScannerConfig.DEFAULT_AUTO_FLATTEN_SHADOW_REMOVAL
            )
        )
    }

    override fun save(config: ScannerConfig) {
        prefs.edit()
            .putBoolean(KEY_INITIALIZED, true)
            .putBoolean(KEY_AUTO_CAPTURE, config.isAutoCapture)
            .putBoolean(KEY_NORMALIZE_A4, config.normalizeA4)
            .putString(KEY_ENHANCE_MODE, config.enhanceMode.name)
            .putBoolean(KEY_AUTO_FLATTEN_SHADOW_REMOVAL, config.autoFlattenShadowRemoval)
            .apply()
    }

    companion object {
        const val PREFS_NAME = "memento_scanner_prefs"
        private const val KEY_INITIALIZED = "initialized"
        private const val KEY_AUTO_CAPTURE = "is_auto_capture"
        private const val KEY_NORMALIZE_A4 = "normalize_a4"
        private const val KEY_ENHANCE_MODE = "enhance_mode"
        private const val KEY_AUTO_FLATTEN_SHADOW_REMOVAL = "auto_flatten_shadow_removal"
    }
}

class InMemoryScannerPreferences(
    initial: ScannerConfig = ScannerConfig()
) : ScannerPreferences {
    private var current: ScannerConfig = initial
    override fun load(): ScannerConfig = current
    override fun save(config: ScannerConfig) {
        current = config
    }
}
