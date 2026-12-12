package za.bilbd.app.data

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.view.ViewGroup
import android.widget.FrameLayout
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONTokener
import java.lang.ref.WeakReference

/**
 * 走 WebView 过 Cloudflare 人机验证。
 *
 * 背景：biliboard.uk 在 2026-12 前后开了 Cloudflare 托管挑战（Turnstile）。
 * 普通 HTTP 拿到的是 403 + 「Just a moment...」；改 UA、加请求头都没用，
 * 因为判定靠 JS 与浏览器指纹。
 *
 * 两级策略：
 *  1. 先试**不可见**的 WebView（快、不打扰用户）；
 *  2. 不可见时 Turnstile 常常转圈过不去（实测后台 WebView 会被判定为可疑），
 *     那就退到**可见**的验证框：把验证页真的显示出来跑，和浏览器里一样能过。
 *
 * 通过后把 cookie 导出，后续直连和 Coil 加载封面都带上，WebView 就可以销毁。
 */
object Cloudflare {

    /** 挑战页的特征：拿到的是 HTML，不是 JSON */
    fun looksLikeChallenge(body: String?): Boolean {
        if (body.isNullOrBlank()) return true
        val head = body.trimStart()
        return !(head.startsWith("[") || head.startsWith("{"))
    }

    /** true 表示需要用户看到验证页（界面里弹一个可见的 WebView） */
    private val _needVisibleVerify = MutableStateFlow(false)
    val needVisibleVerify: StateFlow<Boolean> = _needVisibleVerify.asStateFlow()

    private var activityRef: WeakReference<Activity>? = null
    private var hiddenWebView: WebView? = null
    private val main = Handler(Looper.getMainLooper())
    private var visibleDeferred: CompletableDeferred<WebView?>? = null

    @Volatile
    var cookieHeader: String? = null
        private set

    @Volatile
    var lastError: String? = null
        private set

    /**
     * 是否允许弹出可见验证框。
     *
     * 后台自动更新不允许弹窗：每次启动都盖一个验证框在界面上太打扰，
     * 而且用户可能正在看别的页面（比如预测）。只有用户主动点「刷新/更新」时才允许。
     */
    @Volatile
    var allowVisible: Boolean = false

    fun attach(activity: Activity) {
        activityRef = WeakReference(activity)
    }

    fun detach() {
        hiddenWebView?.let { wv ->
            runCatching { (wv.parent as? ViewGroup)?.removeView(wv) }
            runCatching { wv.destroy() }
        }
        hiddenWebView = null
        activityRef = null
        visibleDeferred?.complete(null)
        visibleDeferred = null
        _needVisibleVerify.value = false
    }

    /** 界面里那个可见的 WebView 造好后交给这里 */
    fun provideVisibleWebView(wv: WebView) {
        visibleDeferred?.complete(wv)
    }

    /** 界面关掉验证框时调用 */
    fun cancelVisibleVerify() {
        visibleDeferred?.complete(null)
        visibleDeferred = null
        _needVisibleVerify.value = false
    }

    private fun ensureHiddenWebView(): WebView? {
        hiddenWebView?.let { return it }
        val activity = activityRef?.get() ?: return null
        val wv = WebView(activity)
        configure(wv)
        wv.alpha = 0f
        val holder = FrameLayout(activity)
        holder.addView(wv, FrameLayout.LayoutParams(1, 1))
        (activity.window?.decorView as? ViewGroup)?.addView(holder, ViewGroup.LayoutParams(1, 1))
        hiddenWebView = wv
        return wv
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configure(wv: WebView) {
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            userAgentString = UA
            useWideViewPort = true
            loadWithOverviewMode = true
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
    }

    /**
     * 取一个 JSON 接口。
     *
     * 先试不可见 WebView（约 18 秒），不行就弹出可见验证框（最多等 2 分钟）。
     * 用户点掉验证框、或超时，返回 null 并给出可读的原因。
     */
    suspend fun fetchJson(path: String): String? {
        val hidden = withContext(Dispatchers.Main) { ensureHiddenWebView() }
        if (hidden != null) {
            val quick = withTimeoutOrNull(18_000) {
                withContext(Dispatchers.Main) { awaitJson(hidden, path, 17_000) }
            }
            if (quick != null) {
                lastError = null
                return quick
            }
        }

        if (!allowVisible) {
            lastError = "后台更新没通过人机验证（点一次刷新可以手动验证）"
            return null
        }

        // 退到可见验证
        val visible = withContext(Dispatchers.Main) {
            val d = CompletableDeferred<WebView?>()
            visibleDeferred = d
            _needVisibleVerify.value = true
            d
        }
        // 手动触发的验证：不设「自动放弃」的短超时，等用户自己取消或验证完成
        val body = withTimeoutOrNull(10 * 60_000L) {
            val wv = visible.await() ?: return@withTimeoutOrNull null
            withContext(Dispatchers.Main) {
                CookieManager.getInstance().removeAllCookies(null)
                CookieManager.getInstance().flush()
                wv.loadUrl(BoardSource.baseUrl() + path)
                awaitJson(wv, path, 9 * 60_000L, alreadyLoaded = true)
            }
        }
        withContext(Dispatchers.Main) {
            _needVisibleVerify.value = false
            visibleDeferred = null
        }
        if (body == null) lastError = "人机验证没有通过（可以再点一次刷新，或改用自建镜像）"
        return body
    }

    /** 轮询页面文本：挑战页是文案，通过后就是 JSON */
    private suspend fun awaitJson(
        wv: WebView,
        path: String,
        timeoutMs: Long,
        alreadyLoaded: Boolean = false,
    ): String? {
        if (!alreadyLoaded) {
            wv.webViewClient = object : WebViewClient() {}
            wv.loadUrl(BoardSource.baseUrl() + path)
        }
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val raw = readBody(wv)
            if (raw != null && !looksLikeChallenge(raw)) {
                cookieHeader = runCatching {
                    CookieManager.getInstance().getCookie(BoardSource.baseUrl())
                }.getOrNull()
                runCatching { CookieManager.getInstance().flush() }
                return raw
            }
            delay(1200)
        }
        return null
    }

    private suspend fun readBody(wv: WebView): String? = withContext(Dispatchers.Main) {
        val deferred = CompletableDeferred<String?>()
        wv.evaluateJavascript(
            "(function(){ try { return document.body ? document.body.innerText : '' } catch(e) { return '' } })()"
        ) { encoded -> deferred.complete(decodeJsString(encoded)) }
        withTimeoutOrNull(4_000) { deferred.await() }
    }

    /** evaluateJavascript 返回的是带引号的 JSON 字符串字面量 */
    private fun decodeJsString(encoded: String?): String? {
        if (encoded.isNullOrBlank() || encoded == "null") return null
        return runCatching {
            val v = JSONTokener(encoded).nextValue()
            v as? String
        }.getOrNull()
    }

    /** 给普通 HTTP / Coil 用的头：过了验证就带上 cookie */
    fun headers(): Map<String, String> {
        val cookie = cookieHeader ?: return mapOf("User-Agent" to UA, "Accept" to "application/json")
        return mapOf(
            "User-Agent" to UA,
            "Accept" to "application/json",
            "Cookie" to cookie,
        )
    }

    fun cookie(): String? = cookieHeader

    internal const val UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/131.0.0.0 Mobile Safari/537.36"
}
