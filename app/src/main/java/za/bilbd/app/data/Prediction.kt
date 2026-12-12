package za.bilbd.app.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.math.exp
import kotlin.math.log10

/**
 * 预测（纯 B 站数据）。
 *
 * 与榜单无关：候选曲目从 B 站音乐区排行榜 + 最新投稿里来，播放/点赞/硬币/收藏也直接用
 * B 站接口给的数。**增量**必须靠时间差，所以 App 会自己存一份「基线」：
 * 第一次跑只记录基线，之后每次刷新算「基线 → 现在」的增量，并套官方权重算分。
 *
 * 计分（与 biliboard 官方口径一致）：
 *   得分 = 新增播放 × t + 新增点赞 × 3 + 新增硬币 × 30 + 新增收藏 × 15
 *   t = lg(e^(投稿日 − 截止日)/14 + 1) + 1，量级 1.00~1.03
 */
data class PredictionRow(
    val rank: Int,
    val candidate: BiliCandidate,
    val deltaViews: Long,
    val deltaLikes: Long,
    val deltaCoins: Long,
    val deltaFavorites: Long,
    val timeFactor: Double,
    val score: Long,
    val hasBaseline: Boolean,
)

data class PredictionResult(
    val rows: List<PredictionRow>,
    /** 基线建立时间（秒），0 表示这次才建立 */
    val baselineAtSec: Long,
    val windowDays: Int,
    val fetchedAtMs: Long,
    /** 候选里有多少首还没有基线（第一次见） */
    val newCandidates: Int,
)

data class PredictionUiState(
    val loading: Boolean = false,
    val error: String? = null,
    val result: PredictionResult? = null,
)

