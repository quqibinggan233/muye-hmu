package com.fengkao.timetable.data.xuexitong

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

sealed interface XuexitongRefresh {
    data class Success(
        val notices: List<XuexitongNotice>,
        val unreadCount: Int,
        val newUnread: List<XuexitongNotice>,
        /** 本次是首次抓取，只建立基线，不推系统通知。 */
        val firstBaseline: Boolean,
    ) : XuexitongRefresh

    data class NeedLogin(val message: String) : XuexitongRefresh
    data class Failure(val message: String) : XuexitongRefresh
    data object NotConfigured : XuexitongRefresh
}

/**
 * 学习通通知仓库：登录态、通知拉取、本地已读与「新通知」判定。
 *
 * 已读状态只在本机维护：通知列表接口没有稳定的已读回写协议，直接改服务端状态
 * 反而可能影响官方 App。因此「全部已读」是本地覆盖，下一次抓取仍以服务端未读
 * 为准，但已被本地标记的通知不会再计入未读。
 */
class XuexitongRepository(context: Context) {

    private val store = XuexitongStore(context)
    private val cookieJar = XuexitongCookieJar(store.cookies()) { store.saveCookies(it) }
    private val api = XuexitongApi(cookieJar = cookieJar)
    private val mutex = Mutex()

    fun phone(): String = store.phone()

    fun webViewCookies(): List<okhttp3.Cookie> = cookieJar.allCookies()

    fun hasSession(): Boolean =
        store.phone().isNotBlank() && (store.cookies().isNotBlank() || store.password() != null)

    fun sessionExpired(): Boolean = store.sessionExpired()

    fun notices(): List<XuexitongNotice> = store.notices()

    fun localReadIds(): Set<String> = store.localReadIds()

    fun unreadCount(nowMillis: Long = System.currentTimeMillis()): Int {
        val read = store.localReadIds()
        val archived = store.archivedIds()
        return store.notices().count {
            isVisibleRawNotice(it, archivedIds = archived, nowMillis = nowMillis) &&
                it.serverUnread &&
                it.id !in read
        }
    }

    fun lastFetchAt(): Long = store.lastFetchAt()

    fun notifyEnabled(): Boolean = store.notifyEnabled()

    fun setNotifyEnabled(value: Boolean) = store.setNotifyEnabled(value)

    fun evalComment(): String = store.evalComment()

    fun setEvalComment(value: String) = store.setEvalComment(value)

    fun markRead(id: String) {
        store.markLocallyRead(listOf(id))
    }

    fun markAllRead() {
        store.markLocallyRead(store.notices().map { it.id })
    }

    // ---------------------------------------------------------------- 归档 / 已完成

    fun archivedIds(): Set<String> = store.archivedIds()

    /** 归档一条通知：同时视为已读，否则未读角标会一直挂着一条看不见的通知。 */
    fun archive(id: String) {
        store.setArchived(store.archivedIds() + id)
        store.markLocallyRead(listOf(id))
    }

    fun unarchive(id: String) {
        store.setArchived(store.archivedIds() - id)
    }

    /** 归档「全部已读」：把当前所有未读一次性收进归档，列表立刻清爽。 */
    fun archiveAllRead() {
        val read = store.localReadIds()
        val targets = store.notices()
            .filter { !it.serverUnread || it.id in read }
            .map { it.id }
        if (targets.isEmpty()) return
        store.setArchived(store.archivedIds() + targets)
    }

    fun doneTaskKeys(): Set<String> = store.doneTaskKeys() + store.serverDoneTaskKeys()

    fun setTaskDone(key: String, done: Boolean) {
        val keys = store.doneTaskKeys().toMutableSet()
        if (done) {
            keys += key
        } else {
            keys -= key
            val serverKeys = store.serverDoneTaskKeys()
            if (key in serverKeys) {
                store.setServerDoneTaskKeys(serverKeys - key)
            }
        }
        store.setDoneTaskKeys(keys)
    }

