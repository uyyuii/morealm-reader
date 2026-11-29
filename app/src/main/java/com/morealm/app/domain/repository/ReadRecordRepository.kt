package com.morealm.app.domain.repository

import com.morealm.app.domain.db.ReadRecordDao
import com.morealm.app.domain.entity.Book
import com.morealm.app.domain.entity.ReadRecord
import kotlinx.coroutines.flow.Flow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * v2.3：启用原本已建表但未接线的 `read_records`（天 × 书 二维阅读时长）。
 *
 * 与 [ReadStatsRepository]（天级汇总）并存：
 * - ReadStats 记「今天总共读了多久」，给顶栏指标；
 * - ReadRecord 记「今天读了哪本书、多久」，且冗余保存书名/封面，书被删除后统计仍可展示。
 *
 * 写入采用「同日同书累加」而非逐会话一行，避免长期阅读产生海量行（默认每次阅读会话
 * 都会 flush 两次：定时 + 退出）。
 */
@Singleton
class ReadRecordRepository @Inject constructor(
    private val dao: ReadRecordDao,
) {
    fun observeAll(): Flow<List<ReadRecord>> = dao.all()

    fun observeByBook(bookId: String): Flow<List<ReadRecord>> = dao.getByBook(bookId)

    /**
     * 累加一次阅读时长到「今天 × 这本书」。
     * @param durationMs 本次会话时长（毫秒）
     */
    suspend fun addSession(book: Book, durationMs: Long) {
        if (durationMs <= 0L) return
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())
        val now = System.currentTimeMillis()
        val previous = dao.getReadTime(date, book.id) ?: 0L
        dao.save(
            ReadRecord(
                date = date,
                bookId = book.id,
                bookName = book.title,
                readTime = previous + durationMs,
                lastReadAt = now,
                coverPath = book.coverUrl ?: book.customCoverUrl,
            ),
        )
    }

    suspend fun clearAll() = dao.deleteAll()
}
