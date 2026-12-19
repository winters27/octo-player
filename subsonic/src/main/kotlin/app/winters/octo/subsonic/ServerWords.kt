// Words an Octo server wrote for a person to read, with the language it wrote them in: the
// answer's Content-Language, compared on its primary subtag, and English when the answer names
// none (an older server). A word field is typed ServerWords and marked @Contextual; it gets its
// answer's language as the answer is read, in one place per client (SubsonicClient's decode,
// FamilyWeb's call). Read any other way it counts as English. An app shows the words only when
// they are in the language it shows, and its own words for the same outcome otherwise.
package app.winters.octo.subsonic

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule
import okhttp3.Response

@Serializable(with = ServerWordsSerializer::class)
data class ServerWords(val text: String, val language: String = ENGLISH) {
    val isBlank: Boolean get() = text.isBlank()

    fun speaks(code: String): Boolean = primaryLanguage(language) == primaryLanguage(code)

    companion object {
        const val ENGLISH = "en"
        val NONE = ServerWords("")
    }
}

fun primaryLanguage(tag: String?): String =
    tag?.substringBefore(',')?.trim()?.substringBefore('-')?.substringBefore('_')?.lowercase()?.takeIf(String::isNotEmpty)
        ?: ServerWords.ENGLISH

fun Response.wordsLanguage(): String = primaryLanguage(header("Content-Language"))

class ServerWordsIn(private val language: String) : KSerializer<ServerWords> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("app.winters.octo.subsonic.ServerWords", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: ServerWords) = encoder.encodeString(value.text)

    override fun deserialize(decoder: Decoder): ServerWords = ServerWords(decoder.decodeString(), language)
}

object ServerWordsSerializer : KSerializer<ServerWords> by ServerWordsIn(ServerWords.ENGLISH)

fun Json.readingWordsIn(language: String): Json =
    Json(this) { serializersModule = SerializersModule { contextual(ServerWords::class, ServerWordsIn(language)) } }
