package com.example.campushub

import com.example.campushub.data.academic.TongjiAcademicApiClient
import com.example.campushub.data.auth.TongjiSsoAutoLoginRunner
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SsoAutoRenewalHelperTest {

  @Test
  fun academicAuthErrorJson_detectsAuthCodesAndMessages() {
    assertTrue(TongjiAcademicApiClient.isAuthErrorJson("""{"code":401,"msg":"未登录"}"""))
    assertTrue(TongjiAcademicApiClient.isAuthErrorJson("""{"code":"403","msg":"forbidden"}"""))
    assertTrue(TongjiAcademicApiClient.isAuthErrorJson("""{"code":500,"msg":"当前会话已过期，请重新登录"}"""))
    assertTrue(TongjiAcademicApiClient.isAuthErrorJson("""{"code":200,"message":"Session expired"}"""))

    assertFalse(TongjiAcademicApiClient.isAuthErrorJson("""{"code":200,"msg":"ok","data":{"uid":"123"}}"""))
    assertFalse(TongjiAcademicApiClient.isAuthErrorJson("""{"code":500,"msg":"参数错误"}"""))
    assertFalse(TongjiAcademicApiClient.isAuthErrorJson("""not json"""))
  }

  @Test
  fun ssoHostAndAutofillJs_handleHeadlessViewportAndHosts() {
    assertTrue(TongjiSsoAutoLoginRunner.isSsoHost("https://iam.tongji.edu.cn/idp/authcenter/ActionAuthChain"))
    assertTrue(TongjiSsoAutoLoginRunner.isSsoHost("https://ids.tongji.edu.cn:8443/amserver/UI/Login"))
    assertFalse(TongjiSsoAutoLoginRunner.isSsoHost("https://canvas.tongji.edu.cn/"))

    val js = TongjiSsoAutoLoginRunner.buildAutofillJs("2350000", "secret", autoSubmit = true)
    assertTrue(js.contains("window.innerWidth > 0 && window.innerHeight > 0"))
    assertTrue(js.contains("cur = cur.parentElement"))
    assertTrue(js.contains("=== 'input' && (el.type || '').toLowerCase() === 'hidden'"))

    val probes = TongjiSsoAutoLoginRunner.SSO_COOKIE_PROBE_URLS
    assertTrue(probes.any { it.contains("/idp/") })
    assertTrue(probes.any { it.contains("/amserver/") })

    val clickJs = TongjiSsoAutoLoginRunner.buildClickSsoLinkJs()
    assertTrue(clickJs.contains("logout"))
    assertTrue(clickJs.contains("iam.tongji.edu.cn"))
    assertTrue(clickJs.contains("'/login'"))
  }
}
