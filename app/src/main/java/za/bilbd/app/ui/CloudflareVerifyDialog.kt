package za.bilbd.app.ui

import android.annotation.SuppressLint
import android.webkit.WebView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import za.bilbd.app.data.Cloudflare
import androidx.compose.material3.TextButton

/**
 * Cloudflare 人机验证的可见验证框。
 *
 * 为什么必须「可见」：Turnstile 在不可见的 WebView 里几乎总是转圈不过，
 * 放进真实可见的窗口后跟浏览器里一样，十几秒就能过。
 * 验证通过后 [Cloudflare] 会把这个框关掉，并把 cookie 交给后续请求。
 */
@Composable
fun CloudflareVerifyDialog(onOpenBrowser: () -> Unit = {}) {
    val need by Cloudflare.needVisibleVerify.collectAsStateWithLifecycle()
    if (!need) return

    Dialog(onDismissRequest = { Cloudflare.cancelVisibleVerify() }) {
        Column(
            Modifier
                .clip(RoundedCornerShape(22.dp))
                .background(MaterialTheme.colorScheme.surface)
                .padding(16.dp)
        ) {
            Text(
                text = "正在通过人机验证",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "biliboard.uk 启用了 Cloudflare 验证。等它自己转完就行；" +
                    "如果出现「确认你是人类」的勾选框，点一下。验证通过后这个框会自动关闭。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            AndroidView(
                modifier = Modifier.fillMaxWidth().height(430.dp),
                factory = { ctx ->
                    @SuppressLint("SetJavaScriptEnabled")
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        settings.userAgentString = Cloudflare.UA
                        Cloudflare.provideVisibleWebView(this)
                    }
                },
            )
            Spacer(Modifier.height(4.dp))
            TextButton(onClick = {
                Cloudflare.cancelVisibleVerify()
                onOpenBrowser()
            }) {
                Text("改用浏览器打开 biliboard.uk")
            }
        }
    }
}
