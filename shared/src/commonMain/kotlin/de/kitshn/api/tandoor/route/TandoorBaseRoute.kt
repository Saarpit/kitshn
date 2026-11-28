package de.kitshn.api.tandoor.route

import com.eygraber.uri.Uri
import de.kitshn.api.tandoor.TandoorClient
import de.kitshn.api.tandoor.getObject
import de.kitshn.api.tandoor.getObjectLong
import de.kitshn.api.tandoor.model.TandoorPagedResponse
import de.kitshn.json
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext

/** Base for typed routes; shares the paginated-list machinery. */
abstract class TandoorBaseRoute(
    open val client: TandoorClient
) {
    /**
     * Fetches a single page. Endpoint-specific filters go in [extraParams].
     * [longTimeout] uses the long request timeout instead of the short one.
     */
    protected suspend inline fun <reified T> listPage(
        path: String,
        page: Int = 1,
        pageSize: Int? = null,
        query: String? = null,
        extraParams: Iterable<Pair<String, String?>> = emptyList(),
        longTimeout: Boolean = false,
    ): TandoorPagedResponse<T> = withContext(Dispatchers.IO) {
        val builder = Uri.Builder().appendEncodedPath(path.trimStart('/'))
        builder.appendQueryParameter("page", page.toString())
        if (pageSize != null) builder.appendQueryParameter("page_size", pageSize.toString())
        if (query != null) builder.appendQueryParameter("query", query)
        extraParams.forEach { (k, v) -> if (v != null) builder.appendQueryParameter(k, v) }

        val endpoint = builder.build().toString()
        val response = if (longTimeout) client.getObjectLong(endpoint) else client.getObject(endpoint)
        json.decodeFromString<TandoorPagedResponse<T>>(response.toString())
    }

    /**
     * Walks every page, aggregating results; return `true` from [onPageReceived] to stop early.
     *
     * Set [longTimeout] for background bulk loads of expensive endpoints: on slow servers a
     * single large page can take longer than the short timeout (e.g. ~11 s for 200 foods),
     * which would make the sync fail over and over.
     */
    protected suspend inline fun <reified T> listAllPages(
        path: String,
        pageSize: Int = 200,
        query: String? = null,
        extraParams: Iterable<Pair<String, String?>> = emptyList(),
        longTimeout: Boolean = false,
        crossinline onPageReceived: suspend (List<T>) -> Boolean,
    ): TandoorPagedResponse<T> = withContext(Dispatchers.IO) {
        var page = 1
        val all = mutableListOf<T>()
        var first: TandoorPagedResponse<T>? = null
        while (true) {
            val resp = listPage<T>(path, page, pageSize, query, extraParams, longTimeout)
            if (first == null) first = resp
            all.addAll(resp.results)
            val stop = onPageReceived(resp.results)
            if (stop || resp.next == null) break
            page++
        }
        first.copy(results = all, next = null, count = all.size)
    }
}
