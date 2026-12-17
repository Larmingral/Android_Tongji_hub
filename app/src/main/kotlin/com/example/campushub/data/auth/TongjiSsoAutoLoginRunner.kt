package com.example.campushub.data.auth

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import java.lang.ref.WeakReference
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

sealed interface SsoRefreshResult {
  data object Success : SsoRefreshResult

  data class Failed(
    val reason: String,
    val requiresInteractiveLogin: Boolean = false,
  ) : SsoRefreshResult
}

object TongjiSsoAutoLoginRunner {

  private val refreshMutex = Mutex()
  private val json = Json { isLenient = true }
  @Volatile private var foregroundActivityRef: WeakReference<Activity>? = null

  internal val SSO_COOKIE_PROBE_URLS =
    listOf(
      "https://iam.tongji.edu.cn/",
      "https://iam.tongji.edu.cn/idp/",
      "https://iam.tongji.edu.cn/idp/authcenter/",
      "https://iam.tongji.edu.cn/idp/profile/",
      "https://ids.tongji.edu.cn/",
      "https://ids.tongji.edu.cn/amserver/",
      "https://ids.tongji.edu.cn/amserver/UI/Login",
    )

  fun attachActivity(activity: Activity) {
    foregroundActivityRef = WeakReference(activity)
  }

  fun detachActivity(activity: Activity) {
    if (foregroundActivityRef?.get() === activity) {
      foregroundActivityRef = null
    }
  }

  fun isSsoHost(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val lower = url.lowercase()
    return lower.contains("iam.tongji.edu.cn") || lower.contains("ids.tongji.edu.cn")
  }

  fun hasSsoSessionCookie(): Boolean =
    runCatching {
      val cm = CookieManager.getInstance()
      SSO_COOKIE_PROBE_URLS.any { !cm.getCookie(it).isNullOrBlank() }
    }.getOrDefault(false)

  fun hasAnyTongjiCookie(extraUrl: String? = null): Boolean =
    hasSsoSessionCookie() ||
      runCatching {
        val cm = CookieManager.getInstance()
        val extraHasCookie =
          !extraUrl.isNullOrBlank() && !cm.getCookie(extraUrl).isNullOrBlank()
        extraHasCookie ||
          !cm.getCookie("https://canvas.tongji.edu.cn/").isNullOrBlank() ||
          !cm.getCookie("https://1.tongji.edu.cn/").isNullOrBlank()
      }.getOrDefault(false)

