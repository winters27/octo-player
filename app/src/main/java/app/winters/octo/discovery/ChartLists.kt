package app.winters.octo.discovery

import app.winters.octo.catalog.TrackEntity
import app.winters.octo.data.Session
import app.winters.octo.data.SessionRepository
import app.winters.octo.data.SessionState
import app.winters.octo.data.runsOcto
import app.winters.octo.subsonic.ChartChoices
import app.winters.octo.subsonic.OCTO_TOP_SONGS
import app.winters.octo.subsonic.OCTO_TOP_SONGS_CHARTS
import app.winters.octo.subsonic.OCTO_TOP_SONGS_COUNTRIES
import app.winters.octo.subsonic.Song
import app.winters.octo.subsonic.SubsonicClient
import app.winters.octo.subsonic.SubsonicException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

// How long a chart is kept before it is asked for again, and the list of
// charts a country has.
private const val CHART_KEPT_MS = 60 * 60 * 1000L
private const val CHOICES_KEPT_MS = 24 * 60 * 60 * 1000L
internal const val MAX_CHART_LISTS = 128
internal const val MAX_CHART_CHOICES = 64

// A chart as the app shows it: which chart, its name, who ranked it, the
// country it is for, and its songs.
data class ChartList(
    val chart: String,
    val name: String?,
    val source: String,
    val country: String?,
    val songs: List<RankedTrack>,
)

// What asking for a chart came to: its list, no charts on the server, or
// no answer (the server could not be reached, refused, or another is in
// use now). `refusal` is the server's own words when it refused for a
// reason the listener can act on.
sealed interface ChartAnswer {
    data class Got(val list: ChartList) : ChartAnswer
    data object None : ChartAnswer
    data class Failed(val refusal: String? = null) : ChartAnswer
}

// What asking for a country's charts came to: the charts, or the server's
// own words when it refused.
data class ChoicesAnswer(val choices: ChartChoices?, val refusal: String? = null)