class PredictionRepository(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("prediction_baseline", Context.MODE_PRIVATE)

    companion object {
        const val W_LIKE = 3L
        const val W_COIN = 30L
        const val W_FAVORITE = 15L

        /** 基线超过这个天数就翻新：太久之前的数据算「本周新增」没有意义 */
        const val MAX_WINDOW_DAYS = 7

        /** t 的公式，单独抽出来方便测试 */
        fun timeFactor(pubdateSec: Long, nowSec: Long): Double {
            if (pubdateSec <= 0L) return 1.0
            val days = ((nowSec - pubdateSec) / 86_400.0).coerceIn(0.0, 4000.0)
            val delta = -days
            return log10(exp(delta) / 14.0 + 1.0) + 1.0
        }

        fun scoreOf(
            deltaViews: Long,
            deltaLikes: Long,
            deltaCoins: Long,
            deltaFavorites: Long,
            t: Double,
        ): Long {
            val base = deltaViews.coerceAtLeast(0L) * t
            val rest = deltaLikes.coerceAtLeast(0L) * W_LIKE +
                deltaCoins.coerceAtLeast(0L) * W_COIN +
                deltaFavorites.coerceAtLeast(0L) * W_FAVORITE
            return (base + rest).toLong()
        }
    }

    /** 基线：[bvid] -> [views, likes, coins, favorites] */
    private fun loadBaseline(): Pair<Long, JSONObject> {
        val at = prefs.getLong("baseline_at", 0L)
        val raw = prefs.getString("baseline_items", "{}").orEmpty()
        val obj = runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
        return at to obj
    }

    private fun saveBaseline(atSec: Long, items: JSONObject) {
        prefs.edit()
            .putLong("baseline_at", atSec)
            .putString("baseline_items", items.toString())
            .apply()
    }

    fun clearBaseline() {
        prefs.edit().remove("baseline_at").remove("baseline_items").apply()
    }

    /**
     * 抓 B 站候选 + 算增量 + 算分。
     *
     * @param forceReset 用户点「重建基线」时传 true：先把基线刷成当前值，本次全部按 0 增量
     */
    suspend fun predict(
        nowSec: Long = System.currentTimeMillis() / 1000,
        forceReset: Boolean = false,
        limit: Int = 40,
    ): PredictionResult = withContext(Dispatchers.IO) {
        val raw = BiliPredictionFeed.fetch(limit = 120)

        // 搜索接口不返回硬币数：补一次 view（每批 8 个并发，最多补 60 个）
        val api = BiliApi()
        val candidates = kotlinx.coroutines.coroutineScope {
            raw.take(60).chunked(8).flatMap { chunk ->
                chunk.map { c ->
                    async(kotlinx.coroutines.Dispatchers.IO) {
                        if (c.coins > 0L) c
                        else runCatching { api.video(c.bvid) }.getOrNull()?.let { v ->
                            c.copy(
                                views = if (v.play > 0) v.play else c.views,
                                likes = if (v.like > 0) v.like else c.likes,
                                coins = v.coin,
                                favorites = if (v.favorite > 0) v.favorite else c.favorites,
                            )
                        } ?: c
                    }
                }.awaitAll()
            }
        }
        if (candidates.isEmpty()) return@withContext PredictionResult(
            rows = emptyList(),
            baselineAtSec = 0L,
            windowDays = 0,
            fetchedAtMs = System.currentTimeMillis(),
            newCandidates = 0,
        )

        var (baselineAt, baselineItems) = loadBaseline()
        val ageDays = if (baselineAt > 0) ((nowSec - baselineAt) / 86_400).toInt() else Int.MAX_VALUE
        val reset = forceReset || baselineAt == 0L || ageDays >= MAX_WINDOW_DAYS

        val rows = ArrayList<PredictionRow>(candidates.size)
        var newOnes = 0
        val snapshot = JSONObject()

        for (c in candidates) {
            snapshot.put(
                c.bvid,
                org.json.JSONArray().apply {
                    put(c.views); put(c.likes); put(c.coins); put(c.favorites)
                },
            )
            val base = if (reset) null else baselineItems.optJSONArray(c.bvid)
            val hasBase = base != null && base.length() >= 4
            if (!hasBase) newOnes++
            // 没有基线（第一次运行 / 基线刚重置 / 新出现的曲子）时，用「发布至今累计」估算：
            // 否则第一次打开全是 0 分、只能按播放量排，看不出预测的意义。
            val dv = if (hasBase) (c.views - base.optLong(0)).coerceAtLeast(0L) else c.views
            val dl = if (hasBase) (c.likes - base.optLong(1)).coerceAtLeast(0L) else c.likes
            val dc = if (hasBase) (c.coins - base.optLong(2)).coerceAtLeast(0L) else c.coins
            val df = if (hasBase) (c.favorites - base.optLong(3)).coerceAtLeast(0L) else c.favorites
            val t = timeFactor(c.pubdateSec, nowSec)
            rows.add(
                PredictionRow(
                    rank = 0,
                    candidate = c,
                    deltaViews = dv,
                    deltaLikes = dl,
                    deltaCoins = dc,
                    deltaFavorites = df,
                    timeFactor = t,
                    score = scoreOf(dv, dl, dc, df, t),
                    hasBaseline = hasBase,
                )
            )
        }

        if (reset) {
            saveBaseline(nowSec, snapshot)
            baselineAt = nowSec
        }

        // 按得分从高到低（没有基线的用累计估算，排在同一张表里比较）
        val sorted = rows
            .sortedWith(
                compareByDescending<PredictionRow> { it.score }
                    .thenByDescending { it.candidate.views }
            )
            .mapIndexed { index, r -> r.copy(rank = index + 1) }

        PredictionResult(
            rows = sorted.take(limit),
            baselineAtSec = baselineAt,
            windowDays = if (baselineAt > 0) ((nowSec - baselineAt) / 86_400).toInt() else 0,
            fetchedAtMs = System.currentTimeMillis(),
            newCandidates = sorted.take(limit).count { !it.hasBaseline },
        )
    }
}
