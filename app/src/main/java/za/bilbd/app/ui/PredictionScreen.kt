package za.bilbd.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import za.bilbd.app.data.PredictionResult
import za.bilbd.app.data.PredictionRow

/**
 * 「预测」标签页。
 *
 * 数据全部来自 B 站接口，不依赖 biliboard：
 * 候选 = 音乐区排行榜 + 最新投稿 + 关键词搜索，按术力口关键词过滤；
 * 增量 = 本机保存的基线 → 现在；得分按官方权重算。
 *
 * 第一次刷新只记录基线（那时所有 Δ 都是 0），第二次开始才有意义 ——
 * 界面上必须把这件事说清楚，否则用户会以为功能坏了。
 */
@Composable
fun PredictionScreen(
    result: PredictionResult?,
    loading: Boolean,
    error: String?,
    dark: Boolean,
    onRefresh: () -> Unit,
    onRebuildBaseline: () -> Unit,
    onOpenVideo: (String) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = barsPadded(PaddingValues(horizontal = 12.dp, vertical = 12.dp)),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        item {
            GlassSurface(
                dark = dark,
                shape = RoundedCornerShape(22.dp),
                contentPadding = PaddingValues(16.dp),
                modifier = Modifier.cascade(0).fillMaxWidth(),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "下期预测",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "数据只来自 B 站：音乐区排行榜 + 最新投稿，按术力口关键词筛选",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (loading) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    } else {
                        IconButton(onClick = onRefresh) {
                            Icon(Icons.Filled.Refresh, contentDescription = "重新预测")
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))
                Text(
                    text = "得分 = 新增播放 × t + 新增点赞 × 3 + 新增硬币 × 30 + 新增收藏 × 15；" +
                        "t 是投稿时间修正（1.00~1.03，越接近截止投稿越大）。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (result != null) {
                    Spacer(Modifier.height(6.dp))
                    val windowText = if (result.baselineAtSec <= 0L) "还没有基线"
                    else "基线 ${formatDate(result.baselineAtSec)}（${result.windowDays} 天前）"
                    Text(
                        text = "$windowText · 候选 ${result.rows.size} 首" +
                            if (result.newCandidates > 0) " · 其中 ${result.newCandidates} 首本次才出现" else "",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (result.baselineAtSec > 0 && result.windowDays <= 0) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "刚刚记录了基线：本次先按「发布至今累计」估算。过一段时间再刷新，" +
                                "就会改成「基线之后的新增」，那才是真正的下期预测。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }

                if (error != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = error,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = onRefresh, enabled = !loading) { Text("重新预测") }
                    Spacer(Modifier.width(8.dp))
                    TextButton(onClick = onRebuildBaseline, enabled = !loading) { Text("重建基线") }
                }
            }
        }

        if (result == null && !loading) {
            item {
                GlassSurface(
                    dark = dark,
                    shape = RoundedCornerShape(20.dp),
                    contentPadding = PaddingValues(20.dp),
                    modifier = Modifier.cascade(1).fillMaxWidth(),
                ) {
                    Text("点「重新预测」拉一次 B 站数据。", style = MaterialTheme.typography.bodyMedium)
                }
            }
            return@LazyColumn
        }

        val rows = result?.rows.orEmpty()
        itemsIndexed(rows, key = { _, r -> r.candidate.bvid }) { index, row ->
            PredictionRowCard(
                row = row,
                dark = dark,
                onClick = { onOpenVideo(row.candidate.bvid) },
                modifier = Modifier.cascade(index + 1),
            )
        }

        item {
            Text(
                text = "候选与数据均取自 B 站公开接口 · 预测仅为按当前趋势的外推，不是官方榜单",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 4.dp),
            )
        }
    }
}

@Composable
private fun PredictionRowCard(
    row: PredictionRow,
    dark: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = row.candidate
    GlassSurface(
        dark = dark,
        shape = RoundedCornerShape(18.dp),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 9.dp),
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(34.dp)) {
                Text(
                    text = row.rank.toString(),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (row.rank <= 3) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(6.dp))
            CoverImage(c.pic.takeIf { it.isNotBlank() }, 46.dp, corner = 12.dp, dark = dark)

            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = c.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = c.author.ifBlank { "—" } + " · " + compactCount(c.views) + " 播放",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = if (row.hasBaseline) {
                        "新增 播 ${compactCount(row.deltaViews)} · 赞 ${compactCount(row.deltaLikes)}" +
                            " · 币 ${compactCount(row.deltaCoins)} · 藏 ${compactCount(row.deltaFavorites)}"
                    } else {
                        "按发布至今累计估算"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = formatScore(row.score),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = "预测得分",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** 1.2万 / 3.4亿 这种紧凑写法（预测页数字大，用逗号太占地方） */
private fun compactCount(n: Long): String = when {
    n >= 100_000_000 -> "%.1f亿".format(java.util.Locale.CHINA, n / 100_000_000.0)
    n >= 10_000 -> "%.1f万".format(java.util.Locale.CHINA, n / 10_000.0)
    else -> n.toString()
}
