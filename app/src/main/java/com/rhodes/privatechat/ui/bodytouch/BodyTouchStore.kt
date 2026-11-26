package com.rhodes.privatechat.ui.bodytouch

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import com.rhodes.privatechat.shared.model.BodyTouchCodec
import com.rhodes.privatechat.shared.model.BodyTouchConfig
import com.rhodes.privatechat.shared.settings.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class BodyTouchStore(private val settings: SettingsRepository) {
    companion object { val revision = MutableStateFlow(0L) }
    fun read(id: String): BodyTouchConfig {
        val saved = settings.getString(BodyTouchCodec.key(id), "")
        return if (saved.isBlank()) BodyTouchCodec.defaultFor(id) else BodyTouchCodec.decode(saved)
    }
    fun save(id: String, config: BodyTouchConfig) {
        val encoded = BodyTouchCodec.encode(config)
        settings.putString(BodyTouchCodec.key(id), encoded)
        check(settings.getString(BodyTouchCodec.key(id), "") == encoded) { "体感保存失败" }
        revision.update { it + 1 }
    }
}

/** Copy before persisting; gallery permissions and original files are not durable assets. */
suspend fun importBodyTouchImage(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
    val dir = File(context.filesDir, "images").apply { mkdirs() }
    val file = File(dir, "touch_${UUID.randomUUID()}.img")
    try {
        context.contentResolver.openInputStream(uri)?.use { input ->
            file.outputStream().use { output ->
                val buffer = ByteArray(8192)
                var total = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    require(total <= 20 * 1024 * 1024) { "请选择20MB以内的图片" }
                    output.write(buffer, 0, n)
                }
            }
        } ?: error("无法读取图片")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "不支持的图片格式" }
        Uri.fromFile(file).toString()
    } catch (e: Exception) { file.delete(); throw e }
}
