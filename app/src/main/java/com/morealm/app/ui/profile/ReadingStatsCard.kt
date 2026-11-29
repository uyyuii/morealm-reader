package com.morealm.app.ui.profile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.morealm.app.R
import com.morealm.app.ui.theme.LocalMoRealmColors
import com.morealm.app.domain.entity.Book
import com.morealm.app.domain.entity.ReadStats
import com.morealm.app.presentation.profile.BookDuration
import com.morealm.app.presentation.profile.ReadingPeriod
import com.morealm.app.presentation.profile.ReadingPeriodBucket
import com.morealm.app.presentation.profile.formatReadingDuration

@Composable
internal fun ReadingStatsCard(
    readBooks: List<Book>,
    completedBooks: List<Book>,
    dailyStats: List<ReadStats>,
    totalReadMs: Long,
    todayReadMs: Long,
    streak: Int,
    /** v2.3：按书累计时长（书删除后仍保留）。 */
    bookDurations: List<BookDuration>,
    period: ReadingPeriod,
    periodBuckets: List<ReadingPeriodBucket>,
    onPeriodChange: (ReadingPeriod) -> Unit,
    onOpenBook: (String) -> Unit,
    onAnnualReport: () -> Unit,
) {
    var detail by remember { mutableStateOf<String?>(null) }
    val moColors = LocalMoRealmColors.current
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = Color.Transparent),
    ) {
        Box(Modifier.fillMaxWidth()) {
            Image(
                painter = painterResource(
                    if (moColors.isNight) R.drawable.profile_card_bg_night
                    else R.drawable.profile_card_bg_day,
                ),
                contentDescription = null,
                modifier = Modifier.matchParentSize(),
                contentScale = ContentScale.Crop,
            )
            Column(Modifier.fillMaxWidth().padding(20.dp)) {
                Text("阅读统计", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ReadingMetric("读过的书", "${bookDurations.size}", Modifier.weight(1f)) { detail = "读过的书" }
                    ReadingMetric("总时长", compactReadingDuration(totalReadMs), Modifier.weight(1f)) { detail = "每日阅读时长" }
                    ReadingMetric("连续天数", "$streak", Modifier.weight(1f)) { detail = "每日阅读时长" }
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    "今日已读 ${formatReadingDuration(todayReadMs)}",
                    modifier = Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.Center,
                )

                // ── v2.3：周 / 月 / 年 / 全部 视图 ──
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ReadingPeriod.values().forEach { option ->
                        FilterChip(
                            selected = option == period,
                            onClick = { onPeriodChange(option) },
                            label = { Text(option.label, style = MaterialTheme.typography.labelSmall) },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                ReadingPeriodChart(periodBuckets)
                Spacer(Modifier.height(12.dp))
                Text("每本书阅读时长", style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold)
                if (bookDurations.isEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text("开始阅读后，这里会记录每本书的时长",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                } else {
                    bookDurations.take(5).forEach { item ->
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable(enabled = !item.isDeleted) { onOpenBook(item.bookId) }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                item.bookName + if (item.isDeleted) "（已删除）" else "",
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                modifier = Modifier.weight(1f),
                            )
                            Text(compactReadingDuration(item.durationMs),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    if (bookDurations.size > 5) {
                        TextButton(onClick = { detail = "读过的书" }) {
                            Text("查看全部 ${bookDurations.size} 本", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                TextButton(onClick = onAnnualReport, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                    Text("查看年度报告 →", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
    detail?.let { title ->
        AlertDialog(
            onDismissRequest = { detail = null },
            title = { Text(title) },
            text = {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                    if (title == "每日阅读时长") {
                        if (dailyStats.isEmpty()) item { Text("开始阅读后，这里会记录每天的时长") }
                        items(dailyStats, key = { it.date }) { day ->
                            ListItem(headlineContent = { Text(day.date) },
                                supportingContent = { Text(formatReadingDuration(day.readDurationMs)) })
                        }
                    } else {
                        val shown = if (title == "读完的书") {
                            completedBooks.map { book ->
                                BookDuration(book.id, book.title, book.coverUrl,
                                    bookDurations.firstOrNull { it.bookId == book.id }?.durationMs ?: 0L, false)
                            }
                        } else bookDurations
                        if (shown.isEmpty()) item { Text("还没有阅读记录") }
                        items(shown, key = { it.bookId }) { item ->
                            ListItem(
                                headlineContent = { Text(item.bookName + if (item.isDeleted) "（已删除）" else "") },
                                supportingContent = { Text("累计阅读 ${compactReadingDuration(item.durationMs)}") },
                                modifier = Modifier.clickable(enabled = !item.isDeleted) {
                                    detail = null; onOpenBook(item.bookId)
                                },
                            )
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { detail = null }) { Text("关闭") } },
        )
    }
}

@Composable
private fun ReadingMetric(label: String, value: String, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier = modifier.clickable(onClick = onClick).heightIn(min = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(Modifier.fillMaxWidth().heightIn(min = 40.dp), contentAlignment = Alignment.Center) {
            BasicText(
                text = value,
                modifier = Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.titleLarge.copy(
                    fontWeight = FontWeight.ExtraBold,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.Center,
                ),
                maxLines = 1,
                autoSize = TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = 22.sp),
            )
        }
        Text(label, style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f), textAlign = TextAlign.Center)
    }
}

private fun compactReadingDuration(ms: Long): String {
    val minutes = ms.coerceAtLeast(0L) / 60_000L
    val hours = minutes / 60L
    return if (hours == 0L) "${minutes}m" else "${hours}h ${minutes % 60L}m"
}

/** v2.3：周/月/年柱状图（纯 Compose，无第三方图表依赖）。 */
@Composable
private fun ReadingPeriodChart(buckets: List<ReadingPeriodBucket>) {
    if (buckets.isEmpty()) return
    val maxMs = buckets.maxOf { it.durationMs }.coerceAtLeast(1L)
    val labelStep = if (buckets.size > 14) 5 else 1
    Row(
        Modifier.fillMaxWidth().height(90.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        buckets.forEachIndexed { index, bucket ->
            Column(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                verticalArrangement = Arrangement.Bottom,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(((bucket.durationMs.toFloat() / maxMs) * 66f).coerceAtLeast(2f).dp)
                        .clip(MaterialTheme.shapes.extraSmall)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.75f)),
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    if (index % labelStep == 0 || index == buckets.lastIndex) bucket.label else "",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.sp),
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
                    maxLines = 1,
                )
            }
        }
    }
}
