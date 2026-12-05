package com.fengkao.timetable.ui.xuexitong

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.fengkao.timetable.data.xuexitong.NoticeFormat
import com.fengkao.timetable.data.xuexitong.XuexitongNotice
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder

/**
 * 调起学习通 App（`com.chaoxing.mobile`）的直达目标。
 *
 * 优先级：
 * - 作业/考试/评价（`preferNativeNotice = false`）：`sharebacktype=12` `ResCourseTask`（`100000033`，`toolbarType=2`）一步直达学习通内置作业容器；
 * - 普通通知（`preferNativeNotice = true`）：`sharebacktype=12` `ResNotice`（`100000028`）直达学习通原生 `NoticeBodyActivity`；
 * - 兜底：`sharebacktype=4` 或 `sharebacktype=1`（或应用内带登录态网页）。
 */
data class XuexitongLaunchTarget(
    val url: String? = null,
    val title: String? = null,
    val numericNoticeId: Int? = null,
    val noticeIdCode: String? = null,
    val preferNativeNotice: Boolean = false,
) {
    companion object {
        private val HEX_ID_REGEX = Regex("^[0-9a-fA-F]{16,64}$")

        fun fromNotice(
            notice: XuexitongNotice,
            titleOverride: String? = null,
            preferNativeNotice: Boolean = false,
        ): XuexitongLaunchTarget {
            val cleanTitle = titleOverride?.trim()?.takeIf { it.isNotBlank() }
                ?: NoticeFormat.cleanTitle(notice.title, notice.category).ifBlank { "学习通通知" }
            val attUrl = XuexitongLauncher.normalizeUrl(notice.attachmentUrl)
            val validNoticeId = notice.numericNoticeId?.takeIf { it > 0 }
            val validIdCode = notice.id.trim().takeIf { HEX_ID_REGEX.matches(it) }
            val fallbackUrl = if (attUrl == null && validNoticeId == null && validIdCode == null) {
                XuexitongLauncher.WEB_NOTICE
            } else {
                attUrl
            }
            return XuexitongLaunchTarget(
                url = fallbackUrl,
                title = cleanTitle,
                numericNoticeId = validNoticeId,
                noticeIdCode = validIdCode,
                preferNativeNotice = preferNativeNotice,
            )
        }
    }
}

private fun isHttpUrl(raw: String): Boolean =
    raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)

private val HTTP_HOST_REGEX = Regex("""^http://([^/:?#]+)""", RegexOption.IGNORE_CASE)

/**
 * 优先通过学习通 `JumpActivity`（`chaoxingshareback://`）内部路由直达原生页面或任务容器；
 * 若学习通未安装，则由调用方回退至应用内带登录态网页或系统浏览器。
 */
object XuexitongLauncher {

    private const val PACKAGE = "com.chaoxing.mobile"
    private const val SCHEME_SHAREBACK = "chaoxingshareback"
    private const val HOST_XUEXITONG = "xuexitong.com"
    private const val MAX_TITLE_CHARS = 60
    const val WEB_NOTICE = "https://notice.chaoxing.com/pc/notice/myNotice"

    /**
     * 规范化超星 URL：
     * 1. `*.chaoxing.com` / `*.cldisk.com` 的明文 `http://` 自动升级为 `https://`；
     * 2. PC 通知中的 `mooc1-2.chaoxing.com` 作业/考试链接规整为移动端 `mooc1-api.chaoxing.com`。
     */
    fun normalizeUrl(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf(::isHttpUrl) ?: return null
        val httpsUrl = if (trimmed.startsWith("http://", ignoreCase = true)) {
            val host = runCatching { URI(trimmed).host?.lowercase() }.getOrNull()
                ?: HTTP_HOST_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.lowercase()
                ?: return trimmed
            val upgradesToHttps = host == "chaoxing.com" ||
                host == "cldisk.com" ||
                host.endsWith(".chaoxing.com") ||
                host.endsWith(".cldisk.com")
            if (upgradesToHttps) "https://" + trimmed.substring(7) else trimmed
        } else {
            trimmed
        }
        return if (httpsUrl.startsWith("https://mooc1-2.chaoxing.com/", ignoreCase = true) &&
            (httpsUrl.contains("intoexamorwork", ignoreCase = true) ||
                httpsUrl.contains("/work/", ignoreCase = true) ||
                httpsUrl.contains("/exam/", ignoreCase = true))
        ) {
            "https://mooc1-api.chaoxing.com/" + httpsUrl.substring("https://mooc1-2.chaoxing.com/".length)
        } else {
            httpsUrl
        }
    }

    /** 构造学习通原生通知详情页 `NoticeBodyActivity` 的 deep link（`sharebacktype=12`, `cataid=100000028`）。 */
    fun buildResNoticeDeepLink(
        idCode: String?,
        title: String? = null,
        numericNoticeId: Int? = null,
    ): String? {
        val cleanId = idCode?.trim()?.takeIf { it.isNotBlank() && !it.startsWith("cw:") } ?: return null
        val cleanTitle = title?.trim()?.take(MAX_TITLE_CHARS)?.takeIf { it.isNotBlank() } ?: "通知"
        val contentJson = JSONObject().apply {
            put("id", numericNoticeId?.takeIf { it > 0 } ?: 0)
            put("idCode", cleanId)
            put("title", cleanTitle)
        }.toString()
        val resInfoJson = JSONObject().apply {
            put("cataid", "100000028")
            put("key", cleanId)
            put("content", contentJson)
        }.toString()
        return "$SCHEME_SHAREBACK://$HOST_XUEXITONG?sharebacktype=12&resInfo=${encodeParam(resInfoJson)}"
    }

