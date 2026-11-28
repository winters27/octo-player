package app.winters.octo.diagnostics

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class BugDetailsWordsTest {
    private val words: JsonObject = Json.parseToJsonElement(BugDetailsFiles.text("words.json")).jsonObject

    private val constants = mapOf(
        "group" to BugDetailsWords.GROUP,
        "rowTitle" to BugDetailsWords.ROW_TITLE,
        "rowHelper" to BugDetailsWords.ROW_HELPER,
        "searchId" to BugDetailsWords.SEARCH_ID,
        "searchHelper" to BugDetailsWords.SEARCH_HELPER,
        "heading" to BugDetailsWords.HEADING,
        "paragraphOne" to BugDetailsWords.PARAGRAPH_ONE,
        "paragraphTwo" to BugDetailsWords.PARAGRAPH_TWO,
        "notReady" to BugDetailsWords.NOT_READY,
        "cannotWrite" to BugDetailsWords.CANNOT_WRITE,
        "showEverything" to BugDetailsWords.SHOW_EVERYTHING,
        "share" to BugDetailsWords.SHARE,
        "cancel" to BugDetailsWords.CANCEL,
        "shareTitle" to BugDetailsWords.SHARE_TITLE,
        "fileName" to BugDetailsWords.FILE_NAME,
    )

    // The pin: the hash of the file after the BOM strip and CRLF to LF is the
    // first word of words.json.sha256, so a word changes only on purpose.
    @Test
    fun theWordsFileIsThePinnedOne() {
        val hash = MessageDigest.getInstance("SHA-256").digest(BugDetailsFiles.text("words.json").encodeToByteArray())
            .joinToString("") { "%02x".format(it) }
        val pinned = BugDetailsFiles.text("words.json.sha256").trim().split(Regex("\\s+")).first().lowercase()
        assertEquals(pinned, hash)
    }

    // Every key of the file has its constant and every constant says its key.
    @Test
    fun everyConstantSaysItsKey() {
        assertEquals(constants.keys + setOf("keywords", "device"), words.keys)
        for ((key, constant) in constants) assertEquals(key, words.getValue(key).jsonPrimitive.content, constant)
        assertEquals(words.getValue("keywords").jsonArray.map { it.jsonPrimitive.content }, BugDetailsWords.KEYWORDS)
        val device = words.getValue("device").jsonObject
        assertEquals(device.getValue("android").jsonPrimitive.content, BugDetailsWords.DEVICE_ANDROID)
        assertEquals(device.getValue("iphone").jsonPrimitive.content, BugDetailsWords.DEVICE_IPHONE)
    }

    @Test
    fun theFirstParagraphNamesTheDeviceOnce() {
        assertEquals(1, BugDetailsWords.PARAGRAPH_ONE.split("<device>").size - 1)
        assertEquals(
            "These details help find what went wrong. They hold Octo's version, this phone's model and system version, " +
                "memory use, how Octo started and stopped lately, and the settings below.",
            BugDetailsWords.paragraphOne(BugDetailsWords.DEVICE_ANDROID),
        )
    }

    // Red when a word has a dash or a British spelling.
    @Test
    fun theWordsHaveNoDashesAndAreInUsSpelling() {
        val all = words.values.flatMap { value ->
            when (value) {
                is JsonArray -> value.map { it.jsonPrimitive.content }
                is JsonObject -> value.values.map { it.jsonPrimitive.content }
                is JsonPrimitive -> listOf(value.content)
            }
        }
        assertTrue(all.size >= 27)
        val emDash = Char(0x2014)
        val enDash = Char(0x2013)
        for (word in all) {
            assertFalse(word, word.contains(emDash) || word.contains(enDash) || word.contains(" - "))
            assertFalse(word, Regex("colour|favour|behaviour|catalogue|organis|recognis|licence", RegexOption.IGNORE_CASE).containsMatchIn(word))
        }
    }
}
