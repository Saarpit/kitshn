package de.kitshn.offline

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OfflineResponseSynthesizerTest {

    private fun recipe(id: Int, name: String, keywords: List<Pair<Int, String>> = emptyList(), rating: Double? = null) =
        """{"id":$id,"name":"$name","description":"","rating":${rating ?: "null"},
            "keywords":[${keywords.joinToString(",") { """{"id":${it.first},"name":"${it.second}","label":"${it.second}"}""" }}],
            "updated_at":"2026-11-2${id}T10:00:00+01:00","created_at":"2026-11-0${id}T10:00:00+01:00"}"""

    private val recipes = listOf(
        recipe(1, "Crème brûlée", listOf(45 to "nachtisch"), rating = 5.0),
        recipe(2, "Quiche Lorraine", listOf(10 to "herzhaft")),
        recipe(3, "Mousse au Chocolat", listOf(45 to "nachtisch", 10 to "herzhaft"), rating = 4.0),
    )

    private fun ids(body: String?) =
        Json.parseToJsonElement(body!!).jsonObject["results"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.int }

    private fun synth(endpoint: String, mealPlans: String? = null) =
        OfflineResponseSynthesizer.synthesize(endpoint, { recipes }, { mealPlans })

    @Test
    fun searchMatchesNameKeywordAndIgnoresAccents() {
        assertEquals(listOf(1, 3), ids(synth("/recipe/?page=1&page_size=20&query=nachtisch")))
        assertEquals(listOf(1), ids(synth("/recipe/?query=creme")))
        assertEquals(listOf(2), ids(synth("recipe/?query=quiche")))
    }

    @Test
    fun keywordFiltersOrAndAnd() {
        assertEquals(listOf(1, 3), ids(synth("/recipe/?keywords=45")))
        // default order is by name: Crème (1), Mousse (3), Quiche (2)
        assertEquals(listOf(1, 3, 2), ids(synth("/recipe/?keywords=45&keywords=10")))
        assertEquals(listOf(3), ids(synth("/recipe/?keywords_and=45&keywords_and=10")))
    }

    @Test
    fun unsupportedFilterGivesEmptyInsteadOfWrongData() {
        assertEquals(emptyList(), ids(synth("/recipe/?page=1&page_size=20&rating=5")))
        assertEquals(emptyList(), ids(synth("/recipe/?new=true")))
    }

    @Test
    fun searchViewDefaultsAreIgnored() {
        // exactly what the search view sends
        assertEquals(
            listOf(1, 3),
            ids(synth("/recipe/?page=1&page_size=36&query=nachtisch&new=false&random=false"))
        )
    }

    @Test
    fun sortingAndPaging() {
        assertEquals(listOf(1, 3, 2), ids(synth("/recipe/?sort_order=-rating")))

        val page1 = synth("/recipe/?page=1&page_size=2")!!
        val obj = Json.parseToJsonElement(page1).jsonObject
        assertEquals(3, obj["count"]!!.jsonPrimitive.int)
        assertTrue(obj["next"]!!.jsonPrimitive.content.isNotEmpty())
        assertEquals(listOf(2), ids(synth("/recipe/?page=2&page_size=2")))
    }

    @Test
    fun mealPlanWindowIsCutFromRange() {
        val range = """[
            {"id":2,"from_date":"2026-11-24T18:00:00+01:00","to_date":"2026-11-24T18:00:00+01:00","meal_type":{"id":1}},
            {"id":6,"from_date":"2026-11-21T18:00:00+01:00","to_date":"2026-11-21T18:00:00+01:00","meal_type":{"id":1}},
            {"id":7,"from_date":"2026-11-30T12:00:00+01:00","to_date":"2026-11-30T12:00:00+01:00","meal_type":{"id":2}}
        ]"""

        assertEquals(
            listOf(2),
            ids(synth("/meal-plan/?page=1&page_size=100&from_date=2026-11-22&to_date=2026-11-29", range))
        )
        assertEquals(
            listOf(7),
            ids(synth("/meal-plan/?from_date=2026-11-20&to_date=2026-12-05&meal_type=2", range))
        )
        assertNull(synth("/meal-plan/?from_date=2026-11-20&to_date=2026-12-05", null))
    }

    @Test
    fun otherEndpointsAreNotSynthesized() {
        assertNull(synth("/recipe/17/"))
        assertNull(synth("/keyword/?page=1"))
    }

    @Test
    fun policy() {
        assertTrue(OfflineCachePolicy.isCacheable("/recipe/17/"))
        assertTrue(OfflineCachePolicy.isCacheable("recipe/?page=1&page_size=20"))
        assertTrue(OfflineCachePolicy.isCacheable("/meal-plan/?from_date=2026-11-27"))
        assertFalse(OfflineCachePolicy.isCacheable("/shopping-list-entry/?page=1"))
        assertFalse(OfflineCachePolicy.isCacheable("/food/?page=1"))
        assertFalse(OfflineCachePolicy.isCacheable("/recipe/17/?share=abc"))
        assertFalse(OfflineCachePolicy.isCacheable("@media/recipes/x.jpg"))

        assertEquals(OfflineCachePolicy.KIND_RECIPE, OfflineCachePolicy.kindOf("/recipe/17/"))
        assertNull(OfflineCachePolicy.kindOf("/recipe/?page=1"))
        assertNull(OfflineCachePolicy.kindOf("/recipe/17/related/"))
    }

    @Test
    fun queryDecoding() {
        val params = OfflineResponseSynthesizer.parseQuery("query=cr%C3%A8me+br%C3%BBl%C3%A9e&keywords=1&keywords=2")
        assertEquals(listOf("crème brûlée"), params["query"])
        assertEquals(listOf("1", "2"), params["keywords"])
    }
}
