@file:OptIn(ExperimentalTime::class)

package de.kitshn.offline

import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import co.touchlab.kermit.Logger
import de.kitshn.SettingsViewModel
import de.kitshn.api.tandoor.TandoorClient
import de.kitshn.api.tandoor.getObject
import de.kitshn.api.tandoor.route.TandoorRecipeQueryParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.ExperimentalTime

/**
 * Keeps recipes, their images, the meal plan and recipe books available offline.
 *
 * Runs in the background while online (at most every [MIN_INTERVAL]) and issues the same
 * requests the views do, so the response cache hits later. Recipes are only fetched again
 * when their `updated_at` changed. Images go to Coil's disk cache, which Coil serves
 * without network access.
 */
class OfflinePrefetcher(
    private val cache: TandoorResponseCache,
    private val settings: SettingsViewModel,
    private val scope: CoroutineScope,
) {
    private val mutex = Mutex()

    fun launch(client: TandoorClient, context: PlatformContext, force: Boolean = false) {
        val appContext = context.applicationPlatformContext()
        scope.launch { prefetch(client, appContext, force) }
    }

    suspend fun prefetch(client: TandoorClient, context: PlatformContext, force: Boolean = false) {
        if(!mutex.tryLock()) return
        try {
            if(!settings.getOfflineRecipesEnabled.first()) return
            if(client.responseCache == null || !client.lastCallSucceeded.value) return

            val now = Clock.System.now().toEpochMilliseconds()
            val lastRunKey = OfflinePrefetcherKeys.lastRun(client)
            val lastRun = cache.get(lastRunKey)?.toLongOrNull() ?: 0L
            if(!force && now - lastRun < MIN_INTERVAL.inWholeMilliseconds) return

            Logger.i(TAG) { "offline prefetch started" }

            prefetchRecipes(client, context)
            prefetchMealPlans(client)
            prefetchRecipeBooks(client)

            cache.put(lastRunKey, OfflineCachePolicy.KIND_META, now.toString())
            cache.deleteOlderThan(now - MAX_AGE.inWholeMilliseconds)

            Logger.i(TAG) { "offline prefetch finished" }
        } catch(e: CancellationException) {
            throw e
        } catch(e: Exception) {
            // usually the connection dropped; the next run continues where data is missing
            Logger.w(TAG) { "offline prefetch aborted: ${e.message}" }
        } finally {
            mutex.unlock()
        }
    }

    private suspend fun prefetchRecipes(client: TandoorClient, context: PlatformContext) {
        val overviews = client.recipe.listAll(TandoorRecipeQueryParameters()).results
        val imageLoader = SingletonImageLoader.get(context)

        var fetched = 0
        overviews.forEach { overview ->
            val key = OfflineCachePolicy.key(client.cacheScope, "/recipe/${overview.id}/")
            val cachedUpdatedAt = cache.get(key)?.let { updatedAtOf(it) }

            val stepImages = if(cachedUpdatedAt != overview.updated_at) {
                // stores /recipe/{id}/ in the response cache as a side effect
                val recipe = client.recipe.retrieve(overview.id)
                fetched++
                recipe.steps.mapNotNull { it.file?.preview }
            } else {
                emptyList()
            }

            prefetchCookLogPreview(client, overview.id)

            (listOfNotNull(overview.image) + stepImages).forEach { url ->
                prefetchImage(client, context, imageLoader, url)
            }
        }

        Logger.i(TAG) { "recipes: ${overviews.size} total, $fetched fetched" }
    }

    /** Same two requests as RecipeActivityPreviewCard, so the card works offline. */
    private suspend fun prefetchCookLogPreview(client: TandoorClient, recipeId: Int) {
        val first = client.cookLog.list(recipeId = recipeId, pageSize = 1, page = 1)
        if(first.count > 0) client.cookLog.list(recipeId = recipeId, page = first.count, pageSize = 1)
    }

    private suspend fun prefetchImage(
        client: TandoorClient,
        context: PlatformContext,
        imageLoader: coil3.ImageLoader,
        url: String
    ) {
        val request = client.media.createImageBuilder(context, url)
            .memoryCachePolicy(CachePolicy.DISABLED)
            // only the disk cache matters, keep decoding cheap
            .size(64, 64)
            .build()

        imageLoader.execute(request)
    }

    /**
     * Views ask for windows relative to "today", so we store one wide range and cut the
     * requested window out of it when offline (see [OfflineResponseSynthesizer.mealPlanList]).
     */
    private suspend fun prefetchMealPlans(client: TandoorClient) {
        val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
        val from = today.minus(MEAL_PLAN_DAYS_BACK, DateTimeUnit.DAY)
        val to = today.plus(MEAL_PLAN_DAYS_AHEAD, DateTimeUnit.DAY)

        val response = client.getObject(
            "/meal-plan/?page=1&page_size=1000&from_date=${iso(from)}&to_date=${iso(to)}"
        )
        val results = response["results"] as? JsonArray ?: return

        cache.put(
            OfflineCachePolicy.mealPlanRangeKey(client.cacheScope),
            OfflineCachePolicy.KIND_MEAL_PLAN_RANGE,
            results.toString()
        )
    }

    private suspend fun prefetchRecipeBooks(client: TandoorClient) {
        client.recipeBook.listAll().results.forEach { book ->
            client.recipeBook.listAllEntries(bookId = book.id)
        }
    }

    private fun updatedAtOf(body: String): String? = try {
        (Json.parseToJsonElement(body).jsonObject["updated_at"] as? JsonPrimitive)?.contentOrNull
    } catch(_: Exception) {
        null
    }

    private fun iso(date: LocalDate): String = date.toString()

    companion object {
        private const val TAG = "OfflinePrefetcher"

        val MIN_INTERVAL = 6.hours
        val MAX_AGE = 60.days

        private const val MEAL_PLAN_DAYS_BACK = 14
        private const val MEAL_PLAN_DAYS_AHEAD = 42
    }
}

private object OfflinePrefetcherKeys {
    fun lastRun(client: TandoorClient) = OfflineCachePolicy.lastPrefetchKey(client.cacheScope)
}

/** Application context on Android (prefetching outlives the activity), the context itself elsewhere. */
expect fun PlatformContext.applicationPlatformContext(): PlatformContext
