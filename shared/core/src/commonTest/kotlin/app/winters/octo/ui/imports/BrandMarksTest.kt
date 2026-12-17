package app.winters.octo.ui.imports

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Every service's mark, full colour and no chip: the same layers as fixtures/brand-marks.json,
// which tools/brand-marks/svc_to_fixture.py made from the Octo server's svc-*.svg files pinned
// below. A changed server mark fails here until the fixture and BRAND_MARKS are made again.
class BrandMarksTest {
    private val serverPins = mapOf(
        "svc-amazon-music.svg" to "d2a3b12df1af1e18a18e7d8eb3a566be84a874258e39a1649069f885d71f2d32",
        "svc-apple-music.svg" to "60f1184e0e4e6f6cef5b7dc4cbecc797b89186b169489f4f148b832cf033af8f",
        "svc-deezer.svg" to "ee6c00bf17ccd2e6a51b551fcb73faaf9dc7c576fab2cdc1c1b670dd97986d48",
        "svc-pandora.svg" to "1c828834208909590e78e2ac415317c790aa296be5678af325c34ebd7559f229",
        "svc-qobuz.svg" to "044d031d7560d6d7d3df0ca761e8ccf850a81125bb1a0663ea4db07dacb32d46",
        "svc-soundcloud.svg" to "384b26a0ab15f1f2a211d7aea24749c4220ba61d8f740ea8ee8931acec6c7de2",
        "svc-spotify.svg" to "3e728940966136b93f0ff66ed00c35f76c5c61a2e7902725c67ee1ff68a473f3",
        "svc-tidal.svg" to "3c1b8ecb9e1f8831b106773a16d1d0627dd12ed4775c020fc739cb14f56ddf4b",
        "svc-yandex-music.svg" to "9560281fdfab7b1b68d8f6f2dc009f3e9d8bb6a3b510fb798f519beca86d6e32",
        "svc-youtube-music.svg" to "fd3b000cd4887ab6f59c2d96c69f10878605be991b31c2a74665019e89b65617",
        "svc-youtube.svg" to "65da9328d9f514fcf3dffe89cc520e7a34a07abefd613b206260ab87882bb7f6",
    )

    private val fixture by lazy { Json.parseToJsonElement(repoFile("fixtures/brand-marks.json").readText()).jsonObject }

    @Test
    fun theFixtureWasMadeFromThePinnedServerMarks() {
        assertEquals(48, fixture.getValue("viewBox").jsonPrimitive.content.toInt())
        assertEquals(serverPins, fixture.getValue("sha256").jsonObject.mapValues { it.value.jsonPrimitive.content })
    }

    @Test
    fun everyServiceHasItsMark_YandexMusicToo() {
        assertEquals(IMPORT_SERVICE_IDS.toSet(), BRAND_MARKS.keys)
        assertEquals(BRAND_MARKS.keys, fixture.getValue("marks").jsonObject.keys)
        assertEquals(MarkFill.Brand("#FFBC0D"), brandMark("yandex-music")!!.layers.single().fill)
    }

    @Test
    fun theMarksAreTheFixturesLayers() {
        for ((id, layers) in fixture.getValue("marks").jsonObject) {
            val expected = layers.jsonArray.map { layer ->
                val fill = layer.jsonObject.getValue("fill").jsonPrimitive.content
                MarkLayer(
                    when (fill) {
                        "ink" -> MarkFill.Ink
                        "white" -> MarkFill.White
                        else -> MarkFill.Brand(fill)
                    },
                    layer.jsonObject.getValue("d").jsonPrimitive.content,
                )
            }
            assertEquals(id, expected, BRAND_MARKS.getValue(id).layers)
        }
    }

    @Test
    fun fillsAreBrandWhiteOverColourOrInk_AndPathsAreAbsolute() {
        for (mark in BRAND_MARKS.values) {
            mark.layers.forEachIndexed { index, layer ->
                when (val fill = layer.fill) {
                    is MarkFill.Brand -> assertTrue(mark.id, Regex("^#[0-9A-F]{6}$").matches(fill.hex))
                    MarkFill.White -> assertTrue(mark.id, mark.layers.take(index).any { it.fill is MarkFill.Brand })
                    MarkFill.Ink -> Unit
                }
                assertTrue(mark.id, layer.d.startsWith("M "))
                assertTrue(mark.id, layer.d.split(' ').all { it in setOf("M", "L", "C", "Z") || it.toDoubleOrNull() != null })
            }
        }
        assertEquals(listOf(MarkFill.Ink), brandMark("tidal")!!.layers.map { it.fill })
        assertEquals(listOf(MarkFill.Ink), brandMark("qobuz")!!.layers.map { it.fill })
    }
}