  fun buildAutofillJs(
    username: String,
    password: String,
    autoSubmit: Boolean,
  ): String {
    val userLit = json.encodeToString(username)
    val passLit = json.encodeToString(password)
    val autoLit = if (autoSubmit) "true" else "false"
    return """
      (function() {
        var userVal = $userLit;
        var passVal = $passLit;
        var autoSubmit = $autoLit;

        if (autoSubmit && window.__campusAutoLoginSubmitted) {
          return 'ALREADY_SUBMITTED';
        }

        function isVisible(el) {
          if (!el) return false;
          if (el.tagName && el.tagName.toLowerCase() === 'input' && (el.type || '').toLowerCase() === 'hidden') {
            return false;
          }
          for (var cur = el; cur && cur.nodeType === 1; cur = cur.parentElement) {
            var style = window.getComputedStyle(cur);
            if (!style || style.display === 'none' || style.visibility === 'hidden' || style.opacity === '0') {
              return false;
            }
          }
          if (window.innerWidth > 0 && window.innerHeight > 0) {
            var rect = el.getBoundingClientRect();
            if (rect.width <= 0 || rect.height <= 0) {
              return false;
            }
          }
          return true;
        }

        function setInputValue(el, value) {
          if (!el) return;
          el.setAttribute('autocapitalize', 'off');
          el.setAttribute('autocorrect', 'off');
          el.setAttribute('spellcheck', 'false');
          var descriptor = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value');
          if (descriptor && descriptor.set) {
            descriptor.set.call(el, value);
          } else {
            el.value = value;
          }
          el.dispatchEvent(new Event('input', { bubbles: true }));
          el.dispatchEvent(new Event('change', { bubbles: true }));
        }

        var inputs = Array.prototype.slice.call(document.querySelectorAll('input')).filter(isVisible);
        var exactPass = document.getElementById('j_password');
        var passInput = (exactPass && isVisible(exactPass)) ? exactPass : inputs.find(function(el) {
          return (el.type || '').toLowerCase() === 'password';
        });
        if (!passInput) {
          return 'FORM_NOT_FOUND';
        }

        var captchaRegex = /captcha|kaptcha|verify|sms|otp|code|动态码|验证码/i;
        var captchaInput = inputs.find(function(el) {
          if (el === passInput) return false;
          var hint = (el.name || '') + ' ' + (el.id || '') + ' ' + (el.placeholder || '') + ' ' + (el.className || '');
          return captchaRegex.test(hint);
        });
        var hasCaptchaWidget = Array.prototype.slice.call(
          document.querySelectorAll('img[src*="captcha"], img[src*="kaptcha"], .nc_wrapper, .geetest_holder, .yidun')
        ).some(isVisible);

        var exactUser = document.getElementById('j_username');
        var userInput = (exactUser && isVisible(exactUser)) ? exactUser : (inputs.find(function(el) {
          if (el === passInput || el === captchaInput) return false;
          var type = (el.type || 'text').toLowerCase();
          if (type !== 'text' && type !== 'email' && type !== 'tel' && type !== '') return false;
          var hint = (el.name || '') + ' ' + (el.id || '') + ' ' + (el.placeholder || '');
          return /user|account|uid|name|学号|账号|工号|用户名/i.test(hint);
        }) || inputs.find(function(el) {
          if (el === passInput || el === captchaInput) return false;
          var type = (el.type || 'text').toLowerCase();
          return type === 'text' || type === 'email' || type === 'tel' || type === '';
        }));

        if (!userInput) {
          return 'FORM_NOT_FOUND';
        }

        setInputValue(userInput, userVal);
        setInputValue(passInput, passVal);

        if (!autoSubmit) {
          return 'FILLED';
        }

        if ((captchaInput && !(captchaInput.value || '').trim()) || hasCaptchaWidget) {
          return 'CAPTCHA_REQUIRED';
        }

        var exactBtn = document.getElementById('loginButton');
        var buttons = Array.prototype.slice.call(
          document.querySelectorAll('button, input[type="submit"], a[role="button"], div[role="button"]')
        ).filter(isVisible);

        var submitBtn = (exactBtn && isVisible(exactBtn)) ? exactBtn : buttons.find(function(btn) {
          var txt = (btn.innerText || btn.value || '').trim();
          var hint = (btn.id || '') + ' ' + (btn.className || '') + ' ' + txt;
          return (btn.type || '').toLowerCase() === 'submit' || /login|submit|signin|登\s*录|sign\s*in/i.test(hint);
        });

        window.__campusAutoLoginSubmitted = true;
        setTimeout(function() {
          if (submitBtn) {
            submitBtn.click();
          } else if (passInput.form) {
            passInput.form.submit();
          }
        }, 120);

        return 'SUBMITTED';
      })();
    """.trimIndent()
  }

  private fun buildDetectLoginFormJs(): String =
    """
      (function() {
        var inputs = Array.prototype.slice.call(document.querySelectorAll('input'));
        var exactPass = document.getElementById('j_password');
        var hasPass = !!exactPass || inputs.some(function(el) {
          return (el.type || '').toLowerCase() === 'password';
        });
        return hasPass ? 'HAS_FORM' : 'NO_FORM';
      })();
    """.trimIndent()

  internal fun buildClickSsoLinkJs(): String =
    """
      (function() {
        if (window.__campusSsoLinkClicked) {
          return 'ALREADY_CLICKED';
        }
        var candidates = Array.prototype.slice.call(
          document.querySelectorAll('a, button, input[type="button"], input[type="submit"], [role="button"]')
        );
        var match = candidates.find(function(el) {
          var href = (el.getAttribute && (el.getAttribute('href') || '') || el.href || '').toLowerCase();
          var text = (el.innerText || el.value || '').trim();
          if (href.indexOf('logout') >= 0) return false;
          return href.indexOf('iam.tongji.edu.cn') >= 0 ||
            href.indexOf('ids.tongji.edu.cn') >= 0 ||
            href.indexOf('/saml') >= 0 ||
            href.indexOf('/openid') >= 0 ||
            href.indexOf('/oauth') >= 0 ||
            href.indexOf('/cas') >= 0 ||
            /统一身份认证|统一认证|同济/.test(text);
        });
        if (!match) {
          match = candidates.find(function(el) {
            var href = (el.getAttribute && (el.getAttribute('href') || '') || el.href || '').toLowerCase();
            return href.indexOf('/login') >= 0 && href.indexOf('logout') < 0;
          });
        }
        if (!match) {
          return 'NOT_FOUND';
        }
        window.__campusSsoLinkClicked = true;
        match.click();
        return 'CLICKED';
      })();
    """.trimIndent()

