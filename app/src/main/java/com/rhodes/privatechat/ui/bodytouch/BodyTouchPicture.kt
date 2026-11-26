package com.rhodes.privatechat.ui.bodytouch

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import com.rhodes.privatechat.ui.theme.*

/** Children share the actual fitted image rectangle, never the surrounding letterbox. */
@Composable
internal fun BodyTouchPicture(uri: String, modifier: Modifier = Modifier,
    content: @Composable BoxWithConstraintsScope.() -> Unit) {
    var ratio by remember(uri) { mutableFloatStateOf(1f) }
    var ready by remember(uri) { mutableStateOf(false) }
    var failed by remember(uri) { mutableStateOf(false) }
    BoxWithConstraints(modifier.background(Card), contentAlignment = Alignment.Center) {
        if (uri.isBlank()) {
            Text("未上传立绘", color = TextTertiary)
        } else {
            val w = minOf(maxWidth, maxHeight * ratio)
            val h = w / ratio
            BoxWithConstraints(Modifier.width(w).height(h)) {
                AsyncImage(model = uri, contentDescription = null, contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                    onSuccess = { result ->
                        val image = result.result.image
                        if (image.height > 0 && image.width > 0) ratio = image.width.toFloat() / image.height
                        ready = true; failed = false
                    },
                    onError = { failed = true; ready = false })
                if (ready) content()
                if (failed) Text("图片无法读取，请重新上传", color = TextTertiary, modifier = Modifier.align(Alignment.Center))
            }
        }
    }
}
