package app.winters.octo.ui.imports

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.winters.octo.design.AccentButton
import app.winters.octo.design.ButtonSize
import app.winters.octo.design.GlassInput
import app.winters.octo.design.GlassSheet
import app.winters.octo.design.GlazeButton
import app.winters.octo.design.OctoColors
import app.winters.octo.design.OctoIcons
import app.winters.octo.design.OctoType
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.subsonic.IMPORT_FILE_MAX_BYTES
import app.winters.octo.subsonic.ImportServiceLink
import app.winters.octo.subsonic.ImportServices
import app.winters.octo.ui.common.BrandMarkImage
import app.winters.octo.ui.common.MARK_SIDE
import app.winters.octo.ui.common.octoIcon
import app.winters.octo.ui.settings.rows.SettingsGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

// Bring your music on the phone: a tile for each service with its own mark, which opens the
// heads-up sheet with the steps on TuneMyMusic before anything leaves the app, then the wait for
// the file it saves to Downloads, which comes back by the picker opened at Downloads, a share to
// Octo, or a pasted list. Under a heads-up sheet the step it came from stays drawn.

private const val ROW_SIDE = 16

internal fun LazyListScope.getMyMusic(
    vm: ImportModel,
    services: ImportServices,
    result: ResultCard?,
    approval: String?,
    pickFile: () -> Unit,
    paste: () -> Unit,
    actions: ListActions? = null,
) {
    val step = vm.step
    val under = (step as? ImportStep.HeadsUp)?.from ?: step
    val grid: LazyListScope.() -> Unit = {
        item(key = "get:grid") {
            val choosing = under == ImportStep.Choose
            SettingsGroup(Modifier.padding(vertical = 8.dp), title = if (choosing) WHERE_TITLE else OctoStrings.t("imports.page.pick_another")) {
                Column(Modifier.padding(ROW_SIDE.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (choosing) Text(WHERE_LINE, style = OctoType.caption, color = OctoColors.TextMuted)
                    ServiceGrid(services.services, chosen = step.service?.id, enabled = step !is ImportStep.Sending, onPick = vm::choose)
                }
            }
        }
    }
    when (under) {
        ImportStep.Choose -> {
            grid()
            item(key = "get:file") {
                SettingsGroup(Modifier.padding(vertical = 8.dp), title = OctoStrings.t("imports.page.have_file")) {
                    StepRow(USE_A_FILE, OctoStrings.t("imports.page.file_kinds")) {
                        GlazeButton(OctoStrings.t("imports.page.choose"), pickFile, size = ButtonSize.Small, wrap = true)
                    }
                    StepRow(PASTE_A_LIST, PASTE_LINE) {
                        GlazeButton(OctoStrings.t("imports.page.paste"), paste, size = ButtonSize.Small, wrap = true)
                    }
                }
            }
        }
        is ImportStep.Waiting -> {
            item(key = "get:waiting") {
                val service = under.service
                StepCard(waitingTitle(service), service?.let(::waitingLine) ?: WAITING_ANY_LINE) {
                    AccentButton(USE_DOWNLOADED_FILE, pickFile, Modifier.fillMaxWidth(), size = ButtonSize.Medium, wrap = true)
                    GlazeButton(PASTE_A_LIST, paste, Modifier.fillMaxWidth(), size = ButtonSize.Medium, wrap = true)
                    if (service != null) {
                        GlazeButton(SHOW_THE_STEPS, vm::showSteps, Modifier.fillMaxWidth().testTag(SHOW_STEPS_TAG), size = ButtonSize.Small, wrap = true)
                        GlazeButton(OPEN_TUNEMYMUSIC_AGAIN, { vm.openExport(service) }, Modifier.fillMaxWidth(), size = ButtonSize.Small, wrap = true)
                    }
                }
            }
            grid()
        }
        is ImportStep.Sending -> {
            item(key = "get:sending") {
                StepCard(OctoStrings.t("imports.page.sending", "list" to under.name), OctoStrings.t("imports.page.sending_line")) {
                    GlazeButton(OctoStrings.t("imports.page.sending_button"), {}, Modifier.fillMaxWidth(), size = ButtonSize.Medium, enabled = false, loading = true)
                }
            }
            grid()
        }
        is ImportStep.Sent -> {
            item(key = "get:sent") {
                val playable = vm.overview?.lists.orEmpty()
                    .filter { it.id in under.listIds && it.playableId != null }
                    .maxByOrNull { it.total }
                StepCard(result?.title ?: under.message, result?.line, approval) {
                    if (playable != null && actions != null) {
                        AccentButton(ROW_PLAY, { actions.play(playable, null, null) }, Modifier.fillMaxWidth(), size = ButtonSize.Medium, wrap = true)
                        GlazeButton(OPEN_THE_LIST, { actions.openList(playable) }, Modifier.fillMaxWidth(), size = ButtonSize.Small, wrap = true)
                        GlazeButton(BRING_MORE, vm::backToServices, Modifier.fillMaxWidth(), size = ButtonSize.Small, wrap = true)
                    } else {
                        AccentButton(BRING_MORE, vm::backToServices, Modifier.fillMaxWidth(), size = ButtonSize.Medium, wrap = true)
                    }
                }
            }
            grid()
        }
        is ImportStep.HeadsUp -> grid()
    }
}

@Composable
internal fun StepCard(title: String, line: String?, note: String? = null, buttons: @Composable () -> Unit) {
    SettingsGroup(Modifier.padding(vertical = 8.dp)) {
        Column(Modifier.padding(ROW_SIDE.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = OctoType.body, color = OctoColors.TextPrimary)
            line?.let { Text(it, style = OctoType.bodySmall, color = OctoColors.TextSecondary) }
            note?.let { Text(it, style = OctoType.bodySmall, color = OctoColors.TextSecondary) }
            Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { buttons() }
        }
    }
}

@Composable
private fun StepRow(title: String, line: String, control: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = ROW_SIDE.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = OctoType.body, color = OctoColors.TextPrimary)
            Text(line, style = OctoType.caption, color = OctoColors.TextMuted)
        }
        control()
    }
}

