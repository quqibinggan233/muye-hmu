package com.fengkao.timetable.data.xuexitong

import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class XuexitongLoginResult(val ok: Boolean, val message: String)

class XuexitongSessionExpired(message: String = "学习通登录已失效，请重新登录") : IOException(message)

/**
 * 学习通（超星）只读接口：手机号/账号 + 密码登录，以及通知中心列表。
 *
 * 协议参考 DanMo661/Xuexitong-mcp（MIT）：登录走 passport2.chaoxing.com/fanyalogin，
 * 通知走 notice.chaoxing.com/pc/notice/getNoticeList，列表正文 content 即全文。
 */
class XuexitongApi(
    private val passportBase: String = "https://passport2.chaoxing.com",
    private val noticeBase: String = "https://notice.chaoxing.com",
    private val cookieJar: XuexitongCookieJar,
    client: OkHttpClient? = null,
    private val kbBase: String = "https://kb.chaoxing.com",
) {

    private val http: OkHttpClient = (client ?: OkHttpClient())
        .newBuilder()
        .cookieJar(cookieJar)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    fun login(account: String, password: String): XuexitongLoginResult {
        val form = FormBody.Builder()
            .add("fid", "-1")
            .add("uname", XuexitongCrypto.encrypt(account))
            .add("password", XuexitongCrypto.encrypt(password))
            .add("refer", "https%3A%2F%2Fi.chaoxing.com")
            .add("t", "true")
            .add("forbidotherlogin", "0")
            .add("validate", "")
            .add("doubleFactorLogin", "0")
            .add("independentId", "0")
            .build()
        val request = Request.Builder()
            .url(passportBase.trimEnd('/') + "/fanyalogin")
            .header("User-Agent", USER_AGENT)
            .post(form)
            .build()
        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                return XuexitongLoginResult(false, "登录服务暂时不可用（${response.code}）")
            }
            val json = runCatching { JSONObject(body) }.getOrNull()
                ?: return XuexitongLoginResult(
                    false,
                    if (body.trimStart().startsWith("<")) "学习通触发了安全验证，请稍后重试或先在官方 App 登录一次"
                    else "登录响应异常，请检查网络",
                )
            val ok = json.optBoolean("status", false)
            val message = json.optString("msg2").ifBlank {
                if (ok) "登录成功" else "账号或密码错误"
            }
            return XuexitongLoginResult(ok, message)
        }
    }

    /** 读取最近的通知（默认最多两页），列表已按服务端顺序倒序返回。 */
    fun fetchNotices(maxPages: Int = 2): List<XuexitongNotice> {
        val result = mutableListOf<XuexitongNotice>()
        var lastId = ""
        var page = 0
        while (page < maxPages.coerceAtLeast(1)) {
            val form = FormBody.Builder()
                .add("type", "0")
                .add("notice_type", "0")
                .add("lastValue", lastId)
                .add("sort", "0")
                .add("folderUUID", "")
                .add("kw", "")
                .add("startTime", "")
                .add("endTime", "")
                .add("gKw", "")
                .add("gName", "")
                .add("year", "")
                .add("tag", "")
                .add("fidsCode", "")
                .add("filterSenderPuids", "")
                .add("filterTags", "")
                .build()
            val request = Request.Builder()
                .url(noticeBase.trimEnd('/') + "/pc/notice/getNoticeList")
                .header("User-Agent", USER_AGENT)
                .header("Referer", "https://notice.chaoxing.com/pc/notice/myNotice")
                .post(form)
                .build()
            http.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.request.url.host.contains("passport") ||
                    body.trimStart().startsWith("<")
                ) {
                    throw XuexitongSessionExpired()
                }
                if (!response.isSuccessful) throw IOException("通知服务暂时不可用（${response.code}）")
                val json = runCatching { JSONObject(body) }.getOrNull()
                    ?: throw IOException("通知接口返回异常")
                if (!json.optBoolean("status", false)) {
                    val message = json.optString("msg")
                    if (message.contains("登录") || message.contains("失效") || message.contains("未授权")) {
                        throw XuexitongSessionExpired()
                    }
                    throw IOException(message.ifBlank { "通知接口返回失败" })
                }
                val notices = json.optJSONObject("notices") ?: JSONObject()
                val list = notices.optJSONArray("list") ?: JSONArray()
                for (i in 0 until list.length()) {
                    list.optJSONObject(i)?.let { result += parseNotice(it) }
                }
                val next = notices.optString("lastGetId")
                val lastPage = notices.optBoolean("lastPage", false)
                page++
                if (lastPage || next.isBlank() || next == lastId || list.length() == 0) {
                    lastId = ""
                    page = maxPages
                } else {
                    lastId = next
                }
            }
        }
        return result.distinctBy { it.id }
    }

    private fun parseNotice(item: JSONObject): XuexitongNotice {
        val title = NoticeFormat.stripHtml(text(item, "title"))
        val content = NoticeFormat.stripHtml(text(item, "content"))
        val sender = NoticeFormat.stripHtml(text(item, "createrName"))
        val timeText = text(item, "completeTime")
        val id = listOf("idCode", "uuid", "id", "noticeId", "noticeid", "notice_id", "noticeID")
            .map { text(item, it) }
            .firstOrNull { it.isNotBlank() }
            ?: hashOf("$title|$timeText|$sender")
        val numericNoticeId = listOf("id", "noticeId", "noticeid", "notice_id", "noticeID")
            .map { text(item, it).trim() }
            .mapNotNull { it.toIntOrNull() }
            .firstOrNull { it > 0 }
        val attachment = parseAttachment(text(item, "attachment"))
        return XuexitongNotice(
            id = id,
            title = title,
            content = content,
            sender = sender,
            timeText = timeText,
            timeMillis = NoticeFormat.parseTime(timeText),
            serverUnread = isUnread(item),
            category = NoticeFormat.classify(title, content),
            deadline = NoticeFormat.extractDeadline(title, content),
            attachmentName = attachment?.name.orEmpty(),
            attachmentUrl = attachment?.url.orEmpty(),
            attachmentKind = attachment?.kind.orEmpty(),
            attachmentSize = attachment?.size.orEmpty(),
            numericNoticeId = numericNoticeId,
        )
    }

    private data class Attachment(
        val name: String,
        val url: String,
        val kind: String,
        val size: String,
    )

    private fun parseAttachment(raw: String): Attachment? {
        if (raw.isBlank() || raw == "[]" || raw == "null") return null
        val items = runCatching {
            when {
                raw.trimStart().startsWith("[") -> {
                    val arr = JSONArray(raw)
                    (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
                }
                else -> listOf(JSONObject(raw))
            }
        }.getOrNull().orEmpty()
        if (items.isEmpty()) return null

        val webs = items.mapNotNull { it.optJSONObject("att_web") }
        val preferredWeb = webs.firstOrNull { w ->
            val u = w.optString("url")
            u.contains("intoexamorwork", ignoreCase = true) ||
                u.contains("doHomeWork", ignoreCase = true) ||
                u.contains("goQuestionnaireInfo", ignoreCase = true) ||
                u.contains("goQuestion", ignoreCase = true)
        } ?: webs.firstOrNull()
        if (preferredWeb != null) {
            return Attachment(
                name = preferredWeb.optString("title").ifBlank { preferredWeb.optString("atypeName") },
                url = unescapeHtmlUrl(preferredWeb.optString("url")),
                kind = preferredWeb.optString("examOrWork").ifBlank { "work" },
                size = "",
            )
        }
        val disk = items.firstNotNullOfOrNull { it.optJSONObject("att_clouddisk") } ?: return null
        return Attachment(
            name = disk.optString("name"),
            url = unescapeHtmlUrl(disk.optString("downPath")),
            kind = "file",
            size = disk.optString("fileSize"),
        )
    }

    private fun unescapeHtmlUrl(raw: String): String =
        raw.trim().replace("&amp;", "&")

    internal data class CourseHomeworkSync(
        val pendingNotices: List<XuexitongNotice>,
        val completedKeys: Set<String>,
        val succeeded: Boolean,
        val authoritative: Boolean = false,
    )

    /**
     * 补充从学习通「全局待办作业页（stu-work）」+「各课程作业列表（stucoursemiddle + workEnc + mooc2/work/list）」
     * 同步完整作业状态与截止时间：
     * - 全局 `stu-work` 成功时以学习通官方「我的作业」列表为准，只保留未提交项并同步已完成状态；
     * - 仅当全局列表不可用时才回退逐门课程拉取。
     */
    internal fun fetchAllHomeworks(
        moocBase: String = "https://mooc1.chaoxing.com",
        moocApiBase: String = "https://mooc1-api.chaoxing.com",
        mooc2Base: String = "https://mooc2-ans.chaoxing.com",
        maxCourses: Int = 35,
    ): CourseHomeworkSync {
        val now = System.currentTimeMillis()
        val globalSync = runCatching {
            val stuWorkUrl = moocApiBase.trimEnd('/') + "/work/stu-work"
            val req = Request.Builder()
                .url(stuWorkUrl)
                .header("User-Agent", USER_AGENT)
                .header("Referer", stuWorkUrl)
                .get()
                .build()
            val html = http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use ""
                val body = resp.body?.string().orEmpty()
                if (resp.request.url.host.contains("passport") || body.contains("fanyalogin")) "" else body
            }
            if (html.isBlank()) CourseHomeworkSync(emptyList(), emptySet(), false)
            else parseGlobalStuWorkHtml(html, now, moocApiBase.trimEnd('/'))
        }.getOrElse { CourseHomeworkSync(emptyList(), emptySet(), false) }

        if (globalSync.succeeded) {
            return globalSync.copy(authoritative = true)
        }

        val cleanMoocBase = moocBase.trimEnd('/')
        val cleanMooc2Base = mooc2Base.trimEnd('/')
        val courses = fetchEnrolledCourseList(cleanMooc2Base).filterNot { it.ended }.take(maxCourses)
        val perCourseSyncs = mutableListOf<CourseHomeworkSync>()
        if (courses.isNotEmpty()) {
            val detailBudget = AtomicInteger(MAX_HOMEWORK_DETAIL_FETCHES)
            val pool = Executors.newFixedThreadPool(4)
            try {
                val tasks = courses.map { course ->
                    Callable<CourseHomeworkSync?> {
                        runCatching {
                            fetchSingleCourseHomeworks(cleanMoocBase, cleanMooc2Base, course, now, detailBudget)
                        }.getOrNull()
                    }
                }
                pool.invokeAll(tasks).forEach { fut ->
                    runCatching { fut.get() }.getOrNull()?.let { perCourseSyncs += it }
                }
            } finally {
                pool.shutdownNow()
            }
        }

        val completedKeys = LinkedHashSet<String>()
        perCourseSyncs.forEach { completedKeys += it.completedKeys }

        val mergedPending = LinkedHashMap<String, XuexitongNotice>()
        val seenSemantic = HashSet<String>()
        val seenWorkIds = HashSet<String>()
        fun addPending(n: XuexitongNotice) {
            val workId = NoticeExtract.taskRefOf(n)
            val courseName = n.sender
            val workTitle = n.attachmentName.ifBlank { n.title }
            val semantic = NoticeExtract.taskSemanticKey(courseName, workTitle)
            if (workId.isNotBlank() && "w:$workId" in completedKeys) return
            if (semantic.isNotBlank() && "s:$semantic" in completedKeys) return
            if (workId.isNotBlank() && !seenWorkIds.add(workId)) return
            if (semantic.isNotBlank() && !seenSemantic.add(semantic)) return
            mergedPending[n.id] = n
        }
        perCourseSyncs.forEach { sync -> sync.pendingNotices.forEach(::addPending) }

        val anySucceeded = perCourseSyncs.any { it.succeeded }
        return CourseHomeworkSync(
            pendingNotices = mergedPending.values.toList(),
            completedKeys = completedKeys,
            succeeded = anySucceeded,
            authoritative = false,
        )
    }

    fun fetchCourseHomeworks(
        moocBase: String = "https://mooc1.chaoxing.com",
        mooc2Base: String = "https://mooc2-ans.chaoxing.com",
        maxCourses: Int = 35,
    ): List<XuexitongNotice> =
        fetchAllHomeworks(moocBase = moocBase, mooc2Base = mooc2Base, maxCourses = maxCourses).pendingNotices

    private fun fetchEnrolledCourseList(cleanMooc2Base: String): List<EnrolledCourse> {
        val referer = "$cleanMooc2Base/mooc2-ans/visit/interaction"
        val getUrl = "$cleanMooc2Base/mooc2-ans/visit/courselistdata?courseType=1&courseFolderId=0&query=&superstarClass=&pageHeader=0"
        val getHtml = runCatching {
            val req = Request.Builder()
                .url(getUrl)
                .header("User-Agent", USER_AGENT)
                .header("Referer", referer)
                .get()
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) "" else resp.body?.string().orEmpty().let { body ->
                    if (resp.request.url.host.contains("passport") || body.contains("fanyalogin")) "" else body
                }
            }
        }.getOrDefault("")
        val fromGet = parseEnrolledCourses(getHtml)
        if (fromGet.isNotEmpty()) return fromGet

        val postUrl = "$cleanMooc2Base/mooc2-ans/visit/courselistdata"
        val form = FormBody.Builder()
            .add("courseType", "1")
            .add("courseFolderId", "0")
            .add("query", "")
            .add("superstarClass", "")
            .add("pageHeader", "0")
            .build()
        val postHtml = runCatching {
            val req = Request.Builder()
                .url(postUrl)
                .header("User-Agent", USER_AGENT)
                .header("Referer", referer)
                .post(form)
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) "" else resp.body?.string().orEmpty().let { body ->
                    if (resp.request.url.host.contains("passport") || body.contains("fanyalogin")) "" else body
                }
            }
        }.getOrDefault("")
        return parseEnrolledCourses(postHtml)
    }

    private fun fetchSingleCourseHomeworks(
        cleanMoocBase: String,
        cleanMooc2Base: String,
        course: EnrolledCourse,
        nowMillis: Long,
        detailBudget: AtomicInteger,
    ): CourseHomeworkSync {
        val middleUrl = "$cleanMoocBase/visit/stucoursemiddle" +
            "?courseid=${course.courseId}&clazzid=${course.clazzId}&cpi=${course.cpi}&ismooc2=1&v=2"
        val middleReq = Request.Builder()
            .url(middleUrl)
            .header("User-Agent", USER_AGENT)
            .header("Referer", "$cleanMooc2Base/mooc2-ans/visit/interaction")
            .get()
            .build()
        val middleHtml = http.newCall(middleReq).execute().use { resp ->
            if (!resp.isSuccessful) "" else resp.body?.string().orEmpty().let { body ->
                if (resp.request.url.host.contains("passport") || body.contains("fanyalogin")) "" else body
            }
        }

        val workEnc = extractHiddenInputValue(middleHtml, "workEnc")
        val openc = extractHiddenInputValue(middleHtml, "openc")
        val stuEnc = extractHiddenInputValue(middleHtml, "enc")

        val workUrl = if (workEnc.isNotBlank()) {
            "$cleanMoocBase/mooc2/work/list?courseId=${course.courseId}&classId=${course.clazzId}" +
                "&cpi=${course.cpi}&ut=s&openc=$openc&enc=$workEnc&t=$nowMillis&stuenc=$stuEnc&isdisplaytable=2"
        } else if (middleHtml.isBlank()) {
            "$cleanMoocBase/mooc2/work/list?courseId=${course.courseId}&classId=${course.clazzId}&cpi=${course.cpi}&ut=s"
        } else {
            // stucoursemiddle 加载成功但未生成 workEnc，说明该课未开启作业模块
            return CourseHomeworkSync(emptyList(), emptySet(), succeeded = true)
        }

        val workReq = Request.Builder()
            .url(workUrl)
            .header("User-Agent", USER_AGENT)
            .header("Referer", middleUrl)
            .get()
            .build()
        val workHtml = http.newCall(workReq).execute().use { resp ->
            if (!resp.isSuccessful) "" else resp.body?.string().orEmpty().let { body ->
                if (resp.request.url.host.contains("passport") || body.contains("fanyalogin")) "" else body
            }
        }
        if (workHtml.isBlank() || workHtml.contains("没有此页面访问权限")) {
            return CourseHomeworkSync(emptyList(), emptySet(), succeeded = false)
        }

        val parsed = parseCourseWorkListResult(
            courseId = course.courseId,
            clazzId = course.clazzId,
            cpi = course.cpi,
            courseName = course.name,
            html = workHtml,
            nowMillis = nowMillis,
            moocBase = cleanMoocBase,
        )
        if (parsed.pendingNotices.isEmpty()) return parsed

        val enriched = parsed.pendingNotices.map { notice ->
            if (notice.deadline != null || notice.attachmentUrl.isBlank() || detailBudget.get() <= 0) {
                notice
            } else if (detailBudget.getAndDecrement() > 0) {
                enrichNoticeDeadlineFromDetail(notice, workUrl, nowMillis)
            } else {
                notice
            }
        }
        return parsed.copy(pendingNotices = enriched)
    }

    private fun enrichNoticeDeadlineFromDetail(
        notice: XuexitongNotice,
        referer: String,
        nowMillis: Long,
    ): XuexitongNotice {
        val detailHtml = runCatching {
            val req = Request.Builder()
                .url(notice.attachmentUrl)
                .header("User-Agent", USER_AGENT)
                .header("Referer", referer)
                .get()
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) "" else resp.body?.string().orEmpty()
            }
        }.getOrDefault("")
        val deadlineText = parseHomeworkDetailDeadline(detailHtml, nowMillis) ?: return notice
        val updatedContent = notice.content + "\n结束时间：$deadlineText"
        return notice.copy(
            content = updatedContent,
            deadline = deadlineText,
        )
    }

    internal data class EnrolledCourse(
        val courseId: String,
        val clazzId: String,
        val cpi: String,
        val name: String,
        val ended: Boolean = false,
    )

    internal fun extractHiddenInputValue(html: String, inputId: String): String {
        if (html.isBlank()) return ""
        val escaped = Regex.escape(inputId)
        val p1 = Regex("""<input\b[^>]*\bid=["']$escaped["'][^>]*\bvalue=["']([^"']*)["']""", RegexOption.IGNORE_CASE)
        val p2 = Regex("""<input\b[^>]*\bvalue=["']([^"']*)["'][^>]*\bid=["']$escaped["']""", RegexOption.IGNORE_CASE)
        return p1.find(html)?.groupValues?.getOrNull(1)?.trim()
            ?: p2.find(html)?.groupValues?.getOrNull(1)?.trim()
            ?: ""
    }

    internal fun parseEnrolledCourses(html: String): List<EnrolledCourse> {
        if (html.isBlank()) return emptyList()
        val found = LinkedHashMap<String, EnrolledCourse>()

        // 1. 新版 courselistdata 主结构：stucoursemiddle?courseid=...&clazzid=...&cpi=...
        val middleRegex = Regex(
            """stucoursemiddle\?courseid=(\d+)&(?:amp;)?clazzid=(\d+)&(?:amp;)?cpi=(\d+)""",
            RegexOption.IGNORE_CASE,
        )
        val courseNameRegex = Regex(
            """class=["'][^"']*course-name[^"']*["'][^>]*?(?:title=["']([^"']+)["']|>([^<]+)<)""",
            RegexOption.IGNORE_CASE,
        )
        for (m in middleRegex.findAll(html)) {
            val cid = m.groupValues[1]
            val clazz = m.groupValues[2]
            val cpi = m.groupValues[3]
            val seg = html.substring(m.range.last + 1, (m.range.last + 2500).coerceAtMost(html.length))
            val nm = courseNameRegex.find(seg)?.let {
                NoticeFormat.stripHtml(it.groupValues[1].ifBlank { it.groupValues[2] })
            }.orEmpty()
            if (nm.isBlank()) continue
            val ended = seg.contains("已结课") || seg.contains("已结束")
            found.putIfAbsent("${cid}_$clazz", EnrolledCourse(cid, clazz, cpi, nm, ended))
        }

        // 2. 兼容旧版 <li courseId="..." clazzId="..." cpi="...">
        val liRegex = Regex("""<li\b[^>]*>[\s\S]*?</li>""", RegexOption.IGNORE_CASE)
        val cidRegex = Regex("""(?:courseId|data-courseid)=["'](\d+)["']""", RegexOption.IGNORE_CASE)
        val clazzRegex = Regex("""(?:clazzId|classId|data-clazzid)=["'](\d+)["']""", RegexOption.IGNORE_CASE)
        val cpiRegex = Regex("""(?:cpi|personId|data-cpi)=["'](\d+)["']""", RegexOption.IGNORE_CASE)
        for (m in liRegex.findAll(html)) {
            val block = m.value
            val cid = cidRegex.find(block)?.groupValues?.getOrNull(1) ?: continue
            val clazz = clazzRegex.find(block)?.groupValues?.getOrNull(1) ?: continue
            val cpi = cpiRegex.find(block)?.groupValues?.getOrNull(1).orEmpty()
            val nm = courseNameRegex.find(block)?.let {
                NoticeFormat.stripHtml(it.groupValues[1].ifBlank { it.groupValues[2] })
            }.orEmpty()
            if (nm.isBlank()) continue
            val ended = block.contains("已结课") || block.contains("已结束")
            found.putIfAbsent("${cid}_$clazz", EnrolledCourse(cid, clazz, cpi, nm, ended))
        }
        return found.values.sortedBy { if (it.ended) 1 else 0 }
    }

    internal fun parseGlobalStuWorkHtml(
        html: String,
        nowMillis: Long = System.currentTimeMillis(),
        moocApiBase: String = "https://mooc1-api.chaoxing.com",
    ): CourseHomeworkSync {
        if (html.isBlank()) return CourseHomeworkSync(emptyList(), emptySet(), succeeded = false)
        val pending = mutableListOf<XuexitongNotice>()
        val completedKeys = LinkedHashSet<String>()
        val liRegex = Regex("""<li\b[^>]*>[\s\S]*?</li>""", RegexOption.IGNORE_CASE)
        val dataAttrRegex = Regex("""\bdata=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        val hrefAttrRegex = Regex("""\bhref=["']([^"']*work[^"']*)["']""", RegexOption.IGNORE_CASE)
        val workIdRegex = Regex("""(?:workId|courseWorkId|workAnswerId)=(\d+)""", RegexOption.IGNORE_CASE)
        val pRegex = Regex("""<p\b[^>]*>([\s\S]*?)</p>""", RegexOption.IGNORE_CASE)
        val spanRegex = Regex("""<span\b[^>]*class=["']([^"']*)["'][^>]*>([\s\S]*?)</span>""", RegexOption.IGNORE_CASE)

        var sawWorkLi = false
        for (m in liRegex.findAll(html)) {
            val li = m.value
            val rawUrl = unescapeHtmlUrl(
                dataAttrRegex.find(li)?.groupValues?.getOrNull(1)
                    ?: hrefAttrRegex.find(li)?.groupValues?.getOrNull(1)
                    ?: continue
            )
            if (rawUrl.isBlank() || (!rawUrl.contains("work", ignoreCase = true) && !rawUrl.contains("task", ignoreCase = true))) {
                continue
            }
            sawWorkLi = true
            val paragraphs = pRegex.findAll(li).map { NoticeFormat.stripHtml(it.groupValues[1]) }.filter { it.isNotBlank() }.toList()
            val workTitle = Regex("""class=["'][^"']*(?:overHidden|workName|tit)[^"']*["'][^>]*>([\s\S]*?)</(?:p|div|span|a)>""", RegexOption.IGNORE_CASE)
                .find(li)?.groupValues?.getOrNull(1)?.let(NoticeFormat::stripHtml)
                ?.takeIf { it.isNotBlank() }
                ?: paragraphs.firstOrNull().orEmpty()
            if (workTitle.isBlank()) continue

            var statusText = Regex("""class=["'][^"']*status[^"']*["'][^>]*>([\s\S]*?)</(?:p|span|div)>""", RegexOption.IGNORE_CASE)
                .find(li)?.groupValues?.getOrNull(1)?.let(NoticeFormat::stripHtml).orEmpty()
            var timeText = Regex("""class=["'][^"']*(?:time|endTime|deadline)[^"']*["'][^>]*>([\s\S]*?)</(?:p|span|div)>""", RegexOption.IGNORE_CASE)
                .find(li)?.groupValues?.getOrNull(1)?.let(NoticeFormat::stripHtml).orEmpty()
            var courseName = Regex("""class=["'][^"']*(?:course|subject|source)[^"']*["'][^>]*>([\s\S]*?)</(?:p|span|div)>""", RegexOption.IGNORE_CASE)
                .find(li)?.groupValues?.getOrNull(1)?.let(NoticeFormat::stripHtml).orEmpty()

            if (statusText.isBlank() || timeText.isBlank() || courseName.isBlank()) {
                for (sm in spanRegex.findAll(li)) {
                    val cls = sm.groupValues[1].lowercase()
                    val txt = NoticeFormat.stripHtml(sm.groupValues[2])
                    if (txt.isBlank()) continue
                    if (statusText.isBlank() && ("status" in cls || isKnownStatusText(txt))) {
                        statusText = txt
                    } else if (timeText.isBlank() && ("剩余" in txt || "截止" in txt || Regex("""\d{2}-\d{2}\s+\d{2}:\d{2}""").containsMatchIn(txt))) {
                        timeText = txt
                    } else if (courseName.isBlank() && txt != workTitle && txt != statusText && txt != timeText && !txt.startsWith("剩余")) {
                        courseName = txt
                    }
                }
            }
            val liText = NoticeFormat.stripHtml(li)
            if (statusText.isBlank()) {
                statusText = listOf(
                    "未提交", "未交", "待提交", "待做", "打回", "重做", "进行中",
                    "已完成", "待批阅", "已批阅", "已提交", "批阅中", "已过期", "已截止", "已结束",
                ).firstOrNull { it in liText }.orEmpty()
            }
            if (courseName.isBlank()) {
                courseName = Regex("""《([^》]{1,40})》""").find(liText)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            }
            if (courseName.isBlank()) {
                courseName = paragraphs.drop(1).firstOrNull {
                    it != statusText && it != timeText && !isKnownStatusText(it) && !it.startsWith("剩余")
                }.orEmpty()
            }
            courseName = courseName.trim().removePrefix("《").removeSuffix("》").trim()

            val workId = workIdRegex.find(rawUrl)?.groupValues?.getOrNull(1).orEmpty()
            val semantic = NoticeExtract.taskSemanticKey(courseName, workTitle)
            if (isServerCompletedStatus(statusText)) {
                if (workId.isNotBlank()) completedKeys += "w:$workId"
                if (semantic.isNotBlank()) completedKeys += "s:$semantic"
                continue
            }
            if (isServerExpiredStatus(statusText) || !isServerPendingStatus(statusText)) continue

            val fullUrl = when {
                rawUrl.startsWith("http", ignoreCase = true) -> rawUrl
                rawUrl.startsWith("/") -> "$moocApiBase$rawUrl"
                else -> "$moocApiBase/$rawUrl"
            }
            val parsedEnd = parseWorkTimeToEndText(timeText, nowMillis)
            val content = buildString {
                if (courseName.isNotBlank()) append("课程名称：").append(courseName).append('\n')
                append("作业名称：").append(workTitle)
                if (statusText.isNotBlank()) append("\n状态：").append(statusText)
                if (timeText.isNotBlank()) append('\n').append(timeText)
                if (parsedEnd != null) append("\n结束时间：").append(parsedEnd)
                append("\n你的作业仍未提交")
            }
            val idSuffix = workId.ifBlank { hashOf("$courseName|$workTitle").take(12) }
            pending += XuexitongNotice(
                id = "cw:sw_$idSuffix",
                title = if (courseName.isNotBlank()) "作业:《$courseName》$workTitle" else "作业:$workTitle",
                content = content,
                sender = courseName.ifBlank { "学习通作业" },
                timeText = timeText,
                timeMillis = nowMillis,
                serverUnread = false,
                category = NoticeCategory.HOMEWORK,
                deadline = parsedEnd ?: NoticeFormat.extractDeadline(workTitle, content),
                attachmentName = workTitle,
                attachmentUrl = fullUrl,
                attachmentKind = "work",
            )
        }
        val succeeded = sawWorkLi || html.contains("stu-work", ignoreCase = true) || html.contains("全部作业") || html.contains("暂无作业")
        return CourseHomeworkSync(pending, completedKeys, succeeded)
    }

    internal fun parseCourseWorkListHtml(
        courseId: String,
        clazzId: String,
        cpi: String,
        courseName: String,
        html: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): List<XuexitongNotice> =
        parseCourseWorkListResult(courseId, clazzId, cpi, courseName, html, nowMillis).pendingNotices

    internal fun parseCourseWorkListResult(
        courseId: String,
        clazzId: String,
        cpi: String,
        courseName: String,
        html: String,
        nowMillis: Long = System.currentTimeMillis(),
        moocBase: String = "https://mooc1.chaoxing.com",
    ): CourseHomeworkSync {
        if (html.isBlank()) return CourseHomeworkSync(emptyList(), emptySet(), succeeded = false)
        val items = mutableListOf<XuexitongNotice>()
        val completedKeys = LinkedHashSet<String>()
        val liRegex = Regex("""<li\b[^>]*\bdata=["']([^"']+)["'][^>]*>([\s\S]*?)</li>""", RegexOption.IGNORE_CASE)
        val titleRegex = Regex("""class=["'][^"']*overHidden2[^"']*["'][^>]*>([\s\S]*?)</p>""", RegexOption.IGNORE_CASE)
        val firstPRegex = Regex("""<p\b[^>]*>([\s\S]*?)</p>""", RegexOption.IGNORE_CASE)
        val statusRegex = Regex("""class=["'][^"']*status[^"']*["'][^>]*>([\s\S]*?)</p>""", RegexOption.IGNORE_CASE)
        val timeRegex = Regex("""class=["'][^"']*time[^"']*["'][^>]*>([\s\S]*?)</div>""", RegexOption.IGNORE_CASE)
        val workIdRegex = Regex("""(?:workId|courseWorkId|workAnswerId)=(\d+)""", RegexOption.IGNORE_CASE)

        for (m in liRegex.findAll(html)) {
            val rawUrl = unescapeHtmlUrl(m.groupValues[1])
            val body = m.groupValues[2]
            val workTitle = (titleRegex.find(body) ?: firstPRegex.find(body))
                ?.groupValues?.getOrNull(1)?.let(NoticeFormat::stripHtml).orEmpty()
            if (workTitle.isBlank()) continue
            val statusText = statusRegex.find(body)?.groupValues?.getOrNull(1)?.let(NoticeFormat::stripHtml).orEmpty()
            val workId = workIdRegex.find(rawUrl)?.groupValues?.getOrNull(1).orEmpty()
            val semantic = NoticeExtract.taskSemanticKey(courseName, workTitle)
            if (isServerCompletedStatus(statusText)) {
                if (workId.isNotBlank()) completedKeys += "w:$workId"
                if (semantic.isNotBlank()) completedKeys += "s:$semantic"
                continue
            }
            if (isServerExpiredStatus(statusText)) continue

            val timeText = timeRegex.find(body)?.groupValues?.getOrNull(1)?.let(NoticeFormat::stripHtml).orEmpty()
            val resolvedId = workId.ifBlank { hashOf("$courseId|$workTitle").take(12) }
            val fullUrl = when {
                rawUrl.startsWith("http", ignoreCase = true) -> rawUrl
                rawUrl.startsWith("/") -> "$moocBase$rawUrl"
                else -> "$moocBase/$rawUrl"
            }
            val parsedEnd = parseWorkTimeToEndText(timeText, nowMillis)
            val content = buildString {
                append("课程名称：").append(courseName)
                append("\n作业名称：").append(workTitle)
                if (statusText.isNotBlank()) append("\n状态：").append(statusText)
                if (timeText.isNotBlank()) append('\n').append(timeText)
                if (parsedEnd != null) append("\n结束时间：").append(parsedEnd)
                append("\n你的作业仍未提交")
            }
            items += XuexitongNotice(
                id = "cw:${courseId}_$resolvedId",
                title = "作业:《$courseName》$workTitle",
                content = content,
                sender = courseName,
                timeText = timeText,
                timeMillis = nowMillis,
                serverUnread = false,
                category = NoticeCategory.HOMEWORK,
                deadline = parsedEnd ?: NoticeFormat.extractDeadline(workTitle, content),
                attachmentName = workTitle,
                attachmentUrl = fullUrl,
                attachmentKind = "work",
            )
        }
        return CourseHomeworkSync(items, completedKeys, succeeded = true)
    }

    internal fun parseHomeworkDetailDeadline(
        html: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): String? {
        if (html.isBlank()) return null
        val text = NoticeFormat.stripHtml(html)
        val range = Regex(
            """作答时间\s*[:：]\s*((?:\d{4}-)?\d{1,2}-\d{1,2}\s+\d{1,2}:\d{2})\s*(?:至|到|-)\s*((?:\d{4}-)?\d{1,2}-\d{1,2}\s+\d{1,2}:\d{2})"""
        ).find(text)?.groupValues?.getOrNull(2)?.trim()
            ?: Regex("""(?:截止时间|结束时间)\s*[:：]\s*((?:\d{4}-)?\d{1,2}-\d{1,2}\s+\d{1,2}:\d{2})""")
                .find(text)?.groupValues?.getOrNull(1)?.trim()
            ?: return null
        return parseWorkTimeToEndText(range, nowMillis)
    }

    internal fun parseWorkTimeToEndText(raw: String, nowMillis: Long): String? {
        if (raw.isBlank()) return null
        val rem = Regex("""剩余\s*(?:(\d+)\s*天)?\s*(?:(\d+)\s*个?小时)?\s*(?:(\d+)\s*分(?:钟)?)?""").find(raw)
        if (rem != null) {
            val days = rem.groupValues[1].toLongOrNull() ?: 0L
            val hours = rem.groupValues[2].toLongOrNull() ?: 0L
            val mins = rem.groupValues[3].toLongOrNull() ?: 0L
            if (days > 0L || hours > 0L || mins > 0L) {
                val endMs = nowMillis + days * 86_400_000L + hours * 3_600_000L + mins * 60_000L
                val dt = Instant.ofEpochMilli(endMs).atZone(BEIJING_ZONE).toLocalDateTime()
                return dt.format(END_DT_FORMATTER)
            }
        }
        Regex("""(\d{4}-\d{1,2}-\d{1,2}\s+\d{1,2}:\d{2})""").find(raw)?.groupValues?.getOrNull(1)?.let { full ->
            val parts = full.trim().split(Regex("""\s+"""))
            if (parts.size == 2) {
                val d = parts[0].split("-").mapNotNull { it.toIntOrNull() }
                val t = parts[1].split(":").mapNotNull { it.toIntOrNull() }
                if (d.size == 3 && t.size == 2) {
                    return runCatching {
                        LocalDateTime.of(d[0], d[1], d[2], t[0], t[1]).format(END_DT_FORMATTER)
                    }.getOrNull()
                }
            }
        }
        Regex("""(\d{1,2})-(\d{1,2})\s+(\d{1,2}):(\d{2})""").find(raw)?.let { m ->
            val month = m.groupValues[1].toIntOrNull() ?: return@let
            val day = m.groupValues[2].toIntOrNull() ?: return@let
            val hour = m.groupValues[3].toIntOrNull() ?: return@let
            val min = m.groupValues[4].toIntOrNull() ?: return@let
            val ref = Instant.ofEpochMilli(nowMillis).atZone(BEIJING_ZONE)
            var dt = runCatching { LocalDateTime.of(ref.year, month, day, hour, min) }.getOrNull() ?: return@let
            if (dt.atZone(BEIJING_ZONE).toInstant().toEpochMilli() < nowMillis - 60L * 86_400_000L) {
                dt = dt.plusYears(1)
            }
            return dt.format(END_DT_FORMATTER)
        }
        return null
    }

    private fun isServerCompletedStatus(status: String): Boolean {
        val s = status.trim()
        if (s.isEmpty()) return false
        if ("打回" in s || "重做" in s || "未交" in s || "未提交" in s || "待提交" in s || "待做" in s) return false
        return "已完成" in s || "待批阅" in s || "已批阅" in s || "已提交" in s || "批阅中" in s
    }

    private fun isServerExpiredStatus(status: String): Boolean =
        "已过期" in status || "已截止" in status || "已结束" in status

    private fun isServerPendingStatus(status: String): Boolean =
        "未提交" in status || "未交" in status || "待提交" in status || "待做" in status ||
            "进行中" in status || "打回" in status || "重做" in status

    private fun isKnownStatusText(status: String): Boolean =
        isServerCompletedStatus(status) || isServerExpiredStatus(status) || isServerPendingStatus(status)

    /**
     * 解析学习通评价表页面 HTML，判断该评价是否已提交/已结束：
     * - 存在可见的提交按钮（`.contsubmit` / `a.save` 提交 / `onclick` 提交）→ `false`（待评价）；
     * - 无提交按钮且为有效评价详情/状态页 → `true`（已提交或已结束）；
     * - 登录页、502/504 网关异常或未知页面 → `null`（不误判）。
     */
    internal fun parseEvaluationSubmitted(html: String): Boolean? {
        if (html.isBlank()) return null
        if (html.contains("fanyalogin", ignoreCase = true) ||
            html.contains("passport2.chaoxing.com", ignoreCase = true) ||
            html.contains("502 Bad Gateway", ignoreCase = true) ||
            html.contains("504 Gateway", ignoreCase = true) ||
            html.contains("<title>用户登录</title>")
        ) {
            return null
        }
        val cleanHtml = html
            .replace(Regex("""<script\b[\s\S]*?</script>""", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("""<style\b[\s\S]*?</style>""", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("""<!--[\s\S]*?-->"""), " ")

        val contSubmits = Regex("""<div\b[^>]*class=["'][^"']*contsubmit[^"']*["'][^>]*>""", RegexOption.IGNORE_CASE)
            .findAll(cleanHtml)
            .toList()
        val hasHiddenContSubmit = contSubmits.any {
            it.value.contains(Regex("""display\s*:\s*none""", RegexOption.IGNORE_CASE))
        }
        val activeContSubmit = contSubmits.any {
            !it.value.contains(Regex("""display\s*:\s*none""", RegexOption.IGNORE_CASE))
        }
        val activeSaveLink = !hasHiddenContSubmit &&
            Regex("""<a\b[^>]*class=["'][^"']*\bsave\b[^"']*["'][^>]*>[^<]*提交""", RegexOption.IGNORE_CASE)
                .findAll(cleanHtml)
                .any { !it.value.contains(Regex("""display\s*:\s*none""", RegexOption.IGNORE_CASE)) }
        val activeOnclickSubmit = !hasHiddenContSubmit &&
            Regex("""<(?:button|a)\b[^>]*onclick=["'][^"']*(?:submit|save)[^"']*["'][^>]*>[^<]*提交""", RegexOption.IGNORE_CASE)
                .containsMatchIn(cleanHtml)
        if (activeContSubmit || activeSaveLink || activeOnclickSubmit) {
            return false
        }

        val validEvalPage = cleanHtml.contains("评价表详情") ||
            cleanHtml.contains("评价表标题") ||
            cleanHtml.contains("记分星级评定题") ||
            cleanHtml.contains("all_score") ||
            cleanHtml.contains("q_score_num") ||
            cleanHtml.contains("已评价") ||
            cleanHtml.contains("已完成评价") ||
            cleanHtml.contains("您已完成") ||
            cleanHtml.contains("评价已结束") ||
            cleanHtml.contains("已截止") ||
            cleanHtml.contains("不可重复")
        return if (validEvalPage) true else null
    }

    internal fun extractJsRedirectUrl(html: String, baseUrl: String): String? {
        val backUrl = Regex("""var\s+backUrl\s*=\s*['"]([^'"]+)['"]""")
            .find(html)?.groupValues?.getOrNull(1)?.trim()
            ?: Regex("""window\.location(?:\.replace)?\(\s*['"]([^'"]+)['"]\s*\)""")
                .find(html)?.groupValues?.getOrNull(1)?.trim()
            ?: return null
        if (backUrl.isBlank()) return null
        val resolved = when {
            backUrl.startsWith("https://", ignoreCase = true) -> backUrl
            backUrl.startsWith("http://", ignoreCase = true) -> "https://" + backUrl.substring(7)
            backUrl.startsWith("/") -> {
                val schemeHost = Regex("""^(https?://[^/]+)""").find(baseUrl)?.groupValues?.getOrNull(1) ?: return null
                schemeHost + backUrl
            }
            else -> return null
        }
        val host = Regex("""^https?://([^/:?#]+)""").find(resolved)?.groupValues?.getOrNull(1)?.lowercase() ?: return null
        if (host != "chaoxing.com" && !host.endsWith(".chaoxing.com")) return null
        return if (resolved.contains("/pj/newesMobile/goQuestionnaireInfo", ignoreCase = true) &&
            !resolved.contains("isMobile=", ignoreCase = true)
        ) {
            val sep = if ('?' in resolved) '&' else '?'
            "$resolved${sep}isMobile=1"
        } else {
            resolved
        }
    }

    internal fun checkEvaluationSubmitted(rawUrl: String): Boolean? {
        val trimmed = rawUrl.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
            return null
        }
        var currentUrl = if (trimmed.startsWith("http://", ignoreCase = true) &&
            (trimmed.contains(".chaoxing.com", ignoreCase = true) || trimmed.contains(".cldisk.com", ignoreCase = true))
        ) {
            "https://" + trimmed.substring(7)
        } else {
            trimmed
        }
        return runCatching {
            var hop = 0
            while (hop < 3) {
                hop++
                var retry502 = false
                var nextRedirect: String? = null
                var finalParsed: Boolean? = null
                val req = Request.Builder()
                    .url(currentUrl)
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                    .header("Upgrade-Insecure-Requests", "1")
                    .get()
                    .build()
                http.newCall(req).execute().use { resp ->
                    val finalUrl = resp.request.url.toString()
                    val body = resp.body?.string().orEmpty()
                    val bouncedLogin = finalUrl.contains("passport2.chaoxing.com", ignoreCase = true) ||
                        finalUrl.contains("fanyalogin", ignoreCase = true)
                    if ((resp.code == 502 || resp.code == 504) && hop == 1) {
                        retry502 = true
                        return@use
                    }
                    if (!resp.isSuccessful || bouncedLogin) {
                        return@use
                    }
                    val parsed = parseEvaluationSubmitted(body)
                    if (parsed != null) {
                        finalParsed = parsed
                        return@use
                    }
                    nextRedirect = extractJsRedirectUrl(body, finalUrl)
                }
                if (retry502) {
                    Thread.sleep(400)
                    continue
                }
                if (finalParsed != null) return@runCatching finalParsed
                val next = nextRedirect ?: return@runCatching null
                currentUrl = next
            }
            null
        }.getOrNull()
    }

    internal fun checkEvaluationsSubmitted(
        tasks: List<TaskItem>,
        maxCheck: Int = 12,
    ): Map<String, Boolean> {
        val targets = tasks
            .filter { it.kind == TaskKind.EVALUATION && it.latest.attachmentUrl.isNotBlank() }
            .take(maxCheck)
        if (targets.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, Boolean>()
        for ((idx, task) in targets.withIndex()) {
            if (idx > 0) Thread.sleep(150)
            checkEvaluationSubmitted(task.latest.attachmentUrl)?.let { out[task.key] = it }
        }
        return out
    }

    private fun isUnread(item: JSONObject): Boolean {
        val value = item.opt("isread") ?: return true
        if (value == JSONObject.NULL) return true
        return when (value) {
            is Boolean -> !value
            is Number -> value.toInt() == 0
            is String -> value == "0" || value.equals("false", ignoreCase = true)
            else -> true
        }
    }

    private fun text(item: JSONObject, key: String): String {
        val value = item.opt(key) ?: return ""
        return if (value == JSONObject.NULL) "" else value.toString()
    }

    private fun hashOf(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    /**
     * 从超星学习通个人课表（kb.chaoxing.com）按周次拉取整学期课表与作息配置。
     *
     * 按周顺序请求，避免并发触发风控；连续 4 周无课时提前结束。
     */
    fun fetchScheduleFull(
        account: String = "",
        onProgress: (week: Int, total: Int) -> Unit = { _, _ -> },
    ): XuexitongSchedulePayload {
        val firstPage = fetchKbWeek(week = 1)
        val totalWeeks = firstPage.maxWeek.coerceIn(1, MAX_KB_WEEKS)
        onProgress(1, totalWeeks)

        val weekly = mutableListOf(1 to firstPage.lessons)
        var consecutiveEmpty = if (firstPage.lessons.isEmpty()) 1 else 0

        for (w in 2..totalWeeks) {
            val page = fetchKbWeek(week = w)
            onProgress(w, totalWeeks)
            if (page.lessons.isEmpty()) {
                consecutiveEmpty++
                if (consecutiveEmpty >= EMPTY_WEEK_STOP_THRESHOLD) break
            } else {
                consecutiveEmpty = 0
                weekly += w to page.lessons
            }
        }
        return XuexitongScheduleParser.buildPayload(
            account = account,
            firstPage = firstPage,
            weeklyLessons = weekly,
        )
    }

    private fun fetchKbWeek(week: Int): XuexitongScheduleParser.KbPageResult {
        val base = kbBase.trimEnd('/')
        val url = "$base/pc/curriculum/getMyLessons"
        val body = okhttp3.FormBody.Builder()
            .add("week", week.toString())
            .build()
        val request = okhttp3.Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Origin", base)
            .header("Referer", "$base/pc/curriculum/schedule")
            .header("X-Requested-With", "XMLHttpRequest")
            .post(body)
            .build()
        http.newCall(request).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val finalUrl = resp.request.url.toString()
            if (finalUrl.contains("passport2.chaoxing.com", ignoreCase = true) ||
                finalUrl.contains("fanyalogin", ignoreCase = true)
            ) {
                throw XuexitongSessionExpired("学习通登录已失效，请重新登录")
            }
            if (!resp.isSuccessful) {
                throw java.io.IOException("学习通课表请求失败（HTTP ${resp.code}）")
            }
            return XuexitongScheduleParser.parseKbResponse(raw)
        }
    }

    internal companion object {
        const val MAX_KB_WEEKS = 25
        const val EMPTY_WEEK_STOP_THRESHOLD = 4
        private const val MAX_HOMEWORK_DETAIL_FETCHES = 12
        private val BEIJING_ZONE: ZoneId = ZoneId.of("Asia/Shanghai")
        private val END_DT_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/118.0.0.0 Mobile Safari/537.36"
    }
}
