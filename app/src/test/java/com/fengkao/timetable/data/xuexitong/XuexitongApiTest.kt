package com.fengkao.timetable.data.xuexitong

import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class XuexitongApiTest {

    private lateinit var server: MockWebServer
    private lateinit var jar: XuexitongCookieJar
    private lateinit var api: XuexitongApi

    @Before
    fun setup() {
        server = MockWebServer()
        server.start()
        jar = XuexitongCookieJar()
        api = XuexitongApi(
            passportBase = server.url("/").toString().trimEnd('/'),
            noticeBase = server.url("/").toString().trimEnd('/'),
            cookieJar = jar,
            client = OkHttpClient(),
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun loginPostsEncryptedCredentialsAndPersistsCookies() {
        server.enqueue(
            MockResponse()
                .setHeader("Set-Cookie", "_uid=123; Domain=chaoxing.com; Path=/")
                .setBody("""{"status":true}""")
        )

        val result = api.login("13800138000", "test1234")
        assertTrue(result.ok)

        val request = server.takeRequest()
        assertEquals("/fanyalogin", request.path)
        assertEquals("POST", request.method)
        val params = formParams(request.body.readUtf8())
        assertEquals("-1", params["fid"])
        assertEquals(XuexitongCrypto.encrypt("13800138000"), params["uname"])
        assertEquals(XuexitongCrypto.encrypt("test1234"), params["password"])
        assertEquals("0", params["doubleFactorLogin"])
    }

    private fun formParams(body: String): Map<String, String> =
        body.split("&").filter { it.isNotBlank() }.associate { pair ->
            val parts = pair.split("=", limit = 2)
            java.net.URLDecoder.decode(parts[0], "UTF-8") to
                java.net.URLDecoder.decode(parts.getOrElse(1) { "" }, "UTF-8")
        }

    @Test
    fun loginFailureKeepsServerMessage() {
        server.enqueue(MockResponse().setBody("""{"status":false,"msg2":"用户名或密码错误"}"""))
        val result = api.login("13800138000", "wrong")
        assertFalse(result.ok)
        assertEquals("用户名或密码错误", result.message)
    }

    @Test
    fun fetchNoticesParsesRealWorldFields() {
        server.enqueue(
            MockResponse().setBody(
                """
                {"status":true,"notices":{"lastPage":true,"lastGetId":"cursor","list":[
                  {"idCode":"ID-UNREAD","uuid":"UUID-1","title":"作业:《软件工程》第三章作业",
                   "content":"<p>课程名称：软件工程</p><p>结束时间：2026-11-01 23:00</p>",
                   "createrName":"莫知远","completeTime":"2026-10-22 17:15:24","isread":0},
                  {"idCode":"ID-READ","uuid":"UUID-2","title":"《数据库原理》调课通知",
                   "content":"本周三的课程调整到本周六","createrName":"黄本立",
                   "completeTime":"2026-10-21 12:12:14","isread":1}
                ]}}
                """.trimIndent()
            )
        )

        val notices = api.fetchNotices(maxPages = 1)
        assertEquals(2, notices.size)
        val unread = notices.first { it.id == "ID-UNREAD" }
        assertEquals("作业:《软件工程》第三章作业", unread.title)
        assertEquals("课程名称：软件工程\n结束时间：2026-11-01 23:00", unread.content)
        assertEquals("莫知远", unread.sender)
        assertTrue(unread.serverUnread)
        assertEquals(NoticeCategory.HOMEWORK, unread.category)
        assertEquals("2026-11-01 23:00", unread.deadline)
        assertTrue(unread.timeMillis > 0)

        val read = notices.first { it.id == "ID-READ" }
        assertFalse(read.serverUnread)

        val request = server.takeRequest()
        assertEquals("/pc/notice/getNoticeList", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("type=0"))
        assertTrue(body.contains("lastValue="))
    }

    @Test
    fun fetchNoticesUsesUuidWhenIdCodeMissing() {
        server.enqueue(
            MockResponse().setBody(
                """{"status":true,"notices":{"lastPage":true,"list":[
                   {"uuid":"ONLY-UUID","title":"通知","content":"正文","completeTime":"2026-10-22 10:00"}
                ]}}"""
            )
        )
        val notices = api.fetchNotices(maxPages = 1)
        assertEquals("ONLY-UUID", notices.single().id)
        assertEquals(null, notices.single().numericNoticeId)
    }

    @Test
    fun fetchNoticesExtractsPositiveNumericNoticeIdSeparatelyFromIdCode() {
        server.enqueue(
            MockResponse().setBody(
                """
                {"status":true,"notices":{"lastPage":true,"list":[
                  {"id":987654,"idCode":"ID-UNREAD","title":"开课通知","content":"正文","completeTime":"2026-10-22 10:00"},
                  {"id":"abc-not-int","noticeId":"0","idCode":"ID-ZERO","title":"零值","content":"正文","completeTime":"2026-10-22 09:00"}
                ]}}
                """.trimIndent()
            )
        )
        val notices = api.fetchNotices(maxPages = 1)
        assertEquals(2, notices.size)
        val first = notices.first { it.id == "ID-UNREAD" }
        assertEquals(987654, first.numericNoticeId)
        val second = notices.first { it.id == "ID-ZERO" }
        assertEquals(null, second.numericNoticeId)
    }

    @Test(expected = XuexitongSessionExpired::class)
    fun loginRedirectHtmlBecomesSessionExpired() {
        server.enqueue(MockResponse().setBody("<html><title>用户登录</title></html>"))
        api.fetchNotices(maxPages = 1)
    }

    @Test
    fun fetchNoticesParsesWorkAttachment() {
        server.enqueue(
            MockResponse().setBody(
                """
                {"status":true,"notices":{"lastPage":true,"list":[
                  {"idCode":"WORK-1","title":"作业督促通知","content":"课程名称：软件工程",
                   "createrName":"学习通知","completeTime":"2026-10-22 17:15:24","isread":0,
                   "attachment":"[{\"attachmentType\":25,\"att_web\":{\"title\":\"第三章作业\",\"url\":\"https://example.com/work\",\"examOrWork\":\"work\"}}]"}
                ]}}
                """.trimIndent()
            )
        )
        val notice = api.fetchNotices(maxPages = 1).single()
        assertEquals("第三章作业", notice.attachmentName)
        assertEquals("https://example.com/work", notice.attachmentUrl)
        assertEquals("work", notice.attachmentKind)
    }

    @Test
    fun fetchNoticesParsesCloudDiskAttachment() {
        server.enqueue(
            MockResponse().setBody(
                """
                {"status":true,"notices":{"lastPage":true,"list":[
                  {"idCode":"FILE-1","title":"课件已上传","content":"详见附件",
                   "completeTime":"2026-10-22 10:00","isread":1,
                   "attachment":"[{\"attachmentType\":18,\"att_clouddisk\":{\"name\":\"第四讲.pdf\",\"fileSize\":\"4.2MB\",\"downPath\":\"https://example.com/file\"}}]"}
                ]}}
                """.trimIndent()
            )
        )
        val notice = api.fetchNotices(maxPages = 1).single()
        assertEquals("第四讲.pdf", notice.attachmentName)
        assertEquals("4.2MB", notice.attachmentSize)
        assertEquals("file", notice.attachmentKind)
    }

    @Test
    fun emptyNoticeListIsSuccessful() {
        server.enqueue(
            MockResponse().setBody("""{"status":true,"notices":{"lastPage":true,"list":[]}}""")
        )
        assertTrue(api.fetchNotices(maxPages = 1).isEmpty())
    }

    private fun newKbApi(): XuexitongApi = XuexitongApi(
        passportBase = server.url("/").toString().trimEnd('/'),
        noticeBase = server.url("/").toString().trimEnd('/'),
        cookieJar = XuexitongCookieJar(),
        kbBase = server.url("/").toString().trimEnd('/'),
    )

    @Test
    fun parseLessonTimesParsesRangesAndSkipsMalformed() {
        val raw = org.json.JSONArray(listOf("08:00-08:45", "8:55-9:40", "", "invalid", "14:00~14:45"))
        val parsed = XuexitongScheduleParser.parseLessonTimes(raw)
        assertEquals(3, parsed.size)
        assertEquals(1, parsed[0].period)
        assertEquals("08:00", parsed[0].startText())
        assertEquals("08:45", parsed[0].endText())
        assertEquals(2, parsed[1].period)
        assertEquals("08:55", parsed[1].startText())
        assertEquals(5, parsed[2].period)
        assertEquals("14:00", parsed[2].startText())
        assertEquals("14:45", parsed[2].endText())
    }

    @Test
    fun compressWeeksFormatsRangesAndSingles() {
        assertEquals("", XuexitongScheduleParser.compressWeeks(emptyList()))
        assertEquals("5周", XuexitongScheduleParser.compressWeeks(listOf(5)))
        assertEquals("1-3周", XuexitongScheduleParser.compressWeeks(listOf(3, 1, 2, 2)))
        assertEquals("1-4,6,8-9周", XuexitongScheduleParser.compressWeeks(listOf(1, 2, 3, 4, 6, 8, 9)))
    }

    @Test
    fun fetchScheduleFullAggregatesWeeksMetadataAndTimes() {
        val mondayDate = java.time.LocalDate.of(2026, 3, 2)
        val firstWeekMs = mondayDate.atStartOfDay(java.time.ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli()
        val courseJson =
            """{"lessonId":101,"dayOfWeek":1,"beginNumber":1,"length":2,"location":"E101","teacherName":"李四","name":"高等数学"}"""

        server.enqueue(
            MockResponse().setBody(
                """
                {"result":1,"data":{
                  "curriculum":{"schoolYear":"2025-2026","semester":2,"maxWeek":3,"firstWeekDate":$firstWeekMs,"userName":"张三","lessonTimeConfigArray":["08:00-08:45","08:55-09:40"]},
                  "lessonArray":[$courseJson]
                }}
                """.trimIndent()
            )
        )
        server.enqueue(
            MockResponse().setBody(
                """
                {"result":1,"data":{
                  "curriculum":{"schoolYear":"2025-2026","semester":2,"maxWeek":3,"firstWeekDate":$firstWeekMs,"userName":"张三","lessonTimeConfigArray":["08:00-08:45","08:55-09:40"]},
                  "lessonArray":[]
                }}
                """.trimIndent()
            )
        )
        server.enqueue(
            MockResponse().setBody(
                """
                {"result":1,"data":{
                  "curriculum":{"schoolYear":"2025-2026","semester":2,"maxWeek":3,"firstWeekDate":$firstWeekMs,"userName":"张三","lessonTimeConfigArray":["08:00-08:45","08:55-09:40"]},
                  "lessonArray":[$courseJson]
                }}
                """.trimIndent()
            )
        )

        val payload = newKbApi().fetchScheduleFull(account = "13800138000")
        assertEquals(3, server.requestCount)
        val weeksRequested = (1..3).map {
            val req = server.takeRequest()
            assertEquals("/pc/curriculum/getMyLessons", req.path)
            formParams(req.body.readUtf8())["week"]
        }
        assertEquals(listOf("1", "2", "3"), weeksRequested)

        assertEquals(com.fengkao.timetable.data.TermSpec(2025, 2), payload.term)
        assertEquals(mondayDate, payload.termStartDate)
        assertEquals(3, payload.maxWeek)
        assertEquals(2, payload.periodTimes.size)
        assertEquals("张三", payload.schedule.student.name)
        assertEquals("13800138000", payload.schedule.student.studentId)
        val block = payload.schedule.courses.single()
        assertEquals("高等数学", block.name)
        assertEquals(1, block.startPeriod)
        assertEquals(2, block.endPeriod)
        assertEquals(listOf(1, 3), block.weeks)
        assertEquals("1,3周", block.weeksText)
    }

    @Test
    fun fetchScheduleFullStopsAfterFourConsecutiveEmptyWeeks() {
        val courseJson =
            """{"lessonId":"A1","dayOfWeek":3,"beginNumber":3,"length":2,"location":"B202","teacherName":"王五","name":"大学物理"}"""
        server.enqueue(
            MockResponse().setBody(
                """{"result":1,"data":{"curriculum":{"schoolYear":"2025-2026","semester":1,"maxWeek":20},"lessonArray":[$courseJson]}}"""
            )
        )
        repeat(4) {
            server.enqueue(
                MockResponse().setBody(
                    """{"result":1,"data":{"curriculum":{"schoolYear":"2025-2026","semester":1,"maxWeek":20},"lessonArray":[]}}"""
                )
            )
        }

        val payload = newKbApi().fetchScheduleFull(account = "13800138000")
        assertEquals(5, server.requestCount)
        assertEquals(listOf(1), payload.schedule.courses.single().weeks)
    }

    @Test(expected = XuexitongSessionExpired::class)
    fun fetchScheduleFullHtmlLoginTriggersSessionExpired() {
        server.enqueue(MockResponse().setBody("<html><title>用户登录</title></html>"))
        newKbApi().fetchScheduleFull()
    }

    @Test(expected = XuexitongSessionExpired::class)
    fun fetchScheduleFullAuthJsonTriggersSessionExpired() {
        server.enqueue(MockResponse().setBody("""{"result":0,"msg":"用户未登录"}"""))
        newKbApi().fetchScheduleFull()
    }

    @Test
    fun parseEnrolledCoursesAndCourseWorkListHtmlExtractsPendingWorks() {
        val courseHtml = """
            <ul>
              <li courseId="24001" clazzId="98001" personId="55001">
                <span class="course-name" title="生物化学（2026-2027-1）">生物化学（2026-2027-1）</span>
              </li>
            </ul>
        """.trimIndent()
        val courses = api.parseEnrolledCourses(courseHtml)
        assertEquals(1, courses.size)
        assertEquals("24001", courses[0].courseId)
        assertEquals("98001", courses[0].clazzId)
        assertEquals("55001", courses[0].cpi)
        assertEquals("生物化学（2026-2027-1）", courses[0].name)

        val workHtml = """
            <ul>
              <li data="/mooc2/work/dowork?courseId=24001&amp;classId=98001&amp;workId=777111&amp;enc=abc">
                <p class="overHidden2 fl">实验报告一</p>
                <p class="status fl">未交</p>
                <div class="time noticetime">剩余 2 天</div>
              </li>
              <li data="/mooc2/work/dowork?courseId=24001&amp;classId=98001&amp;workId=777222&amp;enc=def">
                <p class="overHidden2 fl">已完成作业</p>
                <p class="status fl">已完成</p>
              </li>
            </ul>
        """.trimIndent()
        val parsed = api.parseCourseWorkListHtml("24001", "98001", "55001", "生物化学（2026-2027-1）", workHtml, 1000L)
        assertEquals(1, parsed.size)
        assertEquals("cw:24001_777111", parsed[0].id)
        assertEquals("实验报告一", parsed[0].attachmentName)
        assertEquals("https://mooc1.chaoxing.com/mooc2/work/dowork?courseId=24001&classId=98001&workId=777111&enc=abc", parsed[0].attachmentUrl)
    }

    @Test
    fun parseEnrolledCoursesSupportsStucoursemiddleAndOrdersActiveFirst() {
        val html = """
            <ul>
              <li>
                <a href="https://mooc1.chaoxing.com/visit/stucoursemiddle?courseid=1001&amp;clazzid=2001&amp;cpi=3001">
                  <span class="course-name" title="已结课程">已结课程</span>
                </a>
                <span class="state">已结课</span>
              </li>
              <li>
                <a href="https://mooc1.chaoxing.com/visit/stucoursemiddle?courseid=1002&amp;clazzid=2002&amp;cpi=3002">
                  <span class="course-name" title="生物化学">生物化学</span>
                </a>
              </li>
            </ul>
        """.trimIndent()
        val courses = api.parseEnrolledCourses(html)
        assertEquals(2, courses.size)
        assertEquals("生物化学", courses[0].name)
        assertEquals(false, courses[0].ended)
        assertEquals("已结课程", courses[1].name)
        assertEquals(true, courses[1].ended)
    }

    @Test
    fun extractHiddenInputAndDetailDeadlineAndGlobalStuWork() {
        val middleHtml = """
            <input type="hidden" id="enc" value="enc_123" />
            <input value="openc_456" type="hidden" id="openc" />
            <input type="hidden" id="workEnc" value="work_789" />
        """.trimIndent()
        assertEquals("enc_123", api.extractHiddenInputValue(middleHtml, "enc"))
        assertEquals("openc_456", api.extractHiddenInputValue(middleHtml, "openc"))
        assertEquals("work_789", api.extractHiddenInputValue(middleHtml, "workEnc"))

        val now = java.time.ZonedDateTime.parse("2026-11-26T10:00:00+08:00[Asia/Shanghai]").toInstant().toEpochMilli()
        val detailHtml = "<p>作答时间：11-26 08:00 至 12-05 23:55</p>"
        assertEquals("2026-12-05 23:55", api.parseHomeworkDetailDeadline(detailHtml, now))

        val stuWorkHtml = """
            <ul class="stu-work">
              <li data="/mooc2/work/dowork?courseId=10&amp;classId=20&amp;workId=8881&amp;enc=x">
                <p class="overHidden">第三章课后作业</p>
                <span class="courseName">生物化学</span>
                <span class="status">未交</span>
                <span class="time">剩余 2天 3小时</span>
              </li>
              <li data="/mooc2/work/dowork?courseId=10&amp;classId=20&amp;workId=8882&amp;enc=y">
                <p class="overHidden">第二章课后作业</p>
                <span class="courseName">生物化学</span>
                <span class="status">待批阅</span>
              </li>
            </ul>
        """.trimIndent()
        val sync = api.parseGlobalStuWorkHtml(stuWorkHtml, now)
        assertTrue(sync.succeeded)
        assertEquals(1, sync.pendingNotices.size)
        assertEquals("cw:sw_8881", sync.pendingNotices[0].id)
        assertEquals("2026-11-28 13:00", sync.pendingNotices[0].deadline)
        assertTrue("w:8882" in sync.completedKeys)
    }

    @Test
    fun fetchAllHomeworksUsesAuthoritativeStuWorkAndSupportsPerCourseFallback() {
        val base = server.url("/").toString().trimEnd('/')
        // 1. stu-work 成功时以权威未提交列表为准（自动剥离《》且不再抓历史课程）
        server.enqueue(
            MockResponse().setBody(
                """
                <ul class="stu-work">
                  <li data="/mooc2/work/dowork?courseId=501&amp;classId=601&amp;workId=9001&amp;enc=e1">
                    <p class="overHidden">作业一</p>
                    <span class="course">《大学英语》</span>
                    <span class="status">未提交</span>
                  </li>
                  <li data="/mooc2/work/dowork?courseId=501&amp;classId=601&amp;workId=9002&amp;enc=e2">
                    <p class="overHidden">作业二</p>
                    <span class="course">《大学英语》</span>
                    <span class="status">待批阅</span>
                  </li>
                </ul>
                """.trimIndent()
            )
        )
        val authSync = api.fetchAllHomeworks(moocBase = base, moocApiBase = base, mooc2Base = base)
        assertTrue(authSync.succeeded)
        assertTrue(authSync.authoritative)
        assertEquals(1, authSync.pendingNotices.size)
        assertEquals("cw:sw_9001", authSync.pendingNotices[0].id)
        assertEquals("大学英语", authSync.pendingNotices[0].sender)
        assertTrue("w:9002" in authSync.completedKeys)

        // 2. stu-work 失败时回退逐门在修课程 + stucoursemiddle(workEnc) + 详情页截止时间
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(
            MockResponse().setBody(
                """
                <a href="$base/visit/stucoursemiddle?courseid=501&amp;clazzid=601&amp;cpi=701">
                  <span class="course-name" title="大学英语">大学英语</span>
                </a>
                """.trimIndent()
            )
        )
        server.enqueue(
            MockResponse().setBody(
                """
                <input type="hidden" id="enc" value="se1" />
                <input type="hidden" id="openc" value="op1" />
                <input type="hidden" id="workEnc" value="we1" />
                """.trimIndent()
            )
        )
        server.enqueue(
            MockResponse().setBody(
                """
                <ul>
                  <li data="$base/mooc2/work/dowork?courseId=501&amp;classId=601&amp;workId=9001&amp;enc=we1">
                    <p class="overHidden2 fl">作业一</p>
                    <p class="status fl">未交</p>
                  </li>
                </ul>
                """.trimIndent()
            )
        )
        server.enqueue(
            MockResponse().setBody("<p>作答时间：11-26 09:00 至 12-01 22:00</p>")
        )

        val fallbackSync = api.fetchAllHomeworks(moocBase = base, moocApiBase = base, mooc2Base = base)
        assertTrue(fallbackSync.succeeded)
        assertEquals(false, fallbackSync.authoritative)
        assertEquals(1, fallbackSync.pendingNotices.size)
        assertEquals("cw:501_9001", fallbackSync.pendingNotices[0].id)
        assertEquals("2026-12-01 22:00", fallbackSync.pendingNotices[0].deadline)
    }

    @Test
    fun mergeNoticesPrunesOldNoticesWhenMaxAgeSet() {
        val now = 30L * 86_400_000L
        val oldReal = XuexitongNotice(
            id = "old_1",
            title = "一个月前通知",
            content = "",
            sender = "课程",
            timeText = "",
            timeMillis = 1L * 86_400_000L,
            serverUnread = false,
            category = NoticeCategory.ANNOUNCEMENT,
        )
        val freshReal = oldReal.copy(id = "fresh_1", title = "三天前通知", timeMillis = 27L * 86_400_000L)
        val merged = mergeNotices(
            fetched = listOf(freshReal),
            old = listOf(oldReal),
            locallyRead = emptySet(),
            firstBaseline = false,
            maxAgeMillis = 14L * 86_400_000L,
            nowMillis = now,
        )
        assertEquals(listOf("fresh_1"), merged.notices.map { it.id })
    }

    @Test
    fun mergeNoticesReplacesStaleCourseWorksWhenRequested() {
        val oldCw = XuexitongNotice(
            id = "cw:501_9002",
            title = "旧作业",
            content = "",
            sender = "课程",
            timeText = "",
            timeMillis = 1000L,
            serverUnread = false,
            category = NoticeCategory.HOMEWORK,
        )
        val oldReal = XuexitongNotice(
            id = "real_1",
            title = "真实通知",
            content = "",
            sender = "课程",
            timeText = "",
            timeMillis = 900L,
            serverUnread = true,
            category = NoticeCategory.ANNOUNCEMENT,
        )
        val merged = mergeNotices(
            fetched = emptyList(),
            old = listOf(oldCw, oldReal),
            locallyRead = emptySet(),
            firstBaseline = false,
            replaceCourseWorks = true,
        )
        assertEquals(listOf("real_1"), merged.notices.map { it.id })
    }

    @Test
    fun parseEvaluationSubmittedDistinguishesPendingSubmittedAndErrorPages() {
        val pendingHtml = """
            <div>评价表详情 总分 100</div>
            <div class="pad10 contsubmit">
              <a class="save">提交</a>
            </div>
        """.trimIndent()
        assertEquals(false, api.parseEvaluationSubmitted(pendingHtml))

        val submittedHtml = """
            <div>评价表详情</div>
            <div>评价表标题：课堂教学学生评价表</div>
            <span class="all_score">总分</span><span class="q_score_num">100</span>
        """.trimIndent()
        assertEquals(true, api.parseEvaluationSubmitted(submittedHtml))

        val hiddenSubmitHtml = """
            <div>评价表详情 总分</div>
            <div class="pad10 contsubmit" style="display: none;"><a class="save">提交</a></div>
        """.trimIndent()
        assertEquals(true, api.parseEvaluationSubmitted(hiddenSubmitHtml))

        assertEquals(true, api.parseEvaluationSubmitted("<div>您已完成评价，不可重复提交</div>"))
        assertEquals(null, api.parseEvaluationSubmitted("<html><head><title>502 Bad Gateway</title></head></html>"))
        assertEquals(null, api.parseEvaluationSubmitted("<html><title>用户登录</title></html>"))
    }

    @Test
    fun extractJsRedirectUrlHandlesChaoxingBackUrlAndRejectsExternalHosts() {
        val redirectHtml = """
            <html><head><title>跳转中</title></head><body><script>
            var backUrl = 'https://newes.chaoxing.com/pj/newesMobile/goQuestionnaireInfo?fid=100&alreadyId=200&questionnaireId=300&source=2'
            </script></body></html>
        """.trimIndent()
        assertEquals(
            "https://newes.chaoxing.com/pj/newesMobile/goQuestionnaireInfo?fid=100&alreadyId=200&questionnaireId=300&source=2&isMobile=1",
            api.extractJsRedirectUrl(redirectHtml, "https://newes.chaoxing.com/newesMobile/goQuestionnaireInfo")
        )

        val evilRedirect = """<script>var backUrl = 'https://evil.example.com/phish'</script>"""
        assertEquals(null, api.extractJsRedirectUrl(evilRedirect, "https://newes.chaoxing.com/newesMobile/goQuestionnaireInfo"))
    }
}
