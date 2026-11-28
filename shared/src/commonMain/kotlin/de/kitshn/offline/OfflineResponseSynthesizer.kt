package de.kitshn.offline

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Builds API-shaped answers from cached data when the exact request was never cached.
 *
 * Views ask for windows that move with the current day (meal plan) or for arbitrary search
 * terms (recipes), so an exact-URL cache alone would hardly ever hit offline. These
 * functions answer such requests from the full recipes and the wide meal plan range that
 * [OfflinePrefetcher] stores.
 *
 * All functions are pure and return `null` if the request can't be answered.
 */
object OfflineResponseSynthesizer {

    private val recipeListPath = Regex("^/recipe/$")
    private val mealPlanListPath = Regex("^/meal-plan/$")

    /** Filters we can evaluate locally. Any other filter -> empty result instead of wrong data. */
    private val supportedRecipeParams = setOf(
        "page", "page_size", "query", "keywords", "keywords_or", "keywords_and", "sort_order", "random"
    )

    private const val DEFAULT_PAGE_SIZE = 25

    fun synthesize(
        endpoint: String,
        recipeBodies: () -> List<String>,
        mealPlanRangeBody: () -> String?
    ): String? {
        val normalized = OfflineCachePolicy.normalize(endpoint)
        val path = normalized.substringBefore('?')
        val params = parseQuery(normalized.substringAfter('?', ""))

        return when {
            recipeListPath.matches(path) -> recipeList(params, recipeBodies())
            mealPlanListPath.matches(path) -> mealPlanList(params, mealPlanRangeBody())
            else -> null
        }
    }

    fun recipeList(allParams: Map<String, List<String>>, recipeBodies: List<String>): String {
        // the search view always sends new=false&random=false; those don't filter anything
        val params = allParams.filterNot { (name, values) ->
            name == "new" && values.all { it == "false" }
        }

        val page = params.first("page")?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val pageSize = params.first("page_size")?.toIntOrNull()?.coerceAtLeast(1) ?: DEFAULT_PAGE_SIZE

        if(params.keys.any { it !in supportedRecipeParams }) return paged(emptyList(), page, pageSize)

        val recipes = recipeBodies.mapNotNull { parseObject(it) }
            .distinctBy { it["id"]?.jsonPrimitive?.intOrNull }

        val query = params.first("query")?.let { fold(it) }?.takeIf { it.isNotBlank() }
        val anyKeywords = (params["keywords"].orEmpty() + params["keywords_or"].orEmpty())
            .mapNotNull { it.toIntOrNull() }.toSet()
        val allKeywords = params["keywords_and"].orEmpty().mapNotNull { it.toIntOrNull() }.toSet()

        var filtered = recipes.filter { recipe ->
            val keywordIds = recipe.keywordIds()
            (query == null || recipe.matchesQuery(query)) &&
                    (anyKeywords.isEmpty() || keywordIds.any { it in anyKeywords }) &&
                    (allKeywords.isEmpty() || keywordIds.containsAll(allKeywords))
        }

        filtered = if(params.first("random") == "true") {
            filtered.shuffled()
        } else {
            sortRecipes(filtered, params.first("sort_order"))
        }

        return paged(filtered, page, pageSize)
    }

    fun mealPlanList(params: Map<String, List<String>>, rangeBody: String?): String? {
        val entries = rangeBody?.let { parseArray(it) } ?: return null

        val from = params.first("from_date")
        val to = params.first("to_date")
        val mealType = params.first("meal_type")?.toIntOrNull()

        val filtered = entries.mapNotNull { it as? JsonObject }.filter { entry ->
            val entryFrom = entry.string("from_date")?.take(10) ?: return@filter false
            val entryTo = entry.string("to_date")?.take(10) ?: entryFrom

            // ISO dates compare correctly as strings; keep entries overlapping [from, to]
            (to == null || entryFrom <= to) &&
                    (from == null || entryTo >= from) &&
                    (mealType == null || entry["meal_type"]?.let { mt ->
                        (mt as? JsonObject)?.get("id")?.jsonPrimitive?.intOrNull
                    } == mealType)
        }

        val pageSize = params.first("page_size")?.toIntOrNull() ?: filtered.size.coerceAtLeast(1)
        return paged(filtered, 1, pageSize)
    }

