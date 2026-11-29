package com.morealm.app.presentation.shelf

import com.morealm.app.domain.entity.Book

/** 导入完成后需要在书架中显式展示的稳定实体。 */
sealed interface ShelfImportFocusTarget {
    data class BookTarget(val bookId: String) : ShelfImportFocusTarget
    data class FolderTarget(val folderId: String) : ShelfImportFocusTarget
}

/**
 * 根据当前已经投影到 UI 的顺序计算滚动位置。返回 null 表示 Room/Compose 状态尚未
 * 收敛，调用方应保留请求并在下一次数据更新后重试。
 */
/**
 * v2.2：根据文件夹 id → 父 id 映射，反推出从根到 [folderId]（不含自身）的祖先链。
 * 供导入定位 / 外部跳转文件夹时铺好路径栈，保证逐层返回和面包屑一致。
 * 遇到环形 parent 引用时提前终止，避免死循环。
 */
internal fun buildFolderAncestors(
    folderId: String?,
    parents: Map<String, String?>,
): List<String> {
    if (folderId == null) return emptyList()
    val chain = ArrayDeque<String>()
    val seen = HashSet<String>()
    var cursor = parents[folderId]
    while (cursor != null && cursor !in seen) {
        seen.add(cursor)
        chain.addFirst(cursor)
        cursor = parents[cursor]
    }
    return chain.toList()
}

internal fun resolveShelfImportFocusIndex(
    target: ShelfImportFocusTarget,
    allBooks: List<Book>,
    visibleFolderIds: List<String>,
    visibleBookIds: List<String>,
    currentFolderId: String?,
): Int? {
    return when (target) {
        is ShelfImportFocusTarget.FolderTarget -> {
            if (currentFolderId != null) null else visibleFolderIds.indexOf(target.folderId).takeIf { it >= 0 }
        }
        is ShelfImportFocusTarget.BookTarget -> {
            val book = allBooks.find { it.id == target.bookId } ?: return null
            if (currentFolderId != book.folderId) return null
            val bookIndex = visibleBookIds.indexOf(target.bookId).takeIf { it >= 0 } ?: return null
            bookIndex + if (currentFolderId == null) visibleFolderIds.size else 0
        }
    }
}
