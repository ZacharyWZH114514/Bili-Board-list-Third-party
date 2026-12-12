package za.bilbd.app.data

import java.net.URLEncoder
import java.security.MessageDigest

/**
 * B 站 WBI 签名。
 *
 * 2024 之后 B 站给一批接口（ranking/v2、search/type 等）加了 `w_rid + wts` 签名，
 * 不带签名会返回 -352 / -412。签名算法是公开的：
 *
 *  1. 取 `x/web-interface/nav` 里的 `wbi_img.img_url` / `sub_url`，各取文件名（不含扩展名）；
 *  2. 拼成 raw = img_key + sub_key，按固定置换表取 32 位得到 mixinKey；
 *  3. 参数按 key 排序、URL 编码拼成 query，补上 `wts`，再 md5(query + mixinKey) 得到 `w_rid`。
 *
 * 签名不涉及登录：nav 接口未登录也会返回 key（只是 code=-101），足够用。
 * key 一般每天轮换，这里缓存一小时，出错时调用 [invalidate] 重取。
 */
object Wbi {

    private val MIXIN_TAB = intArrayOf(
        46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35,
        27, 43, 5, 49, 33, 9, 42, 19, 29, 28, 14, 39, 12, 38, 41, 13,
        37, 48, 7, 16, 24, 55, 40, 61, 26, 17, 0, 1, 60, 51, 30, 4,
        22, 25, 54, 21, 56, 59, 6, 63, 57, 62, 11, 36, 20, 34, 44, 52,
    )

    private const val NAV = "https://api.bilibili.com/x/web-interface/nav"
    private const val TTL_MS = 60 * 60 * 1000L

    @Volatile private var mixinKey: String? = null
    @Volatile private var fetchedAt: Long = 0L

    fun invalidate() {
        mixinKey = null
        fetchedAt = 0L
    }

    private suspend fun key(): String? {
        val cached = mixinKey
        if (cached != null && System.currentTimeMillis() - fetchedAt < TTL_MS) return cached
        val res = runCatching { Http.get(NAV, BiliApi.HEADERS) }.getOrNull() ?: return cached
        val json = runCatching { org.json.JSONObject(res.body) }.getOrNull() ?: return cached
        val wbi = json.optJSONObject("data")?.optJSONObject("wbi_img") ?: return cached
        val img = wbi.optString("img_url").substringAfterLast('/').substringBefore('.')
        val sub = wbi.optString("sub_url").substringAfterLast('/').substringBefore('.')
        if (img.isEmpty() || sub.isEmpty()) return cached
        val raw = img + sub
        val sb = StringBuilder(32)
        for (i in MIXIN_TAB) {
            if (i < raw.length) sb.append(raw[i])
            if (sb.length == 32) break
        }
        mixinKey = sb.toString()
        fetchedAt = System.currentTimeMillis()
        return mixinKey
    }

    /**
     * 给接口路径 + 参数签名，返回可直接请求的完整 URL。
     *
     * @return null 表示取不到 key（此时调用方应当退回到无签名请求）
     */
    suspend fun sign(path: String, params: Map<String, Any?>): String? {
        val mixin = key() ?: return null
        val all = LinkedHashMap<String, String>()
        params.forEach { (k, v) -> if (v != null) all[k] = v.toString() }
        all["wts"] = (System.currentTimeMillis() / 1000).toString()

        val query = all.keys.sorted().joinToString("&") { k ->
            val value = all[k].orEmpty().filterNot { it in "!'()*" }
            encode(k) + "=" + encode(value)
        }
        val rid = md5(query + mixin)
        return "https://api.bilibili.com$path?$query&w_rid=$rid"
    }

    private fun encode(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun md5(input: String): String {
        val bytes = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) sb.append("%02x".format(b))
        return sb.toString()
    }
}
