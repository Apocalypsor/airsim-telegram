package moe.dov.telesim.phonecontrol

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.dov.telesim.R

private class Part(val id: String, val type: String, val text: String)

/** The texts of a multimedia message, and its attachments to open in another app. */
@Composable
internal fun MmsPage(id: String) {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val overlays = LocalOverlays.current
    val scope = rememberCoroutineScope()
    val parts = provided(Uri.parse("content://mms"), id) { parts(it, id) }
    Screen("彩信", onBack = navigator::back) {
        val rows = parts?.getOrNull() ?: return@Screen failure(parts)
        items(rows, key = { it.id }) { part ->
            if (part.type.startsWith("text/"))
                SelectionContainer {
                    Text(
                        part.text,
                        Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            else {
                val (icon, label) =
                    when (part.type.substringBefore('/')) {
                        "image" -> R.drawable.ic_image to "打开图片"
                        "audio" -> R.drawable.ic_music_note to "打开音频"
                        "video" -> R.drawable.ic_videocam to "打开视频"
                        else -> R.drawable.ic_attach_file to "打开附件"
                    }
                PlainButton(
                    label,
                    {
                        scope.launch {
                            try {
                                val file = withContext(Dispatchers.IO) { copy(context, part) }
                                val view =
                                    Intent(Intent.ACTION_VIEW)
                                        .setDataAndType(file, part.type)
                                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                view.clipData = ClipData.newRawUri("彩信附件", file)
                                context.startActivity(Intent.createChooser(view, label))
                            } catch (_: IOException) {
                                overlays.notify("附件打不开，或者超过 1 MB")
                            }
                        }
                    },
                    Modifier.padding(vertical = 6.dp).fillMaxWidth(),
                    Tone.TONAL,
                    icon = icon,
                )
            }
        }
    }
}

private fun parts(context: Context, id: String): List<Part> {
    require(id.matches(Regex("mms-[0-9]+")))
    val source = Uri.parse("content://mms/${id.removePrefix("mms-")}/part")
    return buildList {
        context.contentResolver.query(source, arrayOf("_id", "ct", "text"), null, null, null)?.use {
            while (it.moveToNext()) {
                val type = it.getString(1) ?: continue
                // Only describes how the other parts are laid out.
                if (type != "application/smil")
                    add(Part(it.getString(0), type, it.getString(2).orEmpty()))
            }
        }
    }
}

/** Another app may read this one copy, not the message store. */
private fun copy(context: Context, part: Part): Uri {
    val source = Uri.parse("content://mms/part/${part.id}")
    val data = LocalMMS.bytes(context.contentResolver.openInputStream(source))
    val name = "${UUID.randomUUID()}.bin"
    MMSFileProvider.file(context, name).writeBytes(data)
    return MMSFileProvider.uri(context, name)
}