    /** 构造学习通课程任务容器 `ResCourseTask`（`sharebacktype=12`, `cataid=100000033`, `toolbarType=2`）。 */
    fun buildCourseTaskDeepLink(
        targetUrl: String?,
        title: String? = null,
        toolbarType: Int = 2,
    ): String? {
        val cleanUrl = normalizeUrl(targetUrl) ?: return null
        val cleanTitle = title?.trim()?.take(MAX_TITLE_CHARS)?.takeIf { it.isNotBlank() } ?: "作业"
        val extraInfoJson = JSONObject().apply {
            put("url", cleanUrl)
            put("toolbarType", toolbarType)
        }.toString()
        val contentJson = JSONObject().apply {
            put("title", cleanTitle)
            put("extraInfo", extraInfoJson)
        }.toString()
        val resInfoJson = JSONObject().apply {
            put("cataid", "100000033")
            put("key", "task_${cleanUrl.hashCode()}")
            put("content", contentJson)
        }.toString()
        return "$SCHEME_SHAREBACK://$HOST_XUEXITONG?sharebacktype=12&resInfo=${encodeParam(resInfoJson)}"
    }

    /** 构造在学习通内置 `WebAppViewerActivity` 打开指定网页的 deep link（`sharebacktype=1`）。 */
    fun buildWebDeepLink(targetUrl: String?, title: String? = null): String? {
        val cleanUrl = normalizeUrl(targetUrl) ?: return null
        val cleanTitle = title?.trim()?.take(MAX_TITLE_CHARS)?.takeIf { it.isNotBlank() }
        return buildString {
            append(SCHEME_SHAREBACK).append("://").append(HOST_XUEXITONG)
            append("?sharebacktype=1&url=").append(encodeParam(cleanUrl))
            if (cleanTitle != null) {
                append("&title=").append(encodeParam(cleanTitle))
            }
        }
    }

    /** 构造在学习通原生 `NoticeBodyActivity` 打开指定通知的 deep link（`sharebacktype=4`）。 */
    fun buildNoticeDeepLink(numericNoticeId: Int?): String? {
        val id = numericNoticeId?.takeIf { it > 0 } ?: return null
        return "$SCHEME_SHAREBACK://$HOST_XUEXITONG?sharebacktype=4&noticeId=$id"
    }

    /** 按目标类型生成 `chaoxingshareback://` deep link。 */
    fun buildDeepLink(target: XuexitongLaunchTarget): String? = if (target.preferNativeNotice) {
        buildResNoticeDeepLink(target.noticeIdCode, target.title, target.numericNoticeId)
            ?: buildNoticeDeepLink(target.numericNoticeId)
            ?: buildCourseTaskDeepLink(target.url, target.title)
            ?: buildWebDeepLink(target.url, target.title)
    } else {
        buildCourseTaskDeepLink(target.url, target.title)
            ?: buildResNoticeDeepLink(target.noticeIdCode, target.title, target.numericNoticeId)
            ?: buildNoticeDeepLink(target.numericNoticeId)
            ?: buildWebDeepLink(target.url, target.title)
    }

    private fun encodeParam(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

    fun isInstalled(context: Context): Boolean =
        context.packageManager.getLaunchIntentForPackage(PACKAGE) != null

    fun open(context: Context) {
        open(context, XuexitongLaunchTarget())
    }

    fun open(
        context: Context,
        targetUrl: String? = null,
        title: String? = null,
        numericNoticeId: Int? = null,
    ) {
        open(context, XuexitongLaunchTarget(url = targetUrl, title = title, numericNoticeId = numericNoticeId))
    }

    /**
     * 若本机已安装学习通，优先通过 `JumpActivity` 深链直达具体页面（失败则至少打开学习通首页），返回 `true`；
     * 未安装学习通时返回 `false`，由调用方决定改用内置带登录态网页还是系统浏览器。
     */
    fun openInApp(context: Context, target: XuexitongLaunchTarget): Boolean {
        val installedLaunch = context.packageManager.getLaunchIntentForPackage(PACKAGE) ?: return false
        val deepLink = buildDeepLink(target)
        if (deepLink != null) {
            val deepIntent = Intent(Intent.ACTION_VIEW, Uri.parse(deepLink)).apply {
                setPackage(PACKAGE)
                if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (context.packageManager.resolveActivity(deepIntent, 0) != null &&
                runCatching { context.startActivity(deepIntent) }.isSuccess
            ) {
                return true
            }
        }
        if (context !is Activity) installedLaunch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(installedLaunch) }
        return true
    }

    fun open(context: Context, target: XuexitongLaunchTarget) {
        val cleanUrl = normalizeUrl(target.url)
        if (openInApp(context, target)) return
        openInBrowser(context, cleanUrl ?: WEB_NOTICE)
    }

    fun openInBrowser(context: Context, targetUrl: String) {
        val cleanUrl = normalizeUrl(targetUrl) ?: WEB_NOTICE
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(cleanUrl)).apply {
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }.onFailure {
            Toast.makeText(context, "未找到可用浏览器打开链接", Toast.LENGTH_SHORT).show()
        }
    }
}
