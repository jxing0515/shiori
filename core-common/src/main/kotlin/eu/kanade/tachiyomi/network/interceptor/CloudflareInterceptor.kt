package eu.kanade.tachiyomi.network.interceptor

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/** Android extensions inspect/reorder this application interceptor by name. The desktop host
 * has no challenge WebView: pass normal responses through and surface an interactive challenge
 * as a configuration/connection error, without retrying or treating its HTML as manga JSON. */
class CloudflareInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        if (response.header("cf-mitigated").equals("challenge", ignoreCase = true)) {
            response.close()
            throw IOException("服务器要求浏览器交互验证；扩展宿主不能在后台完成验证")
        }
        return response
    }
}