private val TileShape = RoundedCornerShape(14.dp)
private const val TILE_RING = "tile_ring"

const val SHOW_STEPS_TAG = "import-show-steps"

fun serviceTileTag(id: String): String = "import-tile-$id"

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ServiceGrid(services: List<ImportServiceLink>, chosen: String?, enabled: Boolean, onPick: (ImportServiceLink) -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), maxItemsInEachRow = 2) {
        services.forEach { service ->
            ServiceTile(service, service.id == chosen, enabled, Modifier.weight(1f)) { onPick(service) }
        }
        if (services.size % 2 == 1) Box(Modifier.weight(1f))
    }
}

@Composable
private fun ServiceTile(service: ImportServiceLink, chosen: Boolean, enabled: Boolean, modifier: Modifier, onPick: () -> Unit) {
    val ring by animateColorAsState(if (chosen) OctoColors.Accent else OctoColors.TextMuted.copy(alpha = 0.25f), label = TILE_RING)
    val mark = brandMark(service.id)
    Box(
        modifier
            .heightIn(min = 56.dp)
            .clip(TileShape)
            .background(OctoColors.Accent.copy(alpha = 0.06f), TileShape)
            .border(if (chosen) 1.5.dp else 1.dp, ring, TileShape)
            .alpha(if (enabled) 1f else 0.5f)
            .selectable(selected = chosen, enabled = enabled, role = Role.RadioButton, onClick = onPick)
            .semantics { contentDescription = service.name }
            .testTag(serviceTileTag(service.id)),
    ) {
        Row(
            Modifier.align(Alignment.CenterStart).padding(start = 14.dp, end = 22.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (mark != null) BrandMarkImage(mark) else Box(Modifier.size(MARK_SIDE))
            BasicText(
                service.name,
                style = OctoType.body.copy(color = OctoColors.TextPrimary, fontSize = 15.sp),
                maxLines = 2,
                autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = 15.sp),
            )
        }
        if (chosen) {
            Icon(octoIcon(OctoIcons.Check), contentDescription = null, tint = OctoColors.Accent, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).size(14.dp))
        }
    }
}

