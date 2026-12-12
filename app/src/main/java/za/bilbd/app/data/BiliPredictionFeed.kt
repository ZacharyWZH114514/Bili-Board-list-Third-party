package za.bilbd.app.data

import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * 预测用的候选曲目：全部来自 B 站公开接口，不碰 biliboard。
 *
 * 数据源（都走 WBI 签名，否则 -352/-412）：
 *  1. `ranking/v2?rid=3`  音乐区排行榜（97 条，最热的一批，自带 stat 含硬币）
 *  2. `search/type`       关键词搜索（ボカロ / VOCALOID / 初音ミク …，按发布时间）
 *  3. `newlist?rid=3`     音乐区最新投稿（补还没上榜的新曲）
 *  4. `popular`           综合热门（兜底，命中术力口关键词才留）
 *
 * 只要术曲：关键词命中标题/作者之后，还要过一遍「非原创」黑名单
 * （翻唱、歌ってみた、伴奏、教程这些不是术曲本体）。
 */
data class BiliCandidate(
    val bvid: String,
    val title: String,
    val author: String,
    val pic: String,
    val pubdateSec: Long,
    val views: Long,
    val likes: Long,
    val coins: Long,
    val favorites: Long,
)

object BiliPredictionFeed {

    /** 中文/日文关键词，子串匹配即可 */
    private val CJK_KEYWORDS = listOf(
        "ボーカロイド", "ボカロ", "术曲", "术力口", "初音", "ミク", "鏡音", "巡音",
        "重音", "テト", "可不", "ずんだもん", "歌愛", "結月", "ゆかり", "ルカ", "ネル",
    )

    /** 英文短词必须按词边界匹配（"tia" 里的 "ia" 不算） */
    private val LATIN_REGEX = Regex(
        "\\b(vocaloid|utau|cevio|voisona|v flower|miku|teto|kaito|meiko|gumi|luka|ia)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** 知名 P主：标题没写「ボカロ」也能认出来 */
    private val PRODUCERS = listOf(
        "DECO*27", "ピノキオピー", "wowaka", "kanaria", "syudou", "かいりきベア",
        "カササギ", "MIMI", "椎名もた", "ナナホシ管弦楽団", "稲葉曇", "ぬゆり",
        "Orangestar", "八王子P", "Mitchie M", "Giga", "MARETU", "Ayase",
    )

    /** 不是术曲本体的东西：翻唱 / 伴奏 / 教程 / 谱面 … */
    private val EXCLUDE = listOf(
        "歌ってみた", "翻唱", "翻调", "翻填", "填词", "カラオケ", "伴奏",
        "off vocal", "offvocal", "cover", "カバー", "教程", "教学",
        "谱面", "譜面", "midi", "混剪", "剪辑", "搬运",
        "音源配布", "工程", "调教教学", "试听", "reaction",
        // 榜单视频、资讯、盘点都不是「一首歌」
        "周榜", "排行", "ランキング", "盘点", "合集", "资讯", "二创周榜",
    )

    fun isVocaloid(title: String, author: String): Boolean {
        val text = title + " " + author
        val lower = text.lowercase()
        if (CJK_KEYWORDS.any { lower.contains(it) }) return true
        if (PRODUCERS.any { author.contains(it, ignoreCase = true) }) return true
        return LATIN_REGEX.containsMatchIn(text)
    }

    /** 术曲本体：关键词命中 + 不是翻唱/教程那类 */
    fun isSong(title: String, author: String): Boolean {
        if (EXCLUDE.any { title.contains(it, ignoreCase = true) }) return false
        return isVocaloid(title, author)
    }

    private suspend fun getJson(url: String): String {
        val res = Http.get(url, BiliApi.HEADERS) ?: throw IllegalStateException("请求失败")
        if (res.code !in 200..299) throw IllegalStateException("HTTP " + res.code)
        return res.body
    }

    /** 签名请求；签名取不到就退回裸请求（部分接口不签也能用） */
    private suspend fun signedGet(path: String, params: Map<String, Any?>): String {
        val url = Wbi.sign(path, params)
        if (url != null) {
            val body = runCatching { getJson(url) }.getOrNull()
            if (body != null) {
                val code = runCatching { JSONObject(body).optInt("code", 0) }.getOrDefault(0)
                if (code == 0) return body
            }
            Wbi.invalidate()
        }
        val query = params.entries.joinToString("&") { (k, v) ->
            URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v.toString(), "UTF-8")
        }
        return getJson("https://api.bilibili.com$path?$query")
    }

