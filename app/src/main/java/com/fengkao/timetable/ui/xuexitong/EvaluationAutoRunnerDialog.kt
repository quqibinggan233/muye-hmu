package com.fengkao.timetable.ui.xuexitong

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.Keep
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.fengkao.timetable.data.xuexitong.NoticeFormat
import com.fengkao.timetable.data.xuexitong.TaskItem
import com.fengkao.timetable.ui.theme.BrandGreen
import com.fengkao.timetable.ui.theme.BrandGreenSoft
import com.fengkao.timetable.ui.theme.BrandInk
import com.fengkao.timetable.ui.theme.IsDark
import okhttp3.Cookie
import org.json.JSONObject

@Keep
private class EvalJsBridge(
    private val onReport: (token: Int, state: String, detail: String) -> Unit,
) {
    @JavascriptInterface
    fun report(token: Int, state: String, detail: String) {
        onReport(token, state, detail)
    }
}

/**
 * 透明可中断的课堂教学评价自动执行器（内置带登录态 WebView）。
 *
 * - 逐条顺序打开评价页，等待渲染后自动选满 5 星、填写默认评语（如“好”）、触发提交并检测结果；
 * - 若遇到需要登录、验证码/滑块、或无法确认已提交成功时，立即暂停在当前页面由用户手动完成或跳过；
 * - 绝不绕过任何验证码或安全校验。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun EvaluationAutoRunnerDialog(
    tasks: List<TaskItem>,
    commentText: String,
    cookies: List<Cookie>,
    onTaskCompleted: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    if (tasks.isEmpty()) {
        onDismiss()
        return
    }

    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    var currentIndex by remember { mutableIntStateOf(0) }
    var completedCount by remember { mutableIntStateOf(0) }
    var skippedCount by remember { mutableIntStateOf(0) }
    var paused by remember { mutableStateOf(false) }
    var finishedAll by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("正在打开评价页面…") }
    var pageProgress by remember { mutableIntStateOf(0) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var activeRunToken by remember { mutableIntStateOf(0) }
    var pendingJsRunnable by remember { mutableStateOf<Runnable?>(null) }

    val currentTask = tasks.getOrNull(currentIndex)
    val safeComment = commentText.trim().ifBlank { "好" }

    fun triggerAutoFill() {
        val wv = webViewRef ?: return
        paused = false
        activeRunToken++
        val token = activeRunToken
        if (statusText.contains("502") || statusText.contains("504") || statusText.contains("繁忙")) {
            statusText = "正在重新加载评价页面…"
            wv.reload()
            return
        }
        statusText = "正在填写满星与评语“$safeComment”…"
        wv.evaluateJavascript(buildAutoEvalScript(token, safeComment), null)
    }

    fun loadTaskAt(index: Int) {
        if (index >= tasks.size) {
            finishedAll = true
            paused = false
            statusText = "批量评价结束：已完成 $completedCount 项" +
                if (skippedCount > 0) "，跳过 $skippedCount 项" else ""
            return
        }
        currentIndex = index
        paused = false
        activeRunToken++
        val task = tasks[index]
        val rawUrl = task.latest.attachmentUrl
        val url = XuexitongLauncher.normalizeUrl(rawUrl)
        if (url == null) {
            skippedCount++
            statusText = "无有效评价链接，已跳过"
            mainHandler.postDelayed({ loadTaskAt(index + 1) }, 500)
            return
        }
        syncXuexitongCookies(CookieManager.getInstance(), url, cookies)
        statusText = "正在加载评价页（${index + 1}/${tasks.size}）…"
        webViewRef?.loadUrl(url)
    }

    fun advanceToNext(markDone: Boolean) {
        val task = tasks.getOrNull(currentIndex) ?: return
        if (markDone) {
            completedCount++
            onTaskCompleted(task.key)
        } else {
            skippedCount++
        }
        mainHandler.postDelayed({ loadTaskAt(currentIndex + 1) }, 1200)
    }

    DisposableEffect(Unit) {
        onDispose {
            mainHandler.removeCallbacksAndMessages(null)
            webViewRef?.stopLoading()
            webViewRef?.destroy()
            webViewRef = null
        }
    }

    val bg = if (IsDark) Color(0xFF18181D) else Color.White
    val barBg = if (IsDark) Color(0xFF202026) else Color(0xFFF6F7FA)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp, vertical = 22.dp),
            shape = RoundedCornerShape(20.dp),
            color = bg,
            tonalElevation = 6.dp,
        ) {
            Column(Modifier.fillMaxSize()) {
                // 顶部状态栏
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(barBg)
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Outlined.Close, "关闭", tint = NoticeInk)
                    }
                    Column(Modifier.weight(1f)) {
                        val courseLabel = currentTask?.let {
                            NoticeFormat.shortCourse(it.courseName).ifBlank { it.title }
                        } ?: "评价完成"
                        Text(
                            if (finishedAll) "自动评价完成"
                            else "自动评价 ${(currentIndex + 1).coerceAtMost(tasks.size)}/${tasks.size} · $courseLabel",
                            color = NoticeInk,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            statusText,
                            color = if (paused) BrandInk else NoticeSub,
                            fontSize = 11.5.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (!finishedAll) {
                        Text(
                            "完成 $completedCount",
                            color = BrandInk,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(BrandGreenSoft)
                                .padding(horizontal = 9.dp, vertical = 4.dp),
                        )
                    }
                }

                if (pageProgress in 1..99 && !finishedAll) {
                    LinearProgressIndicator(
                        progress = { pageProgress / 100f },
                        modifier = Modifier.fillMaxWidth().height(2.dp),
                        color = BrandInk,
                    )
                }

                if (paused && !finishedAll) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(BrandGreenSoft)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = { advanceToNext(markDone = false) },
                            modifier = Modifier.weight(1f),
                        ) { Text("跳过", fontSize = 11.5.sp) }
                        OutlinedButton(
                            onClick = { triggerAutoFill() },
                            modifier = Modifier.weight(1f),
                        ) { Text("重新填写", fontSize = 11.5.sp) }
                        Button(
                            onClick = { advanceToNext(markDone = true) },
                            colors = ButtonDefaults.buttonColors(containerColor = BrandGreen, contentColor = Color.White),
                            modifier = Modifier.weight(1.25f),
                        ) { Text("已提交，下一项", fontSize = 11.5.sp) }
                    }
                }

                if (finishedAll) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.padding(24.dp),
                        ) {
                            Text("🎉 评价处理完成", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = NoticeInk)
                            Text(statusText, fontSize = 13.sp, color = NoticeSub)
                            Spacer(Modifier.height(6.dp))
                            Button(
                                onClick = onDismiss,
                                colors = ButtonDefaults.buttonColors(containerColor = BrandGreen, contentColor = Color.White),
                                shape = RoundedCornerShape(50),
                            ) { Text("返回牧野生活", fontWeight = FontWeight.SemiBold) }
                        }
                    }
                } else {
                    val firstUrl = remember {
                        XuexitongLauncher.normalizeUrl(tasks.first().latest.attachmentUrl)
                            ?: XuexitongLauncher.WEB_NOTICE
                    }
                    AndroidView(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        factory = { ctx ->
                            val cm = CookieManager.getInstance()
                            cm.setAcceptCookie(true)
                            syncXuexitongCookies(cm, firstUrl, cookies)

                            WebView(ctx).apply {
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                )
                                webViewRef = this
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.useWideViewPort = true
                                settings.loadWithOverviewMode = true
                                settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                settings.userAgentString = XUEXITONG_MOBILE_UA
                                cm.setAcceptThirdPartyCookies(this, true)

                                val bridge = EvalJsBridge { token, state, detail ->
                                    mainHandler.post {
                                        if (token != activeRunToken || finishedAll) return@post
                                        when (state) {
                                            "ALREADY_DONE" -> {
                                                statusText = "该评价已完成，自动标记"
                                                advanceToNext(markDone = true)
                                            }
                                            "SUBMITTED" -> {
                                                statusText = "已自动提交满星与评语"
                                                advanceToNext(markDone = true)
                                            }
                                            "NEEDS_MANUAL" -> {
                                                paused = true
                                                statusText = detail.ifBlank {
                                                    "请检查下方页面并手动完成提交后点「已提交，下一项」"
                                                }
                                            }
                                            "CAPTCHA_OR_LOGIN" -> {
                                                paused = true
                                                statusText = "检测到登录或安全验证，请在下方手动完成后点「已提交，下一项」或跳过"
                                            }
                                        }
                                    }
                                }
                                addJavascriptInterface(bridge, "__hmuEval")

                                webChromeClient = object : WebChromeClient() {
                                    override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                        pageProgress = newProgress
                                    }

                                    override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                                        val msg = consoleMessage?.message().orEmpty()
                                        if (msg.startsWith("[HmuEval]")) {
                                            Log.d("HmuAutoEval", msg)
                                        }
                                        return super.onConsoleMessage(consoleMessage)
                                    }
                                }
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                    ): Boolean {
                                        val next = request?.url ?: return false
                                        val scheme = next.scheme?.lowercase().orEmpty()
                                        if (scheme == "http") {
                                            val raw = next.toString()
                                            val upgraded = XuexitongLauncher.normalizeUrl(raw)
                                            if (upgraded != null && upgraded != raw) {
                                                view?.loadUrl(upgraded)
                                                return true
                                            }
                                            return false
                                        }
                                        if (scheme == "https") return false
                                        return true
                                    }

                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        val token = activeRunToken
                                        val curUrl = url.orEmpty()
                                        if (curUrl.contains("passport2.chaoxing.com", ignoreCase = true) ||
                                            curUrl.contains("fanyalogin", ignoreCase = true)
                                        ) {
                                            paused = true
                                            statusText = "需要重新登录学习通，请在下方登录后点「重新填写」或跳过"
                                            return
                                        }
                                        statusText = "正在等待评价表加载并填写满星与评语“$safeComment”…"
                                        val js = buildAutoEvalScript(token, safeComment)
                                        pendingJsRunnable?.let { mainHandler.removeCallbacks(it) }
                                        val r = Runnable {
                                            if (token == activeRunToken && !paused && !finishedAll) {
                                                view?.evaluateJavascript(js, null)
                                            }
                                        }
                                        pendingJsRunnable = r
                                        mainHandler.postDelayed(r, 700)
                                    }
                                }
                                loadUrl(firstUrl)
                            }
                        },
                    )
                }
            }
        }
    }
}

private fun buildAutoEvalScript(token: Int, comment: String): String {
    val quotedComment = JSONObject.quote(comment)
    return """
    (function() {
      try {
        var token = $token;
        var commentText = $quotedComment;
        if (window.__hmuEvalStartedToken === token) return;
        window.__hmuEvalStartedToken = token;
        window.__hmuEvalActiveToken = token;

        function isVisible(el) {
          if (!el || !el.getBoundingClientRect) return false;
          var st = window.getComputedStyle(el);
          if (!st || st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') === 0) return false;
          var r = el.getBoundingClientRect();
          return r.width > 0 && r.height > 0;
        }

        function fireClick(el) {
          if (!el) return;
          try { el.scrollIntoView({ block: 'center', inline: 'nearest' }); } catch (e) {}
          var opts = { bubbles: true, cancelable: true, view: window };
          try { el.dispatchEvent(new PointerEvent('pointerdown', opts)); } catch (e) {}
          try { el.dispatchEvent(new MouseEvent('mousedown', opts)); } catch (e) {}
          try { if (typeof TouchEvent !== 'undefined') el.dispatchEvent(new Event('touchstart', { bubbles: true })); } catch (e) {}
          try { el.dispatchEvent(new PointerEvent('pointerup', opts)); } catch (e) {}
          try { el.dispatchEvent(new MouseEvent('mouseup', opts)); } catch (e) {}
          try { if (typeof TouchEvent !== 'undefined') el.dispatchEvent(new Event('touchend', { bubbles: true })); } catch (e) {}
          try { el.click(); } catch (e) {
            try { el.dispatchEvent(new MouseEvent('click', opts)); } catch (e2) {}
          }
        }

        function getAllDocs() {
          var docs = [document];
          try {
            document.querySelectorAll('iframe').forEach(function(fr) {
              try {
                if (fr.contentDocument && fr.contentDocument.body) docs.push(fr.contentDocument);
              } catch (e) {}
            });
          } catch (e) {}
          return docs;
        }

        function combinedText(docs) {
          return docs.map(function(d) {
            return (d.body && d.body.innerText) ? d.body.innerText : '';
          }).join('\n');
        }

        function hasInteractiveControls(docs) {
          for (var i = 0; i < docs.length; i++) {
            var d = docs[i];
            var hasForm = !!d.querySelector('.van-rate, .el-rate, [role="radiogroup"], textarea, input[type="radio"], [class*="star"], [class*="xing"], [class*="rate"]');
            var hasSubmitEl = !!d.querySelector('.contsubmit, .subBtn, .botBtnBox a, [onclick*="save"], [onclick*="submit"], button.submit');
            if (hasForm && hasSubmitEl) return true;
          }
          return false;
        }

        function findSubmitBtn(docs) {
          for (var i = 0; i < docs.length; i++) {
            var d = docs[i];
            var contBtns = Array.from(d.querySelectorAll('.contsubmit a, .contsubmit button, .contsubmit div, .contsubmit span, .contsubmit p'));
            var btn = contBtns.find(function(el) {
              if (!isVisible(el)) return false;
              var t = (el.innerText || el.textContent || '').replace(/\s+/g, '').trim();
              return t === '提交' || t === '提交评价' || t === '确认提交';
            });
            if (btn) return btn;

            var candidates = Array.from(d.querySelectorAll('button, a, div, span, p, input[type="button"], input[type="submit"]'));
            btn = candidates.find(function(el) {
              if (!isVisible(el) || el.children.length > 5) return false;
              var t = (el.innerText || el.value || '').replace(/\s+/g, '').trim();
              if (!t || t === '已提交' || t.indexOf('暂时保存') >= 0) return false;
              return t === '提交' || t === '提交评价' || t === '提交评价表' || t === '完成评价' ||
                t === '提交问卷' || t === '保存并提交' || t === '确认提交' || t === '立即提交' ||
                t === '提交表单' || (t.indexOf('提交') === 0 && t.length <= 6);
            });
            if (btn) return btn;

            var directList = Array.from(d.querySelectorAll('[onclick*="submit"], [onclick*="save"], button.submit, .subBtn, a.subBtn, .botBtnBox a, .van-button--primary, .el-button--primary'));
            btn = directList.find(function(el) {
              if (!isVisible(el) || el.children.length > 3) return false;
              var t = (el.innerText || el.value || '').replace(/\s+/g, '').trim();
              return t.indexOf('暂时保存') < 0 && t !== '编辑';
            });
            if (btn) return btn;
          }
          return null;
        }

        function runOnce(attempt) {
          if (window.__hmuEvalActiveToken !== token) return;
          var docs = getAllDocs();
          var href = (location.href || '').toLowerCase();
          var bodyText = combinedText(docs);

          // 1. 登录或验证码检测（绝不绕过验证码）
          for (var dIdx = 0; dIdx < docs.length; dIdx++) {
            var d = docs[dIdx];
            if (href.indexOf('passport') >= 0 || href.indexOf('antispider') >= 0 ||
                d.querySelector('.geetest_holder, #captcha, [class*="captcha"]')) {
              window.__hmuEval.report(token, 'CAPTCHA_OR_LOGIN', '需要安全验证或登录');
              return;
            }
          }

          // 1.5 502 / 504 网关异常检测
          if (bodyText.indexOf('502 Bad Gateway') >= 0 || bodyText.indexOf('504 Gateway') >= 0) {
            window.__hmuEval.report(token, 'NEEDS_MANUAL', '评价服务器暂时繁忙（502），请稍候点「重新填写」重试');
            return;
          }

          // 2. 等待 SPA / XHR 异步渲染（最多等待 ~12s）；若已呈现评价表且无提交按钮则提前结束等待
          var submitControlEarly = findSubmitBtn(docs);
          var isEvalPageEarly = bodyText.indexOf('总分') >= 0 && (bodyText.indexOf('评价表') >= 0 || bodyText.indexOf('星级评定') >= 0);
          if (!(isEvalPageEarly && !submitControlEarly && attempt >= 4) && !hasInteractiveControls(docs) && attempt < 24) {
            setTimeout(function() { runOnce(attempt + 1); }, 500);
            return;
          }

          // 3. 已评价 / 只读评价页 / 已截止直接标记完成
          var doneHints = ['已评价', '您已完成', '已完成评价', '不可重复', '评价已结束', '已截止', '已过期', '感谢您的评价'];
          var submitControl = findSubmitBtn(docs);
          var isEvalPage = bodyText.indexOf('总分') >= 0 && (bodyText.indexOf('评价表') >= 0 || bodyText.indexOf('星级评定') >= 0);
          if (isEvalPage && !submitControl) {
            window.__hmuEval.report(token, 'ALREADY_DONE', 'submitted');
            return;
          }
          for (var h = 0; h < doneHints.length; h++) {
            if (bodyText.indexOf(doneHints[h]) >= 0 && !submitControl) {
              window.__hmuEval.report(token, 'ALREADY_DONE', doneHints[h]);
              return;
            }
          }

          var clickedStars = 0;
          var clickedContainers = new Set();

          function clickTargetWithInnerIcon(target) {
            if (!target) return;
            fireClick(target);
            var inner = target.querySelector('i, svg, img, span');
            if (inner && inner !== target) fireClick(inner);
          }

          // 4A. Vant / Element / ARIA 标准星级组件
          docs.forEach(function(d) {
            d.querySelectorAll('.van-rate').forEach(function(rate) {
              if (!isVisible(rate) || clickedContainers.has(rate)) return;
              var items = Array.from(rate.querySelectorAll('.van-rate__item')).filter(isVisible);
              if (items.length >= 4 && items.length <= 10) {
                clickedContainers.add(rate);
                clickTargetWithInnerIcon(items[items.length - 1]);
                clickedStars++;
              }
            });
            d.querySelectorAll('.el-rate').forEach(function(rate) {
              if (!isVisible(rate) || clickedContainers.has(rate)) return;
              var items = Array.from(rate.querySelectorAll('.el-rate__item')).filter(isVisible);
              if (items.length >= 4 && items.length <= 10) {
                clickedContainers.add(rate);
                clickTargetWithInnerIcon(items[items.length - 1]);
                clickedStars++;
              }
            });
            d.querySelectorAll('[role="radiogroup"]').forEach(function(rg) {
              if (!isVisible(rg) || clickedContainers.has(rg)) return;
              var items = Array.from(rg.querySelectorAll('[role="radio"]')).filter(isVisible);
              if (items.length >= 4 && items.length <= 10) {
                clickedContainers.add(rg);
                clickTargetWithInnerIcon(items[items.length - 1]);
                clickedStars++;
              }
            });
          });

          // 4B. 语义星星组（覆盖 div / span / i / li / svg / img / a / label / button）
          function isHorizontalStarRow(children) {
            if (children.length < 4 || children.length > 10) return false;
            var r0 = children[0].getBoundingClientRect();
            var rLast = children[children.length - 1].getBoundingClientRect();
            if (Math.abs(r0.top - rLast.top) > 16) return false;
            return children.every(function(el) {
              var r = el.getBoundingClientRect();
              return r.width >= 8 && r.width <= 88 && r.height >= 8 && r.height <= 88;
            });
          }

          function looksLikeStarEl(el) {
            var cls = (el.getAttribute && (el.getAttribute('class') || '')) + ' ' +
              (el.getAttribute && (el.getAttribute('src') || '')) + ' ' +
              (el.getAttribute && (el.getAttribute('aria-label') || ''));
            cls = cls.toLowerCase();
            var txt = (el.innerText || el.textContent || '').trim();
            if (/star|xing|rate|score|eval|rank|pj/.test(cls)) return true;
            if (txt === '★' || txt === '☆') return true;
            if (el.hasAttribute('score') || el.hasAttribute('data-score') || el.hasAttribute('data-index')) return true;
            if (txt.length === 0 && el.querySelector('svg, img, i')) return true;
            if (el.tagName && (el.tagName.toLowerCase() === 'svg' || el.tagName.toLowerCase() === 'img')) return true;
            return false;
          }

          docs.forEach(function(d) {
            d.querySelectorAll('div, ul, p, span, section').forEach(function(container) {
              if (!isVisible(container) || clickedContainers.has(container)) return;
              var visChildren = Array.from(container.children).filter(isVisible);
              if (visChildren.length < 4 || visChildren.length > 10) return;
              if (!isHorizontalStarRow(visChildren)) return;
              var starScore = visChildren.filter(looksLikeStarEl).length;
              if (starScore === visChildren.length) {
                // 避免把大容器当成星星行：子项文本总长必须极短
                var totalLen = visChildren.reduce(function(acc, el) {
                  return acc + ((el.innerText || '').trim().length);
                }, 0);
                if (totalLen <= 15) {
                  clickedContainers.add(container);
                  clickTargetWithInnerIcon(visChildren[visChildren.length - 1]);
                  clickedStars++;
                }
              }
            });
          });

          // 4C. 几何 5 连星兜底（当以上策略均未命中且页面确实是评价表）
          if (clickedStars === 0 && (bodyText.indexOf('星') >= 0 || bodyText.indexOf('评价') >= 0 || bodyText.indexOf('评分') >= 0)) {
            docs.forEach(function(d) {
              d.querySelectorAll('div, ul, p, span').forEach(function(container) {
                if (!isVisible(container) || clickedContainers.has(container)) return;
                var visChildren = Array.from(container.children).filter(isVisible);
                if (visChildren.length !== 5) return;
                var r0 = visChildren[0].getBoundingClientRect();
                var rLast = visChildren[4].getBoundingClientRect();
                if (Math.abs(r0.top - rLast.top) > 12) return;
                var allCompactSquares = visChildren.every(function(el) {
                  var r = el.getBoundingClientRect();
                  var txt = (el.innerText || '').trim();
                  return r.width >= 12 && r.width <= 64 && r.height >= 12 && r.height <= 64 &&
                    Math.abs(r.width - r.height) <= 22 && txt.length <= 2;
                });
                if (allCompactSquares) {
                  clickedContainers.add(container);
                  clickTargetWithInnerIcon(visChildren[4]);
                  clickedStars++;
                }
              });
            });
          }

          // 5. 单选/量表题：优先高分 / 非常满意 / 优秀
          var clickedRadios = 0;
          docs.forEach(function(d) {
            var radioGroups = {};
            d.querySelectorAll('input[type="radio"]').forEach(function(r) {
              var name = r.name || ('_g_' + (r.id || Math.random()));
              if (!radioGroups[name]) radioGroups[name] = [];
              radioGroups[name].push(r);
            });
            Object.keys(radioGroups).forEach(function(name) {
              var group = radioGroups[name];
              var best = group[0];
              var bestScore = -1;
              group.forEach(function(r) {
                var sc = parseFloat(r.getAttribute('score') || r.value || '0');
                var lbl = (r.parentElement && r.parentElement.innerText) || '';
                if (lbl.indexOf('非常满意') >= 0 || lbl.indexOf('优秀') >= 0 || lbl.indexOf('完全符合') >= 0 || lbl.indexOf('很满意') >= 0) sc += 100;
                if (!isNaN(sc) && sc > bestScore) { bestScore = sc; best = r; }
              });
              if (best) {
                if (!best.checked) fireClick(best);
                clickedRadios++;
              }
            });
          });

          // 6. 文本评价框填入默认评语（兼容 Vue/React 双向绑定）
          var filledTexts = 0;
          function setNativeValue(el, val) {
            if (el.isContentEditable) {
              el.focus();
              el.innerText = val;
              el.dispatchEvent(new Event('input', { bubbles: true }));
              el.dispatchEvent(new Event('change', { bubbles: true }));
              el.dispatchEvent(new Event('blur', { bubbles: true }));
              return;
            }
            var proto = el.tagName === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
            var setter = Object.getOwnPropertyDescriptor(proto, 'value');
            if (setter && setter.set) setter.set.call(el, val);
            else el.value = val;
            el.dispatchEvent(new Event('input', { bubbles: true }));
            el.dispatchEvent(new Event('change', { bubbles: true }));
            el.dispatchEvent(new Event('blur', { bubbles: true }));
          }

          docs.forEach(function(d) {
            d.querySelectorAll('textarea, [contenteditable="true"]').forEach(function(el) {
              if (el.disabled || el.readOnly || !isVisible(el)) return;
              var cur = el.isContentEditable ? (el.innerText || '') : (el.value || '');
              if (cur.trim().length === 0) {
                setNativeValue(el, commentText);
              }
              filledTexts++;
            });
            d.querySelectorAll('input[type="text"]').forEach(function(el) {
              if (el.disabled || el.readOnly || !isVisible(el)) return;
              var ph = (el.getAttribute('placeholder') || '') + ' ' + ((el.parentElement && el.parentElement.innerText) || '');
              if (/评语|评价|意见|建议|备注|说明|请输入/.test(ph)) {
                if ((el.value || '').trim().length === 0) {
                  setNativeValue(el, commentText);
                }
                filledTexts++;
              }
            });
          });

          // 7. 等待响应式总分计算后再检查并提交
          window.confirm = function() { return true; };
          window.alert = function() {};
          setTimeout(function() {
            if (window.__hmuEvalActiveToken !== token) return;
            if (clickedStars === 0 && clickedRadios === 0 && filledTexts === 0) {
              window.__hmuEval.report(token, 'NEEDS_MANUAL', '未识别到可自动点击的星级或评价框，请在下方手动填写后点「已提交，下一项」');
              return;
            }

            // 滚动到底部以便渲染并定位底部提交栏
            docs.forEach(function(d) {
              try {
                if (d.scrollingElement) d.scrollingElement.scrollTop = d.scrollingElement.scrollHeight;
                d.querySelectorAll('div, main, section').forEach(function(sc) {
                  var st = window.getComputedStyle(sc);
                  if (st && (st.overflowY === 'auto' || st.overflowY === 'scroll') && sc.scrollHeight > sc.clientHeight + 40) {
                    sc.scrollTop = sc.scrollHeight;
                  }
                });
              } catch (e) {}
            });

            var submitBtn = findSubmitBtn(docs);
            console.log('[HmuEval] stars=' + clickedStars + ' texts=' + filledTexts + ' submit=' +
              (submitBtn ? (submitBtn.tagName + '.' + (submitBtn.className || '') + ':' + (submitBtn.innerText || submitBtn.value || '').trim().slice(0, 12)) : 'NONE'));
            if (!submitBtn) {
              var tailBtns = Array.from(document.querySelectorAll('button, a, [role="button"], div, span'))
                .filter(function(el) {
                  if (!isVisible(el) || el.children.length > 3) return false;
                  var t = (el.innerText || el.value || '').trim();
                  return t.length >= 1 && t.length <= 10;
                })
                .slice(-6)
                .map(function(el) { return el.tagName + '.' + (el.className || '') + ':' + (el.innerText || el.value || '').trim(); });
              console.log('[HmuEval] tailBtns=' + tailBtns.join(' | '));
              window.__hmuEval.report(token, 'NEEDS_MANUAL', '已选满星并填“' + commentText + '”，请确认后手动点击提交');
              return;
            }
            fireClick(submitBtn);

            // 若弹出二次确认框（Vant / Element / Layui / 超星自定义弹窗）
            var confirmClickedCount = 0;
            function inModalOverlay(el) {
              var cur = el;
              while (cur && cur !== document.body) {
                var cls = (cur.className || '').toString().toLowerCase();
                if (/dialog|modal|popup|layer|msgbox|confirm|alert|mask|pop/.test(cls)) return true;
                try {
                  var pos = window.getComputedStyle(cur).position;
                  if (pos === 'fixed' || pos === 'absolute') {
                    var r = cur.getBoundingClientRect();
                    if (r.width >= 150 && r.height >= 80) return true;
                  }
                } catch (e) {}
                cur = cur.parentElement;
              }
              return false;
            }
            function clickConfirmDialog() {
              if (window.__hmuEvalActiveToken !== token || confirmClickedCount >= 2) return false;
              var clicked = false;
              docs.forEach(function(d) {
                var ok = d.querySelector('.van-dialog__confirm, .el-message-box__btns .el-button--primary, .layui-layer-btn0');
                if (ok && isVisible(ok)) {
                  confirmClickedCount++;
                  console.log('[HmuEval] confirm=' + ok.tagName + '.' + (ok.className || '') + ':' + (ok.innerText || '').trim());
                  fireClick(ok);
                  clicked = true;
                  return;
                }
                var btns = Array.from(d.querySelectorAll('button, a, span, div, p, li, input[type="button"], input[type="submit"]'));
                var matches = btns.filter(function(el) {
                  if (!isVisible(el) || el.children.length > 2) return false;
                  var t = (el.innerText || el.value || '').replace(/\s+/g, '').trim();
                  return t === '确定' || t === '确认提交' || t === '确认' || t === '是';
                });
                var modalMatches = matches.filter(inModalOverlay);
                var pool = modalMatches.length > 0 ? modalMatches : matches;
                var okBtn = pool.length > 0 ? pool[pool.length - 1] : null;
                if (okBtn) {
                  confirmClickedCount++;
                  console.log('[HmuEval] confirm=' + okBtn.tagName + '.' + (okBtn.className || '') + ':' + (okBtn.innerText || okBtn.value || '').trim());
                  fireClick(okBtn);
                  clicked = true;
                }
              });
              return clicked;
            }
            setTimeout(clickConfirmDialog, 450);
            setTimeout(clickConfirmDialog, 1000);

            // 8. 轮询提交成功或校验错误
            var polls = 0;
            var timer = setInterval(function() {
              if (window.__hmuEvalActiveToken !== token) {
                clearInterval(timer);
                return;
              }
              polls++;
              var curDocs = getAllDocs();
              var nowText = combinedText(curDocs);
              var nowHref = (location.href || '').toLowerCase();
              if (nowText.indexOf('不能更改') >= 0 || nowText.indexOf('是否依然提交') >= 0 || nowText.indexOf('确认提交') >= 0) {
                clickConfirmDialog();
              }
              var stillHasSubmit = curDocs.some(function(d) {
                var els = Array.from(d.querySelectorAll('.contsubmit a, a.save'));
                return els.some(function(el) {
                  return isVisible(el) && (el.innerText || '').indexOf('提交') >= 0 && (el.innerText || '').indexOf('暂时保存') < 0;
                });
              });
              var submitFinished = confirmClickedCount > 0 && !stillHasSubmit &&
                nowText.indexOf('正在提交') < 0 &&
                nowText.indexOf('不能更改') < 0 &&
                nowText.indexOf('是否依然提交') < 0;
              if (nowText.indexOf('提交成功') >= 0 || nowText.indexOf('评价成功') >= 0 ||
                  nowText.indexOf('评教成功') >= 0 || nowText.indexOf('感谢您的评价') >= 0 ||
                  nowText.indexOf('已完成') >= 0 || nowText.indexOf('已评价') >= 0 ||
                  nowText.indexOf('操作成功') >= 0 || nowText.indexOf('保存成功') >= 0 ||
                  submitFinished ||
                  (nowHref !== href && nowHref.indexOf('goquestion') < 0)) {
                clearInterval(timer);
                window.__hmuEval.report(token, 'SUBMITTED', 'ok');
                return;
              }
              var errMatch = nowText.match(/(?:请先|还有未填|必填|不能为空|至少选择)[^\n]{0,20}/);
              if (errMatch && polls >= 3) {
                clearInterval(timer);
                window.__hmuEval.report(token, 'NEEDS_MANUAL', '页面提示：' + errMatch[0] + '，请补全后提交');
                return;
              }
              if (polls >= 14) {
                clearInterval(timer);
                window.__hmuEval.report(token, 'NEEDS_MANUAL', '已自动填写并触发提交，若未自动跳转请手动确认后点「已提交，下一项」');
              }
            }, 450);
          }, 550);
        }

        runOnce(0);
      } catch (e) {
        window.__hmuEval.report($token, 'NEEDS_MANUAL', '页面结构较特殊，请手动提交后点「已提交，下一项」');
      }
    })();
    """.trimIndent()
}