    suspend fun login(account: String, password: String): Result<Unit> = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                val name = account.trim()
                if (name.isBlank() || password.isBlank()) {
                    throw IOException("请输入学习通账号和密码")
                }
                val switching = store.phone().isNotBlank() && store.phone() != name
                val previousCookies = cookieJar.dump()
                if (switching) cookieJar.clear()
                val result = api.login(name, password)
                if (!result.ok) {
                    // 换号失败时恢复旧账号的登录态，避免把原有会话一并清掉。
                    if (switching) {
                        cookieJar.load(previousCookies)
                        store.saveCookies(previousCookies)
                    }
                    throw IOException(result.message)
                }
                store.saveLogin(name, password, cookieJar.dump())
                store.setSessionExpired(false)
            }
        }
    }

    suspend fun refresh(deep: Boolean = false): XuexitongRefresh = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!hasSession()) return@withLock XuexitongRefresh.NotConfigured
            try {
                val first = !store.baselineDone()
                val now = System.currentTimeMillis()
                // 只抓取近 2 页通知 + 全量作业列表，避免远古历史通知刷屏
                val pages = if (first || deep) 2 else 1
                val fetchedNotices = fetchWithRelogin(pages)
                val shouldSyncWorks = first || deep || (now - store.lastWorkFetchAt() > 10 * 60_000L)
                val workSync = if (shouldSyncWorks) {
                    runCatching { api.fetchAllHomeworks() }
                        .getOrElse { XuexitongApi.CourseHomeworkSync(emptyList(), emptySet(), succeeded = false) }
                } else {
                    XuexitongApi.CourseHomeworkSync(emptyList(), emptySet(), succeeded = false)
                }
                val fetched = (fetchedNotices + workSync.pendingNotices).distinctBy { it.id }
                val old = store.notices()
                val read = store.localReadIds()
                val merged = mergeNotices(
                    fetched = fetched,
                    old = old,
                    locallyRead = read,
                    firstBaseline = first,
                    limit = 100,
                    replaceCourseWorks = workSync.succeeded,
                    maxAgeMillis = 21L * 86_400_000L,
                    nowMillis = now,
                )
                store.saveNotices(merged.notices)
                store.setLastFetchAt(now)
                val previousServerDone = store.serverDoneTaskKeys()
                val builtTasks = NoticeExtract.buildTasks(merged.notices, now)
                val evalTasks = builtTasks.filter { it.kind == TaskKind.EVALUATION && it.status != TaskStatus.CLOSED }
                val evalKeys = evalTasks.mapTo(mutableSetOf()) { it.key }
                val homeworkKeys = builtTasks.filter { it.kind == TaskKind.HOMEWORK }.mapTo(mutableSetOf()) { it.key }

                val homeworkServerDone: Set<String> = if (workSync.succeeded) {
                    store.setLastWorkFetchAt(now)
                    val pendingWorkIds = workSync.pendingNotices
                        .mapNotNull { NoticeExtract.taskRefOf(it).takeIf { id -> id.isNotBlank() } }
                        .toSet()
                    val pendingSemantics = workSync.pendingNotices
                        .mapNotNull { n ->
                            NoticeExtract.taskSemanticKey(n.sender, n.attachmentName.ifBlank { n.title })
                                .takeIf { it.isNotBlank() }
                        }
                        .toSet()
                    builtTasks.asSequence()
                        .filter { it.kind == TaskKind.HOMEWORK }
                        .filter { t ->
                            val rawRef = NoticeExtract.taskRefOf(t.latest)
                            val wKey = rawRef.takeIf { it.isNotBlank() }?.let { "w:$it" }
                            val sem = NoticeExtract.taskSemanticKey(t.courseName, t.title)
                            val sKey = sem.takeIf { it.isNotBlank() }?.let { "s:$it" }
                            val explicitlyCompleted = (wKey != null && wKey in workSync.completedKeys) ||
                                (sKey != null && sKey in workSync.completedKeys)
                            val matchesPending = (rawRef.isNotBlank() && rawRef in pendingWorkIds) ||
                                (sem.isNotBlank() && sem in pendingSemantics)
                            explicitlyCompleted || (workSync.authoritative && !matchesPending)
                        }
                        .map { it.key }
                        .toSet()
                } else {
                    previousServerDone.filterTo(mutableSetOf()) { it in homeworkKeys }
                }

                val evalServerDone = previousServerDone.filterTo(mutableSetOf()) { it in evalKeys }
                if (shouldSyncWorks && evalTasks.isNotEmpty()) {
                    val evalStatus = runCatching { api.checkEvaluationsSubmitted(evalTasks) }.getOrDefault(emptyMap())
                    for ((key, submitted) in evalStatus) {
                        if (submitted) evalServerDone += key else evalServerDone -= key
                    }
                    Log.d("HmuEvalSync", "checked=${evalStatus.size} done=${evalServerDone.size}")
                }
                store.setServerDoneTaskKeys(homeworkServerDone + evalServerDone)
                if (fetched.isNotEmpty()) store.setBaselineDone()
                store.setSessionExpired(false)
                XuexitongRefresh.Success(
                    notices = merged.notices,
                    unreadCount = unreadCount(now),
                    newUnread = merged.newUnread,
                    firstBaseline = first,
                )
            } catch (e: XuexitongSessionExpired) {
                store.setSessionExpired(true)
                XuexitongRefresh.NeedLogin(e.message ?: "学习通登录已失效，请重新登录")
            } catch (e: Exception) {
                XuexitongRefresh.Failure(e.message ?: "学习通通知抓取失败")
            }
        }
    }

    private fun <T> runWithRelogin(block: () -> T): T {
        return try {
            block()
        } catch (first: XuexitongSessionExpired) {
            val phone = store.phone()
            val password = store.password() ?: throw first
            val result = api.login(phone, password)
            if (!result.ok) throw XuexitongSessionExpired("学习通登录已失效，请重新登录")
            store.saveCookies(cookieJar.dump())
            store.setSessionExpired(false)
            block()
        }
    }

    private fun fetchWithRelogin(pages: Int): List<XuexitongNotice> =
        runWithRelogin { api.fetchNotices(maxPages = pages) }

    suspend fun fetchSchedule(
        onLog: (String) -> Unit = {},
    ): Result<XuexitongSchedulePayload> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val phone = store.phone()
            if (phone.isBlank() || (store.cookies().isBlank() && store.password() == null)) {
                return@withContext Result.failure(XuexitongSessionExpired("请先登录学习通账号"))
            }
            try {
                onLog("连接超星学习通个人课表（kb.chaoxing.com）…")
                val payload = runWithRelogin {
                    api.fetchScheduleFull(account = phone) { week, total ->
                        if (week == 1 || week == total || week % 5 == 0) {
                            onLog("同步学习通课表进度：$week / $total 周…")
                        }
                    }
                }
                store.saveCookies(cookieJar.dump())
                store.setSessionExpired(false)
                Result.success(payload)
            } catch (e: XuexitongSessionExpired) {
                store.setSessionExpired(true)
                Result.failure(e)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    suspend fun logout() = withContext(Dispatchers.IO) {
        mutex.withLock {
            cookieJar.clear()
            store.clear()
        }
    }
}
