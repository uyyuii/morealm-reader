package com.morealm.app.presentation.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.morealm.app.domain.repository.BookRepository
import com.morealm.app.domain.repository.ReadStatsRepository
import com.morealm.app.domain.repository.ReadRecordRepository
import com.morealm.app.domain.entity.ReadRecord
import com.morealm.app.core.log.AppLog
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.YearMonth
import java.util.Calendar
import java.util.Date
import java.util.Locale
import javax.inject.Inject

data class AnnualReport(
    val year: Int,
    val totalBooks: Int,
    val totalWordsWan: Int,
    val totalDurationHours: Int,
    val activeDays: Int,
    val longestSessionMin: Int,
    val peakHour: String,
    val favoriteBook: String,
    val tags: List<String>,
)

/** v2.3：单本书累计阅读时长；[isDeleted] 表示书已从书架删除但统计仍保留。 */
data class BookDuration(
    val bookId: String,
    val bookName: String,
    val coverPath: String?,
    val durationMs: Long,
    val isDeleted: Boolean,
)

/** v2.3：周/月/年视图的一个柱子。 */
data class ReadingPeriodBucket(val label: String, val durationMs: Long)

enum class ReadingPeriod(val label: String) {
    WEEK("周"), MONTH("月"), YEAR("年"), ALL("全部")
}

