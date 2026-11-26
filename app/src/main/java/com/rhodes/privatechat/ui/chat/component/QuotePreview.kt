package com.rhodes.privatechat.ui.chat.component

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rhodes.privatechat.shared.model.MessageQuote
import com.rhodes.privatechat.ui.theme.*

@Composable
fun QuotePreview(quote: MessageQuote, onCancel: (() -> Unit)? = null) {
    var expanded by remember(quote) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(vertical=4.dp).clip(RoundedCornerShape(8.dp))
        .background(InputBg).clickable { expanded=true }.padding(8.dp)) {
        Box(Modifier.width(3.dp).height(40.dp).background(Primary))
        Column(Modifier.weight(1f).padding(start=8.dp)) {
            Text("引用 · ${quote.senderName}", color=Primary, fontSize=12.sp, fontWeight=FontWeight.SemiBold, maxLines=1, overflow=TextOverflow.Ellipsis)
            Text(quote.text, color=TextSecondary, fontSize=12.sp, maxLines=if(onCancel==null) 3 else 2, overflow=TextOverflow.Ellipsis)
        }
        if(onCancel!=null) TextButton(onClick=onCancel, contentPadding=PaddingValues(0.dp), modifier=Modifier.size(40.dp)) { Text("取消",fontSize=12.sp) }
    }
    if(expanded) AlertDialog(onDismissRequest={expanded=false},
        title={Text("引用 · ${quote.senderName}")},
        text={ androidx.compose.foundation.lazy.LazyColumn { item { Text(quote.text) } } },
        confirmButton={TextButton(onClick={expanded=false}) {Text("关闭")}})
}