// The Charts page's server side: which charts a country has (Popular right
// now, Best New Songs, Trending Songs, the genres) and each chart's songs,
// kept per server, country and chart. A country of null is the listener's
// own. Only a server that lists octoTopSongs version 2 has charts, and only
// one that lists version 3 shows other countries and saves the listener's
// own country and pins; one signed in to before it did is asked once, live.
@Singleton
class ChartLists internal constructor(
    private val signedIn: () -> Session?,
    private val resolve: suspend (List<Song>) -> List<TrackEntity?>,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    @Inject constructor(sessions: SessionRepository, discovery: Discovery) : this(
        { (sessions.state.value as? SessionState.SignedIn)?.session },
        { songs -> discovery.resolveInPlace(songs) },
    )

    private val reads = CountryReads()
    private val offered = ConcurrentHashMap<String, Boolean>()
    private val countriesOffered = ConcurrentHashMap<String, Boolean>()
    private val lists = object : LinkedHashMap<String, Pair<Long, ChartList>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, ChartList>>): Boolean = size > MAX_CHART_LISTS
    }
    private val choices = object : LinkedHashMap<String, Pair<Long, ChartChoices>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, ChartChoices>>): Boolean = size > MAX_CHART_CHOICES
    }

    internal fun listsCount(): Int = synchronized(lists) { lists.size }

    internal fun choicesCount(): Int = synchronized(choices) { choices.size }

    private fun putList(key: String, now: Long, value: ChartList) = synchronized(lists) {
        lists.entries.removeAll { (_, entry) -> now - entry.first >= CHART_KEPT_MS }
        lists[key] = now to value
    }

    private fun putChoices(key: String, now: Long, value: ChartChoices) = synchronized(choices) {
        choices.entries.removeAll { (_, entry) -> now - entry.first >= CHOICES_KEPT_MS }
        choices[key] = now to value
    }

    // Whether the server in use has charts.
    suspend fun offered(): Boolean {
        val session = session() ?: return false
        return offers(session)
    }

    // Whether the server in use shows other countries' charts and saves the
    // listener's own country and pins.
    suspend fun countriesOffered(): Boolean {
        val session = session() ?: return false
        return offersIfKnown(session, OCTO_TOP_SONGS_COUNTRIES, countriesOffered) ?: false
    }

    // The charts a country has, kept a day per server and country. `fresh`
    // asks the server again even so, for the listener's own choices, which
    // another device or the dashboard may have changed; the kept copy is the
    // answer when the server gives none.
    suspend fun choices(country: String? = null, fresh: Boolean = false): ChartChoices? = choicesAnswer(country, fresh).choices

    // The same, with the server's words when it refused.
    suspend fun choicesAnswer(country: String? = null, fresh: Boolean = false): ChoicesAnswer {
        val session = session() ?: return ChoicesAnswer(null)
        val key = choicesKey(session, country)
        val now = clock()
        val keptPair = synchronized(choices) { choices[key] }
        val kept = keptPair?.takeIf { (at, _) -> now - at < CHOICES_KEPT_MS }?.second
        if (kept != null && !fresh) return ChoicesAnswer(kept)
        if (!offers(session)) return ChoicesAnswer(null)
        val got = try {
            reads.read(country) { session.client.charts(country) }
        } catch (e: SubsonicException) {
            return ChoicesAnswer(kept, chartRefusal(e))
        }
        if (session()?.id != session.id) return ChoicesAnswer(null)
        if (country == null) ownAnswered(session, keptPair?.second, got)
        putChoices(key, now, got)
        return ChoicesAnswer(got)
    }

    private fun ownAnswered(session: Session, before: ChartChoices?, got: ChartChoices) {
        val now = got.country ?: return
        val own = "${serverKey(session)}||"
        synchronized(lists) {
            val changed = before?.country?.equals(now, ignoreCase = true) == false ||
                lists.any { (key, kept) -> key.startsWith(own) && kept.second.country?.equals(now, ignoreCase = true) == false }
            if (changed) lists.keys.removeAll { it.startsWith(own) }
        }
    }

    fun keptChoices(country: String? = null): ChartChoices? {
        val session = session() ?: return null
        return synchronized(choices) { choices[choicesKey(session, country)]?.second }
    }

    suspend fun chart(chart: String, country: String? = null): ChartList? = (answer(chart, country) as? ChartAnswer.Got)?.list

    suspend fun answer(chart: String, country: String? = null): ChartAnswer {
        val session = session() ?: return ChartAnswer.Failed()
        val key = "${serverKey(session)}|${country.orEmpty()}|$chart"
        val now = clock()
        synchronized(lists) { lists[key] }?.let { (at, kept) -> if (now - at < CHART_KEPT_MS) return ChartAnswer.Got(kept) }
        when (offersIfKnown(session)) {
            null -> return ChartAnswer.Failed()
            false -> return ChartAnswer.None
            true -> Unit
        }
        val list = try {
            reads.read(country) { session.client.topChart(chartSongs(chart), chart, country) }
        } catch (e: SubsonicException) {
            return ChartAnswer.Failed(chartRefusal(e))
        }
        if (session()?.id != session.id) return ChartAnswer.Failed()
        val entries = list.entry.filter { it.song != null }
        val songs = rankTracks(entries, resolve(entries.map { it.song!! }))
        val got = ChartList(chart, list.name, list.source, list.country, songs)
        val own = if (country == null) synchronized(choices) { choices[choicesKey(session, null)]?.second?.country } else null
        if (own == null || got.country == null || got.country.equals(own, ignoreCase = true)) putList(key, now, got)
        return ChartAnswer.Got(got)
    }

    // Saves the listener's own chart country (CHART_COUNTRY_AUTO follows the
    // server's) and answers their charts; a failure when it was not saved.
    suspend fun saveCountry(code: String): Result<ChartChoices> = saved { client -> client.setChartCountry(code) }

    // Pins a country or unpins it, and answers the listener's charts; a
    // failure when it was not saved.
    suspend fun pin(code: String, pinned: Boolean): Result<ChartChoices> = saved { client -> client.pinChartCountry(code, pinned) }

    // A save changes the listener's own lists, so every chart and list of
    // charts kept for the server is let go, and the answer is kept as the
    // listener's own.
    private suspend fun saved(call: suspend (SubsonicClient) -> ChartChoices): Result<ChartChoices> {
        val session = session() ?: return Result.failure(IllegalStateException("Not signed in"))
        val got = try {
            call(session.client)
        } catch (e: SubsonicException) {
            return Result.failure(e)
        }
        if (session()?.id != session.id) return Result.failure(IllegalStateException("Another server is in use"))
        val server = "${serverKey(session)}|"
        synchronized(lists) { lists.keys.removeAll { it.startsWith(server) } }
        synchronized(choices) { choices.keys.removeAll { it.startsWith(server) } }
        putChoices(choicesKey(session, null), clock(), got)
        return Result.success(got)
    }

    private suspend fun offers(session: Session): Boolean = offersIfKnown(session) ?: false

    // Whether the server lists octoTopSongs at `version`, kept in `known`
    // once asked; null when it could not say.
    private suspend fun offersIfKnown(
        session: Session,
        version: Int = OCTO_TOP_SONGS_CHARTS,
        known: ConcurrentHashMap<String, Boolean> = offered,
    ): Boolean? {
        if ("$OCTO_TOP_SONGS:$version" in session.extensions) return true
        if (!session.runsOcto) return false
        known[session.sourceId]?.let { return it }
        val yes = session.client.supportsIfKnown(OCTO_TOP_SONGS, version) ?: return null
        known[session.sourceId] = yes
        return yes
    }

    private fun serverKey(session: Session): String = session.id.ifEmpty { session.sourceId }

    private fun choicesKey(session: Session, country: String?): String = "${serverKey(session)}|${country.orEmpty()}"

    private fun session(): Session? = signedIn()
}
