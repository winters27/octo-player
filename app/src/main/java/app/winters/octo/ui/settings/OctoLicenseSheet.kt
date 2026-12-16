package app.winters.octo.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.winters.octo.design.AccentButton
import app.winters.octo.design.ButtonSize
import app.winters.octo.design.GlassSheet
import app.winters.octo.design.GlazeButton
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoType
import app.winters.octo.design.raisedPanel
import app.winters.octo.i18n.LocalOctoStrings
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.legal.LegalText
import app.winters.octo.ui.common.softScrollEdges
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal const val OCTO_LICENSE_ASSET = "octo_license.txt"
internal const val OCTO_TRADEMARK_ASSET = "octo_trademark.txt"

private val LicensePanelShape = RoundedCornerShape(20.dp)
private val LicenseFade = 28.dp

/** Octo's license and its trademark notice, as the sheet shows them. */
internal class OctoLegal(val license: String, val trademark: String)

@Volatile
private var cachedOctoLegal: OctoLegal? = null

// Octo Player's full license with its trademark notice under it, scrollable
// and selectable inside a glass sheet matching BugDetailsSheet, with Copy and
// Done pinned below. Until the text is read a quiet line says it is loading.
@Composable
fun OctoLicenseSheet(visible: Boolean, onDismiss: () -> Unit) {
    GlassSheet(visible = visible, onDismiss = onDismiss, scrolls = false) {
        val context = LocalContext.current
        val strings = LocalOctoStrings.current
        val legal by produceState(initialValue = cachedOctoLegal, context) {
            if (value == null) {
                val loaded = withContext(Dispatchers.IO) { readOctoLegal(context.applicationContext) }
                cachedOctoLegal = loaded
                value = loaded
            }
        }
        val title = strings["about.octo_license"]
        val trademarkHeading = strings["about.trademarks"]
        val face = legalFace(LocalDensity.current.fontScale)
        val scroll = rememberScrollState()
        var copied by remember { mutableStateOf(false) }
        LaunchedEffect(copied) {
            if (copied) {
                delay(1800L)
                copied = false
            }
        }
        Column(
            Modifier.padding(horizontal = 20.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                title,
                style = OctoType.headline,
                color = OctoColors.TextPrimary,
                modifier = Modifier.semantics { heading() },
            )
            Box(Modifier.weight(1f, fill = false)) {
                SelectionContainer {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .raisedPanel(LicensePanelShape)
                            .softScrollEdges(scroll, fade = LicenseFade)
                            .verticalScroll(scroll)
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                    ) {
                        val shown = legal
                        if (shown == null) {
                            Text(strings["common.loading"], style = OctoType.caption, color = OctoColors.TextMuted)
                        } else {
                            Text(LegalText.readable(shown.license), style = face, color = OctoColors.TextSecondary)
                            Text(
                                trademarkHeading,
                                style = OctoType.label,
                                color = OctoColors.TextPrimary,
                                modifier = Modifier.padding(top = 20.dp, bottom = 8.dp).semantics { heading() },
                            )
                            Text(LegalText.readable(shown.trademark), style = face, color = OctoColors.TextSecondary)
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlazeButton(
                    if (copied) strings["action.copied"] else strings["action.copy"],
                    {
                        val shown = legal ?: return@GlazeButton
                        val ok = runCatching {
                            val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return@runCatching false
                            val text = LegalText.copyText(shown.license, trademarkHeading, shown.trademark)
                            clipboard.setPrimaryClip(ClipData.newPlainText(title, text))
                            true
                        }.getOrDefault(false)
                        if (ok) copied = true
                    },
                    Modifier.weight(1f),
                    enabled = legal != null,
                    size = ButtonSize.Medium,
                )
                AccentButton(strings["action.done"], onDismiss, Modifier.weight(1f), size = ButtonSize.Medium)
            }
        }
    }
}

/** The license's face: monospace at ordinary text sizes, the body face once text is set more than 30% larger. */
internal fun legalFace(fontScale: Float): TextStyle =
    if (LegalText.monospaced(fontScale)) OctoType.caption.copy(fontFamily = FontFamily.Monospace) else OctoType.caption

internal fun readOctoLegal(context: Context): OctoLegal = OctoLegal(
    license = readLegalAsset(context, OCTO_LICENSE_ASSET)
        ?: OctoStrings.t("about.license_fallback", "url" to LegalText.POLYFORM_URL),
    trademark = readLegalAsset(context, OCTO_TRADEMARK_ASSET)?.let(LegalText::trademark)
        ?: OctoStrings.t("about.trademark_fallback"),
)

private fun readLegalAsset(context: Context, name: String): String? = try {
    LegalText.lines(context.assets.open(name).bufferedReader().use { it.readText() }).takeIf(String::isNotBlank)
} catch (e: IOException) {
    Log.w("Octo", "license: could not read $name: ${e.javaClass.simpleName}")
    null
}