    private fun sortRecipes(recipes: List<JsonObject>, sortOrder: String?): List<JsonObject> {
        val descending = sortOrder?.startsWith("-") == true
        val field = sortOrder?.removePrefix("-")

        val sorted = when(field) {
            "rating" -> recipes.sortedBy { it.double("rating") ?: -1.0 }
            "created_at" -> recipes.sortedBy { it.string("created_at") ?: "" }
            "updated_at" -> recipes.sortedBy { it.string("updated_at") ?: "" }
            "lastcooked" -> recipes.sortedBy { it.string("last_cooked") ?: "" }
            else -> return recipes.sortedBy { fold(it.string("name") ?: "") }
        }

        return if(descending) sorted.reversed() else sorted
    }

    private fun paged(items: List<JsonElement>, page: Int, pageSize: Int): String {
        val fromIndex = ((page - 1) * pageSize).coerceAtMost(items.size)
        val toIndex = (fromIndex + pageSize).coerceAtMost(items.size)

        return buildJsonObject {
            put("count", JsonPrimitive(items.size))
            put("next", if(toIndex < items.size) JsonPrimitive("offline?page=${page + 1}") else JsonNull)
            put("previous", if(page > 1) JsonPrimitive("offline?page=${page - 1}") else JsonNull)
            put("results", JsonArray(items.subList(fromIndex, toIndex)))
        }.toString()
    }

    private fun JsonObject.matchesQuery(foldedQuery: String): Boolean {
        val haystack = buildList {
            string("name")?.let { add(it) }
            string("description")?.let { add(it) }
            (this@matchesQuery["keywords"] as? JsonArray)?.forEach { keyword ->
                (keyword as? JsonObject)?.let { k ->
                    k.string("name")?.let { add(it) }
                    k.string("label")?.let { add(it) }
                }
            }
        }
        return haystack.any { fold(it).contains(foldedQuery) }
    }

    private fun JsonObject.keywordIds(): Set<Int> =
        (this["keywords"] as? JsonArray)?.mapNotNull {
            (it as? JsonObject)?.get("id")?.jsonPrimitive?.intOrNull
        }?.toSet() ?: emptySet()

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.double(key: String): Double? =
        (this[key] as? JsonPrimitive)?.doubleOrNull

    private fun parseObject(body: String): JsonObject? =
        runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()

    private fun parseArray(body: String): JsonArray? =
        runCatching { Json.parseToJsonElement(body).jsonArray }.getOrNull()

    private fun Map<String, List<String>>.first(key: String): String? = this[key]?.firstOrNull()

    /** Lowercase and strip common accents, so "creme" finds "Crème" and "kase" finds "Käse". */
    fun fold(text: String): String {
        val sb = StringBuilder(text.length)
        for(c in text.lowercase()) {
            when(c) {
                'à', 'á', 'â', 'ã', 'ä', 'å' -> sb.append('a')
                'ç' -> sb.append('c')
                'è', 'é', 'ê', 'ë' -> sb.append('e')
                'ì', 'í', 'î', 'ï' -> sb.append('i')
                'ñ' -> sb.append('n')
                'ò', 'ó', 'ô', 'õ', 'ö' -> sb.append('o')
                'ù', 'ú', 'û', 'ü' -> sb.append('u')
                'ß' -> sb.append("ss")
                'œ' -> sb.append("oe")
                'æ' -> sb.append("ae")
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    fun parseQuery(query: String): Map<String, List<String>> {
        if(query.isBlank()) return emptyMap()
        return query.split('&')
            .filter { it.isNotEmpty() }
            .map { part ->
                val name = decode(part.substringBefore('='))
                val value = decode(part.substringAfter('=', ""))
                name to value
            }
            .groupBy({ it.first }, { it.second })
    }

    private fun decode(text: String): String {
        if('%' !in text && '+' !in text) return text

        val bytes = ArrayList<Byte>(text.length)
        var i = 0
        while(i < text.length) {
            val c = text[i]
            when {
                c == '+' -> { bytes.add(' '.code.toByte()); i++ }
                c == '%' && i + 2 < text.length -> {
                    val hex = text.substring(i + 1, i + 3).toIntOrNull(16)
                    if(hex != null) {
                        bytes.add(hex.toByte()); i += 3
                    } else {
                        c.toString().encodeToByteArray().forEach { bytes.add(it) }; i++
                    }
                }
                else -> { c.toString().encodeToByteArray().forEach { bytes.add(it) }; i++ }
            }
        }
        return bytes.toByteArray().decodeToString()
    }
}
