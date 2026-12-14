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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.winters.octo.design.AccentButton
import app.winters.octo.design.ButtonSize
import app.winters.octo.design.GlassSheet
import app.winters.octo.design.GlazeButton
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoType
import app.winters.octo.design.raisedPanel
import app.winters.octo.ui.common.softScrollEdges
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal const val OCTO_LICENSE_ASSET = "octo_license.txt"
internal const val OCTO_LICENSE_TITLE = "Octo license"
internal const val OCTO_LICENSE_HELPER =
    "PolyForm Noncommercial 1.0.0. Free to use and share, not for commercial resale. \"Octo\" and the octopus logo are trademarks of Brandon Winters."

private val LicensePanelShape = RoundedCornerShape(20.dp)
private val LicenseFade = 28.dp

@Volatile
private var cachedOctoLicense: String? = null

// Octo Player's full license text, scrollable and selectable inside a glass
// sheet matching BugDetailsSheet, with Copy and Done actions pinned below.
@Composable
fun OctoLicenseSheet(visible: Boolean, onDismiss: () -> Unit) {
    GlassSheet(visible = visible, onDismiss = onDismiss, scrolls = false) {
        val context = LocalContext.current
        val text by produceState(initialValue = cachedOctoLicense, context) {
            if (value == null) {
                val loaded = withContext(Dispatchers.IO) { readOctoLicense(context.applicationContext) }
                cachedOctoLicense = loaded
                value = loaded
            }
        }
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
                OCTO_LICENSE_TITLE,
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
                        Text(
                            text.orEmpty(),
                            style = OctoType.caption.copy(fontFamily = FontFamily.Monospace),
                            color = OctoColors.TextSecondary,
                        )
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlazeButton(
                    if (copied) "Copied" else "Copy",
                    {
                        val licenseText = text ?: return@GlazeButton
                        val ok = runCatching {
                            val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return@runCatching false
                            clipboard.setPrimaryClip(ClipData.newPlainText(OCTO_LICENSE_TITLE, licenseText))
                            true
                        }.getOrDefault(false)
                        if (ok) copied = true
                    },
                    Modifier.weight(1f),
                    enabled = text != null,
                    size = ButtonSize.Medium,
                )
                AccentButton("Done", onDismiss, Modifier.weight(1f), size = ButtonSize.Medium)
            }
        }
    }
}

internal fun readOctoLicense(context: Context): String = try {
    context.assets.open(OCTO_LICENSE_ASSET).bufferedReader().use { it.readText() }
        .replace("\r\n", "\n")
        .replace("\r", "\n")
} catch (e: IOException) {
    Log.w("Octo", "license: could not read the license text: ${e.javaClass.simpleName}")
    "Octo Player is licensed under PolyForm Noncommercial License 1.0.0: https://polyformproject.org/licenses/noncommercial/1.0.0"
}
