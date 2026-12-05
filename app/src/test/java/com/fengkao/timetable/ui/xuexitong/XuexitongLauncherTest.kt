package com.fengkao.timetable.ui.xuexitong

import com.fengkao.timetable.data.xuexitong.NoticeCategory
import com.fengkao.timetable.data.xuexitong.XuexitongNotice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI
import java.net.URLDecoder

class XuexitongLauncherTest {

    @Test
    fun `buildWebDeepLink encodes chaoxing url and title reversibly`() {
        val targetUrl =
            "https://mooc1-api.chaoxing.com/examApi/intoexamorwork?taskrefId=12345&courseId=67890&classId=11122&workOrExam=0&enc=abcdef0123&note=a+b"
        val title = "高等数学 第三次作业 (重点+难点)"

        val deepLink = XuexitongLauncher.buildWebDeepLink(targetUrl, title)
        val uri = URI(requireNotNull(deepLink))

        assertEquals("chaoxingshareback", uri.scheme)
        assertEquals("xuexitong.com", uri.authority)
        assertTrue(deepLink.contains("%20"))
        assertTrue(deepLink.contains("%2B"))

        val params = decodeRawQuery(uri.rawQuery)
        assertEquals("1", params["sharebacktype"])
        assertEquals(targetUrl, params["url"])
        assertEquals(title, params["title"])
    }

    @Test
    fun `buildWebDeepLink rejects invalid schemes and caps long titles`() {
        assertNull(XuexitongLauncher.buildWebDeepLink(null))
        assertNull(XuexitongLauncher.buildWebDeepLink("   "))
        assertNull(XuexitongLauncher.buildWebDeepLink("javascript:alert(1)"))
        assertNull(XuexitongLauncher.buildWebDeepLink("chaoxing://showscreen"))

        val longTitle = "测".repeat(80)
        val deepLink = requireNotNull(XuexitongLauncher.buildWebDeepLink("https://example.com/a", longTitle))
        val params = decodeRawQuery(URI(deepLink).rawQuery)
        assertEquals(60, params["title"]?.length)
    }

    @Test
    fun `buildNoticeDeepLink validates positive numeric notice id`() {
        assertNull(XuexitongLauncher.buildNoticeDeepLink(null))
        assertNull(XuexitongLauncher.buildNoticeDeepLink(0))
        assertNull(XuexitongLauncher.buildNoticeDeepLink(-42))

        val deepLink = XuexitongLauncher.buildNoticeDeepLink(987654)
        assertEquals("chaoxingshareback://xuexitong.com?sharebacktype=4&noticeId=987654", deepLink)
    }

    @Test
    fun `fromNotice routes homework to ResCourseTask and normal notice with idCode to ResNotice`() {
        val hexId = "0123456789ABCDEF0123456789ABCDEF"
        val withAttachment = XuexitongNotice(
            id = hexId,
            title = "作业:《高等数学》第三次作业",
            category = NoticeCategory.HOMEWORK,
            attachmentUrl = "https://mooc1-2.chaoxing.com/examApi/intoexamorwork?taskrefId=1&courseId=2",
            numericNoticeId = 556677,
        )
        val taskLink = requireNotNull(
            XuexitongLauncher.buildDeepLink(XuexitongLaunchTarget.fromNotice(withAttachment, preferNativeNotice = false))
        )
        val taskParams = decodeRawQuery(URI(taskLink).rawQuery)
        assertEquals("12", taskParams["sharebacktype"])
        val taskResInfo = org.json.JSONObject(requireNotNull(taskParams["resInfo"]))
        assertEquals("100000033", taskResInfo.getString("cataid"))
        val taskContent = org.json.JSONObject(taskResInfo.getString("content"))
        val extraInfo = org.json.JSONObject(taskContent.getString("extraInfo"))
        assertEquals(2, extraInfo.getInt("toolbarType"))
        assertEquals("https://mooc1-api.chaoxing.com/examApi/intoexamorwork?taskrefId=1&courseId=2", extraInfo.getString("url"))

        val normalNotice = XuexitongNotice(
            id = hexId,
            title = "关于期中考试考场安排的通知",
            category = NoticeCategory.ANNOUNCEMENT,
            attachmentUrl = "",
            numericNoticeId = 556677,
        )
        val noticeLink = requireNotNull(
            XuexitongLauncher.buildDeepLink(XuexitongLaunchTarget.fromNotice(normalNotice, preferNativeNotice = true))
        )
        val noticeParams = decodeRawQuery(URI(noticeLink).rawQuery)
        assertEquals("12", noticeParams["sharebacktype"])
        val noticeResInfo = org.json.JSONObject(requireNotNull(noticeParams["resInfo"]))
        assertEquals("100000028", noticeResInfo.getString("cataid"))
        assertEquals(hexId, noticeResInfo.getString("key"))
        val noticeContent = org.json.JSONObject(noticeResInfo.getString("content"))
        assertEquals(hexId, noticeContent.getString("idCode"))

        val noticeWithNumericOnly = XuexitongNotice(
            id = "ID-2",
            title = "通知",
            category = NoticeCategory.ANNOUNCEMENT,
            attachmentUrl = "",
            numericNoticeId = 556677,
        )
        val numericLink = XuexitongLauncher.buildDeepLink(
            XuexitongLaunchTarget.fromNotice(noticeWithNumericOnly, preferNativeNotice = true)
        )
        assertEquals("chaoxingshareback://xuexitong.com?sharebacktype=4&noticeId=556677", numericLink)

        val plainNotice = XuexitongNotice(
            id = "ID-3",
            title = "普通课程通知",
            category = NoticeCategory.OTHER,
            attachmentUrl = "",
            numericNoticeId = null,
        )
        val fallbackLink = requireNotNull(
            XuexitongLauncher.buildDeepLink(XuexitongLaunchTarget.fromNotice(plainNotice))
        )
        val fallbackParams = decodeRawQuery(URI(fallbackLink).rawQuery)
        assertEquals("12", fallbackParams["sharebacktype"])
    }

    @Test
    fun `normalizeUrl upgrades cleartext chaoxing and rewrites mooc1-2 examApi`() {
        val raw = "http://newes.chaoxing.com/newesMobile/goQuestion?source=2&id=1"
        val upgraded = "https://newes.chaoxing.com/newesMobile/goQuestion?source=2&id=1"
        assertEquals(upgraded, XuexitongLauncher.normalizeUrl(raw))
        assertEquals("https://d0.cldisk.com/download/abc", XuexitongLauncher.normalizeUrl("http://d0.cldisk.com/download/abc"))
        assertEquals(
            "https://mooc1-api.chaoxing.com/examApi/intoexamorwork?taskrefId=1",
            XuexitongLauncher.normalizeUrl("http://mooc1-2.chaoxing.com/examApi/intoexamorwork?taskrefId=1"),
        )
        assertEquals("http://example.com/page", XuexitongLauncher.normalizeUrl("http://example.com/page"))

        val deepLink = requireNotNull(XuexitongLauncher.buildWebDeepLink(raw, "教学评价"))
        val params = decodeRawQuery(URI(deepLink).rawQuery)
        assertEquals(upgraded, params["url"])
    }

    private fun decodeRawQuery(rawQuery: String): Map<String, String> =
        rawQuery.split("&").filter { it.isNotBlank() }.associate { pair ->
            val parts = pair.split("=", limit = 2)
            URLDecoder.decode(parts[0], "UTF-8") to URLDecoder.decode(parts.getOrElse(1) { "" }, "UTF-8")
        }
}
