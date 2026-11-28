package de.kitshn.offline

/**
 * Stores raw API responses so recipes, meal plans and books stay readable without a
 * connection to the Tandoor server.
 *
 * Successful GET responses of [OfflineCachePolicy.isCacheable] endpoints are written here
 * by the request layer; when the server can't be reached they are served from here
 * (see `cachedGet` in TandoorOfflineRequests.kt).
 */
interface TandoorResponseCache {
    suspend fun get(key: String): String?
    suspend fun put(key: String, kind: String?, body: String)

    /** All bodies of the given [kind] whose key starts with [keyPrefix]. */
    suspend fun bodiesOfKind(kind: String, keyPrefix: String): List<String>

    suspend fun deleteOlderThan(epochMillis: Long)
    suspend fun clear()
}

object OfflineCachePolicy {

    /** Full recipe (`/recipe/{id}/`), used to answer recipe searches offline. */
    const val KIND_RECIPE = "recipe"

    /** Meal plans of a wide date range, used to answer any meal plan window offline. */
    const val KIND_MEAL_PLAN_RANGE = "meal_plan_range"

    const val KIND_META = "meta"

    private val cacheablePaths = listOf(
        "/recipe/",
        "/recipe-book/",
        "/recipe-book-entry/",
        "/meal-plan/",
        "/meal-type/",
        "/keyword/",
        "/cook-log/",
        "/user/",
        "/user-preference/",
        "/server-settings/",
        "/space/",
    )

    private val recipeDetail = Regex("^/recipe/\\d+/$")

    fun normalize(endpoint: String): String =
        if(endpoint.startsWith("/")) endpoint else "/$endpoint"

    /**
     * Only read-only data that is needed to browse recipes, meal plans and books.
     * Shopping, foods and units already live in the local Room database (repositories).
     */
    fun isCacheable(endpoint: String): Boolean {
        if(endpoint.startsWith("@")) return false
        val normalized = normalize(endpoint)
        if(normalized.contains("share=")) return false

        val path = normalized.substringBefore('?')
        return cacheablePaths.any { path.startsWith(it) }
    }

    fun kindOf(endpoint: String): String? =
        if(recipeDetail.matches(normalize(endpoint))) KIND_RECIPE else null

    /** Keys are scoped per server and user so that accounts never see each other's data. */
    fun key(scope: String, endpoint: String): String = "$scope|${normalize(endpoint)}"

    fun scopePrefix(scope: String): String = "$scope|"

    fun mealPlanRangeKey(scope: String): String = "$scope|#meal-plan-range"

    fun lastPrefetchKey(scope: String): String = "$scope|#last-prefetch"
}
