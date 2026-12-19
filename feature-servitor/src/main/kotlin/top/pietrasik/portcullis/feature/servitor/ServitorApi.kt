package top.pietrasik.portcullis.feature.servitor

import okhttp3.HttpUrl
import okhttp3.Request
import top.pietrasik.portcullis.core.network.ApiClient
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.core.network.once
import top.pietrasik.portcullis.feature.servitor.models.SessionList

/**
 * The servitor's endpoints, hand-written as PanelApi's are: a generated client routes a 304 into
 * its error branch, and servitor answers 304 on the file listings and the thumbs.
 */
class ServitorApi(private val api: ApiClient, private val base: HttpUrl) {

    /**
     * Every session still held, most recent activity first. A released session is gone rather than
     * listed, so the answer needs no filtering.
     *
     * This route sends no etag, so each call costs the whole list. Staying current is the event
     * stream's job, not a poll's.
     */
    suspend fun sessions(): Poll<SessionList> = once {
        val url = requireNotNull(base.resolve("api/v1/sessions")) { "servitor base must be absolute: $base" }
        api.send(Request.Builder().url(url).build(), SessionList.serializer())
    }
}