  @SuppressLint("SetJavaScriptEnabled")
  suspend fun refreshSession(
    context: Context,
    entryUrl: String,
    expectedHost: String,
    credentials: TongjiCredentials?,
    timeoutMs: Long = 25_000L,
    verifyAuthenticated: suspend () -> Boolean,
  ): SsoRefreshResult =
    refreshMutex.withLock {
      val appContext = context.applicationContext
      val deferred = CompletableDeferred<SsoRefreshResult>()
      var webView: WebView? = null
      var hostContainer: FrameLayout? = null
      val visitedSso = AtomicBoolean(false)
      val runnerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

      try {
        withContext(Dispatchers.Main.immediate) {
          val cm = CookieManager.getInstance()
          cm.setAcceptCookie(true)

          val activeActivity =
            foregroundActivityRef?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }

          val wv =
            WebView(activeActivity ?: appContext).apply {
              cm.setAcceptThirdPartyCookies(this, true)
              settings.javaScriptEnabled = true
              settings.domStorageEnabled = true
              settings.useWideViewPort = true
              settings.loadWithOverviewMode = true
              settings.javaScriptCanOpenWindowsAutomatically = false
              settings.cacheMode = WebSettings.LOAD_NO_CACHE
              settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
              webChromeClient = WebChromeClient()
            }

          var attachedToWindow = false
          val decor = activeActivity?.window?.decorView as? ViewGroup
          if (decor != null) {
            attachedToWindow =
              runCatching {
                val width = decor.width.takeIf { it > 0 } ?: 1080
                val height = decor.height.takeIf { it > 0 } ?: 1920
                val container =
                  FrameLayout(activeActivity).apply {
                    alpha = 0f
                    translationX = -10_000f
                    isClickable = false
                    isFocusable = false
                    isFocusableInTouchMode = false
                    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    addView(
                      wv,
                      FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                      ),
                    )
                  }
                decor.addView(container, FrameLayout.LayoutParams(width, height))
                hostContainer = container
                true
              }.getOrDefault(false)
          }

          if (!attachedToWindow) {
            wv.measure(
              View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
              View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
            )
            wv.layout(0, 0, 1080, 1920)
          }
          webView = wv

          var submittedOnce = false
          var clickedNonLoginSso = false
          var verifyJob: Job? = null
          var autofillJob: Job? = null
          var periodicVerifyJob: Job? = null

          wv.webViewClient =
            object : WebViewClient() {
              override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (isSsoHost(url)) {
                  visitedSso.set(true)
                }
              }

              override fun onPageFinished(view: WebView?, url: String?) {
                if (deferred.isCompleted || view == null || url.isNullOrBlank()) return
                CookieManager.getInstance().flush()
                val host = runCatching { URI(url).host.orEmpty() }.getOrDefault("")

                if (host.equals(expectedHost, ignoreCase = true)) {
                  verifyJob?.cancel()
                  verifyJob =
                    runnerScope.launch {
                      if (url.lowercase().contains("/login")) {
                        delay(1000L)
                        if (deferred.isCompleted) return@launch
                        val cur = view.url.orEmpty()
                        val curHost = runCatching { URI(cur).host.orEmpty() }.getOrDefault("")
                        if (curHost.equals(expectedHost, ignoreCase = true) && cur.lowercase().contains("/login")) {
                          if (evaluateString(view, buildClickSsoLinkJs()) == "CLICKED") {
                            return@launch
                          }
                        }
                      }

                      repeat(14) { attempt ->
                        delay(if (attempt == 0) 350L else 500L)
                        if (deferred.isCompleted) return@launch
                        val currentUrl = view.url.orEmpty()
                        if (isSsoHost(currentUrl)) return@launch
                        CookieManager.getInstance().flush()
                        val authed = withContext(Dispatchers.IO) { verifyAuthenticated() }
                        if (authed) {
                          CookieManager.getInstance().flush()
                          deferred.complete(SsoRefreshResult.Success)
                          return@launch
                        }
                        if (attempt == 3 && !visitedSso.get() && !clickedNonLoginSso) {
                          clickedNonLoginSso = true
                          if (evaluateString(view, buildClickSsoLinkJs()) == "CLICKED") {
                            return@launch
                          }
                        }
                      }
                      if (submittedOnce && !deferred.isCompleted) {
                        val currentUrl = view.url.orEmpty()
                        if (!isSsoHost(currentUrl) && !currentUrl.lowercase().contains("/login")) {
                          deferred.complete(
                            SsoRefreshResult.Failed(
                              reason = "统一认证已返回但目标站点会话尚未生效，请重试或点开网页确认",
                              requiresInteractiveLogin = false,
                            )
                          )
                        }
                      }
                    }
                  return
                }

                if (isSsoHost(url)) {
                  visitedSso.set(true)
                  verifyJob?.cancel()
                  autofillJob?.cancel()
                  autofillJob =
                    runnerScope.launch {
                      if (credentials == null) {
                        delay(2000L)
                        if (deferred.isCompleted) return@launch
                        val currentUrl = view.url.orEmpty()
                        if (isSsoHost(currentUrl) && evaluateString(view, buildDetectLoginFormJs()) == "HAS_FORM") {
                          deferred.complete(
                            SsoRefreshResult.Failed(
                              reason = "登录态已过期，请保存同济统一认证账密开启自动续期，或点开网页登录一次",
                              requiresInteractiveLogin = true,
                            )
                          )
                        }
                        return@launch
                      }

                      if (submittedOnce) {
                        delay(3500L)
                        if (!deferred.isCompleted && isSsoHost(view.url)) {
                          deferred.complete(
                            SsoRefreshResult.Failed(
                              reason = "统一身份认证未跳转，请检查保存的学号/密码或打开网页登录确认",
                              requiresInteractiveLogin = true,
                            )
                          )
                        }
                        return@launch
                      }

                      val js =
                        buildAutofillJs(
                          username = credentials.username,
                          password = credentials.password,
                          autoSubmit = true,
                        )
                      repeat(10) {
                        delay(350L)
                        if (deferred.isCompleted) return@launch
                        when (evaluateString(view, js)) {
                          "CAPTCHA_REQUIRED" -> {
                            deferred.complete(
                              SsoRefreshResult.Failed(
                                reason = "本次统一身份认证需要验证码/二次验证，请打开网页手动完成",
                                requiresInteractiveLogin = true,
                              )
                            )
                            return@launch
                          }
                          "SUBMITTED", "ALREADY_SUBMITTED" -> {
                            submittedOnce = true
                            return@launch
                          }
                        }
                      }
                    }
                }
              }
            }

