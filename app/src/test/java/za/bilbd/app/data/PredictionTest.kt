package za.bilbd.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 预测的纯逻辑：计分权重、时间修正、术力口筛选。
 *
 * 这三个东西一旦错，界面看起来照样正常，只是排出来的名次全是错的 —— 所以钉死。
 */
class PredictionTest {

    @Test
    fun scoreUsesOfficialWeights() {
        // 播放 × 1 + 点赞 × 3 + 硬币 × 30 + 收藏 × 15（t = 1）
        assertEquals(
            1000L + 100 * 3 + 50 * 30 + 60 * 15,
            PredictionRepository.scoreOf(1000, 100, 50, 60, 1.0),
        )
        // 硬币最值钱：100 个硬币 = 3000 分，是点赞的 10 倍
        assertEquals(300L, PredictionRepository.scoreOf(0, 100, 0, 0, 1.0))
        assertEquals(3000L, PredictionRepository.scoreOf(0, 0, 100, 0, 1.0))
        assertEquals(1500L, PredictionRepository.scoreOf(0, 0, 0, 100, 1.0))
    }

    @Test
    fun scoreIgnoresNegativeDeltas() {
        // 取消点赞/删投稿后数值回落，不该倒扣
        assertEquals(0L, PredictionRepository.scoreOf(-500, -10, -5, -8, 1.0))
    }

    @Test
    fun timeFactorStaysNearOne() {
        val now = 1_700_000_000L
        // 刚投稿：t ≈ 1.03
        assertEquals(1.03, PredictionRepository.timeFactor(now, now), 0.005)
        // 投稿一年前：指数下溢，t 收敛到 1
        assertEquals(1.0, PredictionRepository.timeFactor(now - 365 * 86_400L, now), 0.0005)
        // 单调：越新越大
        assertTrue(
            PredictionRepository.timeFactor(now - 86_400L, now) >
                PredictionRepository.timeFactor(now - 7 * 86_400L, now)
        )
        // 脏数据（投稿时间在未来 / 为 0）不该炸
        assertEquals(1.0, PredictionRepository.timeFactor(0L, now), 0.0001)
        assertTrue(PredictionRepository.timeFactor(now + 86_400L, now) >= 1.0)
    }

    @Test
    fun coversAndTutorialsAreNotSongs() {
        // 翻唱 / 歌ってみた / 伴奏 / 教程：关键词命中了也不是术曲本体
        assertTrue(BiliPredictionFeed.isVocaloid("初音ミク 歌ってみた", "某UP"))
        assertFalse(BiliPredictionFeed.isSong("初音ミク 歌ってみた", "某UP"))
        assertFalse(BiliPredictionFeed.isSong("【初音ミク】千本桜 伴奏", "某UP"))
        assertFalse(BiliPredictionFeed.isSong("VOCALOID 调教教程 第 3 期", "某UP"))
        assertFalse(BiliPredictionFeed.isSong("[ずんだもんCOVER] 记忆", "某UP"))
        // 正常的原创曲仍然通过
        assertTrue(BiliPredictionFeed.isSong("【初音ミク】千本桜", "黒うさP"))
    }

    @Test
    fun vocaloidFilterAcceptsSongsAndRejectsOthers() {
        // 标题里带术力口关键词
        assertTrue(BiliPredictionFeed.isVocaloid("【初音ミク】千本桜", "某UP"))
        assertTrue(BiliPredictionFeed.isVocaloid("ボカロメドレー", "某UP"))
        assertTrue(BiliPredictionFeed.isVocaloid("VOCALOID 新曲", "某UP"))
        // 作者名命中也算（搬运号常把 P主 写在作者）
        assertTrue(BiliPredictionFeed.isVocaloid("新曲", "DECO*27"))
        // 普通音乐不能混进来
        assertFalse(BiliPredictionFeed.isVocaloid("钢琴即兴曲", "某某钢琴"))
        assertFalse(BiliPredictionFeed.isVocaloid("游戏实况 第 12 期", "某主播"))
    }
}
