package com.rhodes.privatechat.shared.modelgateway

import com.rhodes.privatechat.shared.network.ModelCapabilities
import com.rhodes.privatechat.shared.network.providers
import com.rhodes.privatechat.shared.settings.SettingsRepository

data class VisionConfiguration(val provider: String, val endpoint: String, val apiKey: String, val model: String) {
    val configured: Boolean get() = endpoint.isNotBlank() && apiKey.isNotBlank() && model.isNotBlank()
}

fun resolveVisionConfiguration(
    mode: String, chatProvider: String, chatModel: String, chatKey: String,
    visionProvider: String, visionEndpoint: String, visionKey: String, visionModel: String,
): VisionConfiguration = if (mode == "auto") {
    if (ModelCapabilities.supportsImages(chatProvider, chatModel)) {
        VisionConfiguration(chatProvider, providers[chatProvider]?.baseUrl.orEmpty(), chatKey, chatModel)
    } else VisionConfiguration(chatProvider, "", "", "")
} else VisionConfiguration(visionProvider, visionEndpoint, visionKey.ifBlank { chatKey }, visionModel)

fun SettingsRepository.effectiveVisionConfiguration(): VisionConfiguration {
    return resolveVisionConfiguration(
    visionMode, provider, modelName, apiKey, visionProvider, visionBaseUrl, visionApiKey, visionModelName
)
}

fun SettingsRepository.hasVisionConfiguration(): Boolean = effectiveVisionConfiguration().configured

/** Keep image pickers and send-time validation consistent with the settings preview. */
fun SettingsRepository.visionConfigurationError(): String? {
    if (hasVisionConfiguration()) return null
    return if (visionMode == "auto") {
        when {
            apiKey.isBlank() || modelName.isBlank() -> "自动识图需要完整的对话模型配置，请在模型设置中填写对话模型名和密钥。"
            !ModelCapabilities.supportsImages(provider, modelName) -> "当前对话型号尚未适配自动识图，请在模型设置中选择已适配的型号，或切换为独立识图配置。"
            else -> "无法解析自动识图接口，请检查模型设置中的对话服务商，或切换为独立识图配置。"
        }
    } else "图片聊天需要先设置识图模型，请在模型设置中填写识图地址、模型名和密钥。"
}