    suspend fun fetch(limit: Int = 120): List<BiliCandidate> = withContext(Dispatchers.IO) {
        val out = LinkedHashMap<String, BiliCandidate>()

        // 1) 音乐区排行榜（自带硬币数，最可靠的一路）
        runCatching {
            val body = signedGet("/x/web-interface/ranking/v2", mapOf("rid" to 3, "type" to "all"))
            parseList(JSONObject(body).optJSONObject("data")?.optJSONArray("list"))
                .forEach { out[it.bvid] = it }
        }

        // 2) 关键词搜索（补上排行榜里没有的新曲）
        for (kw in listOf("ボカロ", "VOCALOID", "初音ミク", "重音テト", "ずんだもん", "V flower")) {
            runCatching {
                val body = signedGet(
                    "/x/web-interface/wbi/search/type",
                    mapOf(
                        "search_type" to "video",
                        "keyword" to kw,
                        "order" to "pubdate",
                        "page" to 1,
                        "page_size" to 30,
                    ),
                )
                val result = JSONObject(body).optJSONObject("data")?.optJSONArray("result")
                parseSearch(result).forEach { out[it.bvid] = it }
            }
        }

        // 3) 音乐区最新投稿
        for (pn in 1..2) {
            runCatching {
                val body = signedGet("/x/web-interface/newlist", mapOf("rid" to 3, "pn" to pn, "ps" to 30))
                parseList(JSONObject(body).optJSONObject("data")?.optJSONArray("archives"))
                    .forEach { out[it.bvid] = it }
            }
        }

        // 4) 综合热门兜底
        runCatching {
            val body = signedGet("/x/web-interface/popular", mapOf("ps" to 50, "pn" to 1))
            parseList(JSONObject(body).optJSONObject("data")?.optJSONArray("list"))
                .forEach { out[it.bvid] = it }
        }

        out.values
            .filter { isSong(it.title, it.author) }
            .distinctBy { it.bvid }
            .sortedByDescending { it.views }
            .take(limit)
    }

    private fun parseList(arr: JSONArray?): List<BiliCandidate> {
        if (arr == null) return emptyList()
        val list = ArrayList<BiliCandidate>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val bvid = o.optString("bvid")
            if (bvid.isBlank()) continue
            val stat = o.optJSONObject("stat") ?: o
            val owner = o.optJSONObject("owner")
            list.add(
                BiliCandidate(
                    bvid = bvid,
                    title = o.optString("title"),
                    author = owner?.optString("name") ?: o.optString("author"),
                    pic = BiliApi.normalizeCover(o.optString("pic")),
                    pubdateSec = o.optLong("pubdate", 0L),
                    views = stat.optLong("view", 0L).takeIf { it > 0 } ?: stat.optLong("play", 0L),
                    likes = stat.optLong("like", 0L),
                    coins = stat.optLong("coin", 0L),
                    favorites = stat.optLong("favorite", 0L).takeIf { it > 0 }
                        ?: stat.optLong("favorites", 0L),
                )
            )
        }
        return list
    }

    /** 搜索接口的字段名和榜单不同，coin 也没有（后面会按 bvid 补） */
    private fun parseSearch(arr: JSONArray?): List<BiliCandidate> {
        if (arr == null) return emptyList()
        val list = ArrayList<BiliCandidate>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val bvid = o.optString("bvid")
            if (bvid.isBlank()) continue
            list.add(
                BiliCandidate(
                    bvid = bvid,
                    title = o.optString("title").replace(Regex("<[^>]+>"), ""),
                    author = o.optString("author"),
                    pic = BiliApi.normalizeCover(o.optString("pic")),
                    pubdateSec = o.optLong("pubdate", 0L),
                    views = o.optLong("play", 0L),
                    likes = o.optLong("like", 0L),
                    coins = 0L,
                    favorites = o.optLong("favorites", 0L),
                )
            )
        }
        return list
    }
}
