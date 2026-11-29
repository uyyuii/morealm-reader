package com.morealm.app.domain.sync

import com.morealm.app.core.log.AppLog
import com.morealm.app.domain.entity.Book
import com.morealm.app.domain.entity.ReadProgress
import com.morealm.app.domain.preference.AppPreferences
import com.morealm.app.domain.repository.BackupRepository
import com.morealm.app.domain.repository.BookRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Per-book reading progress sync over WebDav.
 *
 * Storage layout on remote: `<webDavDir>/bookProgress/<bookId>.json`.
 *
 * Two entry points:
 *  - [maybeUpload]    fired by the reader after a successful local save;
 *                     no-ops unless [AppPreferences.syncBookProgress] is
 *                     enabled, and skips the network round-trip when the
 *                     chapter index hasn't moved since the last upload
 *                     for the same book (so scrolling within a chapter
 *                     doesn't spam PUTs).
 *  - [downloadAll]    called once per app start; lists every progress
 *                     JSON, fetches each, and applies the merge rule
 *                     "remote wins iff strictly newer cursor AND newer
 *                     timestamp than local" — symmetrical to 参照实现.
 *
 * All work runs on the caller's dispatcher; both methods swallow their
 * own exceptions and log so a transient network blip doesn't propagate
 * up into the reader UI.
 */
@Singleton
class WebDavBookProgressSync @Inject constructor(
    private val prefs: AppPreferences,
    private val backupRepo: BackupRepository,
    private val bookRepo: BookRepository,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /**
     * Per-book "last uploaded chapter index". Backed by a concurrent map
     * because the reader can switch books and call from different
     * coroutines. The map only holds bookIds active in the current
     * process — losing it on app restart is fine, [downloadAll] gets
     * called instead.
     */
    private val lastUploadedChapter = ConcurrentHashMap<String, Int>()

    /** Single-flight guard so two rapid chapter changes don't race a PUT. */
    private val uploadMutex = Mutex()

    /**
     * Reader hook: called from `ReaderProgressController.saveProgress()`
     * on every successful DB save. Cheap when sync is off.
     */
    suspend fun maybeUpload(book: Book, progress: ReadProgress) {
        if (!prefs.syncBookProgress.first()) return
        if (lastUploadedChapter[book.id] == progress.chapterIndex) return
        upload(book, progress)
    }

    /** Force an upload regardless of the per-chapter throttle. */
    suspend fun upload(book: Book, progress: ReadProgress) {
        val client = createClient() ?: return
        val dir = currentDir()
        val progressDir = WebDavLayout.subPath(dir, WebDavLayout.SUBDIR_BOOK_PROGRESS)
        uploadMutex.withLock {
            try {
                client.mkdir(progressDir)
                val payload = BookProgress.from(book, progress)
                val bytes = json.encodeToString(payload).toByteArray()
                client.upload(
                    "$progressDir/${book.id}.json",
                    bytes,
                    "application/json",
                )
                lastUploadedChapter[book.id] = progress.chapterIndex
                AppLog.info("WebDAV", "Progress uploaded for ${book.title} @ ch ${progress.chapterIndex}")
            } catch (e: Exception) {
                AppLog.error("WebDAV", "Progress upload failed for ${book.id}: ${e.message}", e)
            }
        }
    }

    /**
     * App-start sweep: fetch every progress JSON, merge the ones that
     * represent strictly-fresher reading than what we have locally.
     *
     * @return number of books updated.
     */
    suspend fun downloadAll(): Int {
        if (!prefs.syncBookProgress.first()) return 0
        val client = createClient() ?: return 0
        val dir = currentDir()
        val progressDir = WebDavLayout.subPath(dir, WebDavLayout.SUBDIR_BOOK_PROGRESS)
        val files = try {
            client.listFiles(progressDir)
        } catch (e: Exception) {
            AppLog.warn("WebDAV", "list bookProgress failed: ${e.message}")
            return 0
        }
        var merged = 0
        for (file in files) {
            if (file.isDirectory || !file.name.endsWith(".json")) continue
            try {
                val raw = client.download("$progressDir/${file.name}")
                if (raw.isEmpty()) continue
                val remote = json.decodeFromString<BookProgress>(String(raw))
                // v2.2：先按跨设备稳定 syncKey 匹配本地书，回退 bookId。
                // 本地书在不同设备 id 不同，靠 syncKey（文件名+大小）才能对上。
                val local = resolveLocalBook(remote) ?: continue
                if (shouldMerge(local, remote)) {
                    bookRepo.update(
                        local.copy(
                            lastReadChapter = remote.chapterIndex,
                            lastReadPosition = remote.chapterPosition,
                            readProgress = remote.totalProgress,
                            lastReadAt = remote.updatedAt,
                        )
                    )
                    lastUploadedChapter[local.id] = remote.chapterIndex
                    merged++
                }
            } catch (e: Exception) {
                AppLog.warn("WebDAV", "Progress merge skipped for ${file.name}: ${e.message}")
            }
        }
        if (merged > 0) AppLog.info("WebDAV", "Merged $merged remote book progresses")
        return merged
    }

    /**
     * v2.2：手动「立即拉取阅读进度」——与 [downloadAll] 共用合并逻辑，但发布
     * 状态到 [WebDavStatusBus] 供 UI 显示「正在匹配…/拉取完成/失败」。
     *
     * @return 更新的书籍数；-1 表示同步未开 / 未配置服务器。
     */
    suspend fun pullProgress(): Int {
        if (!prefs.syncBookProgress.first()) {
            WebDavStatusBus.emit(
                WebDavStatusBus.Status(WebDavStatusBus.Source.PROGRESS, "请先开启同步阅读进度", false)
            )
            return -1
        }
        if (prefs.webDavUrl.first().isBlank()) {
            WebDavStatusBus.emit(
                WebDavStatusBus.Status(WebDavStatusBus.Source.PROGRESS, "请先配置 WebDAV 服务器", false)
            )
            return -1
        }
        WebDavStatusBus.emit(
            WebDavStatusBus.Status(WebDavStatusBus.Source.PROGRESS, "正在匹配本地书籍并拉取进度…", true)
        )
        return try {
            val n = downloadAll()
            WebDavStatusBus.emit(
                WebDavStatusBus.Status(
                    WebDavStatusBus.Source.PROGRESS,
                    if (n > 0) "阅读进度拉取完成，更新 $n 本" else "阅读进度拉取完成，无更新",
                    true,
                )
            )
            n
        } catch (e: Exception) {
            WebDavStatusBus.emit(
                WebDavStatusBus.Status(WebDavStatusBus.Source.PROGRESS, "阅读进度拉取失败：${e.message}", false)
            )
            -1
        }
    }

    /** v2.2：按 syncKey 找本地书；老数据无 syncKey 时回退 bookId。 */
    private suspend fun resolveLocalBook(remote: BookProgress): Book? {
        if (remote.syncKey.isNotBlank()) {
            val all = bookRepo.getAllBooksSync()
            val match = all.firstOrNull { BookProgress.stableSyncKey(it) == remote.syncKey }
            if (match != null) return match
        }
        return bookRepo.getById(remote.bookId)
    }

    /**
     * Merge predicate. The remote wins only when it represents strictly
     * fresher reading: a later chapter, OR same chapter but later
     * position, AND its wall-clock is newer than ours. The wall-clock
     * tiebreaker prevents an older device with stale progress from
     * silently rolling back a newer device's bookmark on app start.
     */
    private fun shouldMerge(local: Book, remote: BookProgress): Boolean {
        if (remote.updatedAt <= local.lastReadAt) return false
        return remote.chapterIndex > local.lastReadChapter ||
            (remote.chapterIndex == local.lastReadChapter &&
                remote.chapterPosition > local.lastReadPosition)
    }

    private suspend fun createClient(): WebDavClient? {
        val url = prefs.webDavUrl.first()
        val user = prefs.webDavUser.first()
        val pass = prefs.webDavPass.first()
        if (url.isBlank()) return null
        return backupRepo.createWebDavClient(url, user, pass)
    }

    private suspend fun currentDir(): String =
        WebDavLayout.normalizeDir(prefs.webDavDir.first())
}