          wv.loadUrl(entryUrl)
          periodicVerifyJob =
            runnerScope.launch {
              delay(900L)
              while (!deferred.isCompleted) {
                val curUrl = wv.url.orEmpty()
                val curHost = runCatching { URI(curUrl).host.orEmpty() }.getOrDefault("")
                if (curHost.equals(expectedHost, ignoreCase = true) &&
                  !isSsoHost(curUrl) &&
                  !curUrl.lowercase().contains("/login")
                ) {
                  CookieManager.getInstance().flush()
                  val authed = withContext(Dispatchers.IO) { verifyAuthenticated() }
                  if (authed) {
                    CookieManager.getInstance().flush()
                    deferred.complete(SsoRefreshResult.Success)
                    return@launch
                  }
                }
                delay(900L)
              }
            }
        }

        withTimeoutOrNull(timeoutMs) { deferred.await() }
          ?: SsoRefreshResult.Failed(
            reason =
              if (visitedSso.get() && credentials == null) {
                "登录态已过期，请保存同济统一认证账密或切换网页端登录一次"
              } else {
                "后台自动续期超时，请点重试或切换网页端确认"
              },
            requiresInteractiveLogin = visitedSso.get() && credentials == null,
          )
      } catch (e: Exception) {
        SsoRefreshResult.Failed(
          reason = "后台自动续期失败：${e.message ?: "未知异常"}",
          requiresInteractiveLogin = false,
        )
      } finally {
        withContext(NonCancellable + Dispatchers.Main.immediate) {
          runnerScope.cancel()
          (hostContainer?.parent as? ViewGroup)?.removeView(hostContainer)
          hostContainer = null
          webView?.stopLoading()
          webView?.destroy()
          webView = null
        }
      }
    }

  private suspend fun evaluateString(webView: WebView, js: String): String =
    suspendCancellableCoroutine { cont ->
      webView.evaluateJavascript(js) { raw ->
        val decoded =
          raw?.let {
            runCatching { json.decodeFromString<String>(it) }.getOrNull()
          }.orEmpty()
        if (cont.isActive) cont.resume(decoded)
      }
    }
}
