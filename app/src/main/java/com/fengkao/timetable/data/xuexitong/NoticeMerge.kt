package com.fengkao.timetable.data.xuexitong

internal const val VISIBLE_NOTICE_WINDOW_MS: Long = 14L * 86_400_000L

/**
 * 统一判定一条通知是否属于「通知」页可见列表（排除合成作业、作业/评价提醒、已归档与超期历史）。
 * 未读角标、顶栏未读数与「未读」筛选必须共用同一口径，避免显示有未读点进去却空白。
 */
internal fun isVisibleRawNotice(
    notice: XuexitongNotice,
    archivedIds: Set<String> = emptySet(),
    nowMillis: Long = System.currentTimeMillis(),
    maxAgeMillis: Long? = VISIBLE_NOTICE_WINDOW_MS,
): Boolean {
    if (notice.id.startsWith("cw:")) return false
    if (notice.id in archivedIds) return false
    if (notice.category == NoticeCategory.HOMEWORK || notice.category == NoticeCategory.EVALUATION) return false
    if (maxAgeMillis != null && notice.timeMillis > 0L && (nowMillis - notice.timeMillis) > maxAgeMillis) {
        return false
    }
    return true
}

internal data class NoticeMergeResult(
    val notices: List<XuexitongNotice>,
    val newUnread: List<XuexitongNotice>,
    val unreadCount: Int,
)

/**
 * 把「本次抓取」与「本地历史」合并，找出需要推送的新未读。
 * 首次抓取只建立基线，不把历史未读当成新通知。
 */
internal fun mergeNotices(
    fetched: List<XuexitongNotice>,
    old: List<XuexitongNotice>,
    locallyRead: Set<String>,
    firstBaseline: Boolean,
    limit: Int = 100,
    replaceCourseWorks: Boolean = false,
    maxAgeMillis: Long? = null,
    nowMillis: Long = System.currentTimeMillis(),
): NoticeMergeResult {
    val oldIds = old.mapTo(mutableSetOf()) { it.id }
    val fetchedIds = fetched.mapTo(mutableSetOf()) { it.id }
    val keptOld = old.filter { item ->
        item.id !in fetchedIds && !(replaceCourseWorks && item.id.startsWith("cw:"))
    }
    val merged = (fetched + keptOld)
        .filter { item ->
            maxAgeMillis == null ||
                item.id.startsWith("cw:") ||
                item.timeMillis <= 0L ||
                (nowMillis - item.timeMillis) <= maxAgeMillis
        }
        .sortedWith(compareByDescending<XuexitongNotice> { it.timeMillis }.thenBy { it.id })
        .take(limit)
    val newUnread = if (firstBaseline) {
        emptyList()
    } else {
        fetched.filter { !it.id.startsWith("cw:") && it.serverUnread && it.id !in oldIds && it.id !in locallyRead }
    }
    val unreadWindow = maxAgeMillis?.let { minOf(it, VISIBLE_NOTICE_WINDOW_MS) }
    return NoticeMergeResult(
        notices = merged,
        newUnread = newUnread,
        unreadCount = merged.count {
            isVisibleRawNotice(it, nowMillis = nowMillis, maxAgeMillis = unreadWindow) &&
                it.serverUnread &&
                it.id !in locallyRead
        },
    )
}
