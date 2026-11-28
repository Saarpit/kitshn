package de.kitshn.offline

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import co.touchlab.kermit.Logger
import de.kitshn.api.tandoor.TandoorClient
import de.kitshn.api.tandoor.TandoorRequestsError
import kotlinx.coroutines.CancellationException

/** Debug switch (Settings → Debug) to test offline behaviour without touching the device's network. */
object OfflineDebug {
    var simulateOffline by mutableStateOf(false)
}

/**
 * GET with offline support for [OfflineCachePolicy.isCacheable] endpoints:
 *
 * - known offline (last call was a transport failure): answer from the cache right away
 *   instead of waiting for another timeout; the session's probe flips back to online
 * - online: fetch, store the response, return it
 * - transport failure: fall back to the cache
 *
 * HTTP errors (4xx/5xx) are passed through, the server was reachable after all.
 */
internal suspend fun TandoorClient.cachedGet(endpoint: String, fetch: suspend () -> String): String {
    val cache = responseCache
    if(cache == null || !OfflineCachePolicy.isCacheable(endpoint)) return fetch()

    val key = OfflineCachePolicy.key(cacheScope, endpoint)

    if(!lastCallSucceeded.value) {
        offlineLookup(cache, endpoint, key)?.let { return it }
    }

    val body = try {
        fetch()
    } catch(e: TandoorRequestsError) {
        if(!e.isNetworkFailure) throw e
        offlineLookup(cache, endpoint, key)?.let { return it }
        throw e
    }

    try {
        cache.put(key, OfflineCachePolicy.kindOf(endpoint), body)
    } catch(e: CancellationException) {
        throw e
    } catch(e: Exception) {
        Logger.w("OfflineRequests") { "Could not cache $endpoint: ${e.message}" }
    }

    return body
}

private suspend fun TandoorClient.offlineLookup(
    cache: TandoorResponseCache,
    endpoint: String,
    key: String
): String? {
    cache.get(key)?.let { return it }

    val prefix = OfflineCachePolicy.scopePrefix(cacheScope)
    val rangeKey = OfflineCachePolicy.mealPlanRangeKey(cacheScope)

    // suspend lookups up front, the synthesizer itself is pure
    val normalized = OfflineCachePolicy.normalize(endpoint)
    val path = normalized.substringBefore('?')
    val recipeBodies = if(path == "/recipe/") cache.bodiesOfKind(OfflineCachePolicy.KIND_RECIPE, prefix) else emptyList()
    val mealPlanRange = if(path == "/meal-plan/") cache.get(rangeKey) else null

    return OfflineResponseSynthesizer.synthesize(
        endpoint = endpoint,
        recipeBodies = { recipeBodies },
        mealPlanRangeBody = { mealPlanRange }
    )
}
