package com.rhodes.privatechat.ui.chat.component

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rhodes.privatechat.shared.model.HeartbeatReading
import com.rhodes.privatechat.ui.theme.*

@Composable
internal fun ChatStatusDialog(
    details: ChatStatusDetails?,
    reading: HeartbeatReading?,
    animated: Boolean,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ElevatedSurface,
        shape = RoundedCornerShape(24.dp),
        title = { Text("角色状态", color = TextPrimary, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                StatusField("情绪", details?.emotion.orEmpty())
                StatusField("位置", details?.location.orEmpty())
                StatusField("状态", details?.activity.orEmpty())
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("心跳", color = TextTertiary, fontSize = 12.sp)
                    Text(reading?.let { "${it.level}级" } ?: "未确认", color = TextPrimary, fontSize = 16.sp)
                    HeartbeatIndicator(reading, animated, Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭", color = Primary) } },
    )
}

@Composable
private fun StatusField(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(label, color = TextTertiary, fontSize = 12.sp)
        Text(value.ifBlank { "未确认" }, color = TextPrimary, fontSize = 16.sp)
    }
}
