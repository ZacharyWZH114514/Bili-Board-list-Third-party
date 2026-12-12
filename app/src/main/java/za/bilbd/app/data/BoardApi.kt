package za.bilbd.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * biliboard.uk 公开 API 客户端。
 *
 * 这里刻意返回**原始 JSON 字符串**：更新流程需要把线上拿到的原始数据原样落盘，
 * 下次启动再交给 Parsers 解析，避免为了持久化再写一套序列化。
 *
 *   /api/public/boards                                        榜单目录
 *   /api/public/boards/{boardId}/issues                        期列表
 *   /api/public/boards/{boardId}/issues/{issueId}/rankings     某期逐曲排名
 *   /api/public/songs?page=&per_page=                          全站曲库（按发布时间从新到旧）
 *   /api/provider/biliimg/bvid/{bvid}                          封面图（302 到 B 站图床）
 */
class BoardApi(private val base: String = BoardSource.BASE) {

    class ApiException(message: String) : IOException(message)

    /**
     * 取接口 JSON。
     *
     * biliboard.uk 开了 Cloudflare 托管挑战之后，普通 HTTP 会拿到 403 + HTML 挑战页，
     * 所以这里做两级：先直连（快）；直连不是 JSON 就交给 WebView 过验证再取（慢但能过）。
     */
    private suspend fun get(path: String): String {
        val direct = runCatching { directGet(path) }.getOrNull()
        if (direct != null && !Cloudflare.looksLikeChallenge(direct)) return direct

        val viaWeb = Cloudflare.fetchJson(path)
        if (viaWeb != null) return viaWeb

        // 两条路都不行，把可读的原因抛出去（界面上要能看懂是什么坏了）
        throw ApiException(
            "biliboard.uk 的人机验证没过" +
                (Cloudflare.lastError?.let { "（$it）" } ?: "") +
                "，可以去浏览器打开一次站点后再试"
        )
    }

    private suspend fun directGet(path: String): String = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(BoardSource.baseUrl() + path).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12_000
                readTimeout = 20_000
                instanceFollowRedirects = true
                val headers = Cloudflare.headers()
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw ApiException("HTTP $code")
            text
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    suspend fun boardsRaw(): String = get("/api/public/boards")

    suspend fun issuesRaw(boardId: Int): String = get("/api/public/boards/$boardId/issues")

    suspend fun rankingsRaw(boardId: Int, issueId: Int): String =
        get("/api/public/boards/$boardId/issues/$issueId/rankings")

    suspend fun songsPageRaw(page: Int, perPage: Int = 100): String =
        get("/api/public/songs?page=$page&per_page=$perPage")
}