@HiltViewModel
class ProfileStatsViewModel @Inject constructor(
    private val bookRepo: BookRepository,
    private val readStatsRepo: ReadStatsRepository,
    private val readRecordRepo: ReadRecordRepository,
) : ViewModel() {

    val readBooks = bookRepo.getReadingHistory()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val completedBooks = readBooks.map { books -> books.filter { it.readProgress.isFinite() && it.readProgress >= 1f } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val totalBooks: StateFlow<Int> = readBooks.map { it.size }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val dailyStats = readStatsRepo.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val today = flow {
        while (true) {
            emit(java.time.LocalDate.now())
            kotlinx.coroutines.delay(60_000)
        }
    }.distinctUntilChanged()

    val totalReadMs: StateFlow<Long> = dailyStats
        .map { stats -> stats.sumOf { it.readDurationMs.coerceAtLeast(0L) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0L)

    val todayReadMs: StateFlow<Long> = combine(dailyStats, today) { stats, date ->
        stats.firstOrNull { it.date == date.toString() }?.readDurationMs?.coerceAtLeast(0L) ?: 0L
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0L)

    val recentDays: StateFlow<Int> = combine(dailyStats, today) { stats, date ->
        readingStreak(stats.filter { it.readDurationMs > 0 }.map { it.date }.toSet(), date)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    // ── v2.3：按书时长 + 周/月/年视图（数据来自 read_records，书删后仍保留） ──
    val readRecords: StateFlow<List<ReadRecord>> = readRecordRepo.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _readingPeriod = MutableStateFlow(ReadingPeriod.WEEK)
    val readingPeriod: StateFlow<ReadingPeriod> = _readingPeriod.asStateFlow()
    fun setReadingPeriod(period: ReadingPeriod) { _readingPeriod.value = period }

    /** 每本书累计时长；书架里已不存在的书标记 isDeleted，但统计照常展示。 */
    val bookDurations: StateFlow<List<BookDuration>> = combine(readRecords, readBooks) { records, books ->
        val aliveIds = books.map { it.id }.toSet()
        records.groupBy { it.bookId }.map { (id, rows) ->
            val first = rows.first()
            BookDuration(
                bookId = id,
                bookName = first.bookName,
                coverPath = first.coverPath,
                durationMs = rows.sumOf { it.readTime.coerceAtLeast(0L) },
                isDeleted = id !in aliveIds,
            )
        }.sortedByDescending { it.durationMs }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 目前选定周期的柱状序列；缺日补 0，便于 UI 画等长柱。 */
    val periodBuckets: StateFlow<List<ReadingPeriodBucket>> =
        combine(readRecords, readingPeriod, today) { records, period, date ->
            buildPeriodBuckets(records, period, date)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _annualReport = MutableStateFlow<AnnualReport?>(null)
    val annualReport: StateFlow<AnnualReport?> = _annualReport.asStateFlow()

    fun loadAnnualReport(year: Int = Calendar.getInstance().get(Calendar.YEAR)) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val prefix = "$year"
                val yearStats = readStatsRepo.getByYear(prefix)
                val totalMs = yearStats.sumOf { it.readDurationMs }
                val totalWords = yearStats.sumOf { it.wordsRead }
                val booksFinished = yearStats.sumOf { it.booksFinished }
                val activeDays = yearStats.count { it.readDurationMs > 0 }
                val longestMs = yearStats.maxOfOrNull { it.readDurationMs } ?: 0L
                val peakHour = "暂无分时数据"

                val allBooks = bookRepo.getAllBooksSync()
                val favoriteBook = allBooks
                    .filter { it.lastReadAt > 0 && it.readProgress > 0f }
                    .maxByOrNull { it.readProgress }
                    ?.title ?: allBooks.firstOrNull()?.title ?: ""

                val tags = allBooks
                    .flatMap { listOfNotNull(it.category, it.kind) }
                    .flatMap { it.split(",", "\u3001", "/", ";") }
                    .map { it.trim() }
                    .filter { it.isNotBlank() && it.length <= 6 }
                    .groupingBy { it }
                    .eachCount()
                    .entries
                    .sortedByDescending { it.value }
                    .take(5)
                    .map { it.key }

                _annualReport.value = AnnualReport(
                    year = year,
                    totalBooks = booksFinished,
                    totalWordsWan = (totalWords / 10000).toInt(),
                    totalDurationHours = (totalMs / 3600000).toInt(),
                    activeDays = activeDays,
                    longestSessionMin = (longestMs / 60000).toInt(),
                    peakHour = peakHour,
                    favoriteBook = favoriteBook,
                    tags = tags,
                )
            } catch (e: Exception) {
                AppLog.error("Profile", "Failed to load annual report", e)
            }
        }
    }

    /** 把「天×书」记录聚合成当前周期的柱子。记录按日期字符串解析，坏数据直接忽略。 */
    private fun buildPeriodBuckets(
        records: List<ReadRecord>,
        period: ReadingPeriod,
        today: LocalDate,
    ): List<ReadingPeriodBucket> {
        val byDate = records.mapNotNull { record ->
            runCatching { LocalDate.parse(record.date) to record.readTime.coerceAtLeast(0L) }.getOrNull()
        }.groupBy({ it.first }, { it.second }).mapValues { entry -> entry.value.sum() }

        fun monthTotal(year: Int, month: Int): Long =
            (1..YearMonth.of(year, month).lengthOfMonth()).sumOf { day ->
                byDate[LocalDate.of(year, month, day)] ?: 0L
            }

        return when (period) {
            ReadingPeriod.WEEK -> {
                val monday = today.with(
                    java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY),
                )
                (0..6).map { offset ->
                    val day = monday.plusDays(offset.toLong())
                    ReadingPeriodBucket("周${offset + 1}", byDate[day] ?: 0L)
                }
            }
            ReadingPeriod.MONTH -> (1..today.lengthOfMonth()).map { day ->
                ReadingPeriodBucket("${day}日", byDate[today.withDayOfMonth(day)] ?: 0L)
            }
            ReadingPeriod.YEAR -> (1..12).map { month ->
                ReadingPeriodBucket("${month}月", monthTotal(today.year, month))
            }
            ReadingPeriod.ALL -> {
                val months = records.mapNotNull { record ->
                    runCatching { LocalDate.parse(record.date).withDayOfMonth(1) }.getOrNull()
                }.distinct().sorted()
                if (months.isEmpty()) {
                    listOf(ReadingPeriodBucket("${today.monthValue}月", 0L))
                } else {
                    months.map { firstDay ->
                        ReadingPeriodBucket(
                            "${firstDay.year}-${firstDay.monthValue}",
                            monthTotal(firstDay.year, firstDay.monthValue),
                        )
                    }
                }
            }
        }
    }
}
