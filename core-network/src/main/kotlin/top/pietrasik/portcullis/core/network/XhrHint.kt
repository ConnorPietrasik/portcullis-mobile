package top.pietrasik.portcullis.core.network

import okhttp3.Interceptor
import okhttp3.Response

/**
 * Declares the caller an XHR, which is what makes Authelia answer an expired session with a 401
 * instead of a 302 into the portal, which OkHttp would follow into a 200 full of HTML. A caller
 * that set the header keeps its own value. The app puts it on its one client, so every request
 * carries it.
 */
object XhrHint : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val hinted = if (request.header("X-Requested-With") != null) request
        else request.newBuilder().header("X-Requested-With", "XMLHttpRequest").build()
        return chain.proceed(hinted)
    }
}