@Composable
internal fun PasteSheet(visible: Boolean, onDismiss: () -> Unit, onSend: (String, String) -> Unit) {
    GlassSheet(visible = visible, onDismiss = onDismiss, scrolls = false) {
        var text by rememberSaveable { mutableStateOf("") }
        var name by rememberSaveable { mutableStateOf("") }
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 16.dp).imePadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(PASTE_A_LIST, style = OctoType.headline, color = OctoColors.TextPrimary)
            Text(PASTE_LINE, style = OctoType.bodySmall, color = OctoColors.TextSecondary)
            GlassInput(name, { name = it }, placeholder = OctoStrings.t("imports.page.paste_name", "list" to PASTED_LIST_NAME))
            PasteBox(text, { text = it }, Modifier.weight(1f, fill = false).heightIn(min = 140.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlazeButton(OctoStrings.t("action.cancel"), onDismiss, Modifier.weight(1f), size = ButtonSize.Medium, wrap = true)
                AccentButton(ADD_THE_LIST, {
                    onSend(text, name.trim())
                    text = ""
                    name = ""
                }, Modifier.weight(1f), enabled = text.isNotBlank(), size = ButtonSize.Medium, wrap = true)
            }
        }
    }
}

@Composable
private fun PasteBox(text: String, change: (String) -> Unit, modifier: Modifier) {
    val shape = RoundedCornerShape(16.dp)
    Box(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(OctoColors.Accent.copy(alpha = 0.10f))
            .border(1.dp, OctoColors.Accent.copy(alpha = 0.10f), shape)
            .padding(14.dp),
    ) {
        if (text.isEmpty()) Text(OctoStrings.t("imports.page.paste_example"), style = OctoType.body, color = OctoColors.TextMuted)
        BasicTextField(
            text,
            change,
            textStyle = OctoType.body.copy(color = OctoColors.TextPrimary),
            cursorBrush = SolidColor(OctoColors.Accent),
            modifier = Modifier.fillMaxSize().semantics { contentDescription = PASTE_A_LIST },
        )
    }
}

internal class OpenInDownloads : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input)
            .putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri(DOWNLOADS_AUTHORITY, DOWNLOADS_ROOT))
}

private const val DOWNLOADS_AUTHORITY = "com.android.providers.downloads.documents"
private const val DOWNLOADS_ROOT = "downloads"

internal suspend fun sendPickedFile(context: Context, vm: ImportModel, uri: Uri, type: String?) {
    val read = withContext(Dispatchers.IO) {
        try {
            val resolver = context.contentResolver
            val shown = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
            }
            val name = importFileName(shown, type ?: resolver.getType(uri))
            val bytes = resolver.openInputStream(uri)?.use { readAtMost(it, IMPORT_FILE_MAX_BYTES) }
            Read.File(name, bytes)
        } catch (e: IOException) {
            Read.Failed
        } catch (e: SecurityException) {
            Read.Failed
        }
    }
    when (read) {
        Read.Failed -> vm.fileUnreadable()
        is Read.File -> if (read.bytes == null) vm.tell { FILE_TOO_BIG } else vm.sendFile(read.name, read.bytes)
    }
}

private sealed interface Read {
    class File(val name: String, val bytes: ByteArray?) : Read

    data object Failed : Read
}

internal fun readAtMost(input: InputStream, limit: Long): ByteArray? {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val count = input.read(buffer)
        if (count < 0) return out.toByteArray()
        total += count
        if (total > limit) return null
        out.write(buffer, 0, count)
    }
}
