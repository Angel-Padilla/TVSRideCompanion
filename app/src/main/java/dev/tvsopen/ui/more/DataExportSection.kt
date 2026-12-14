package dev.tvsopen.ui.more

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import dev.tvsopen.R
import dev.tvsopen.data.DataExport
import dev.tvsopen.log.Log
import dev.tvsopen.ui.SectionLabel
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "MoreExport"

/** "Your data": export rides and settings as a JSON file. */
internal fun LazyListScope.dataExportSection() {
    item { SectionLabel(stringResource(R.string.more_section_your_data)) }
    item { DataExportCard() }
}

@Composable
internal fun DataExportCard(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val subject = stringResource(R.string.more_export_subject)
    val chooserTitle = stringResource(R.string.more_export_chooser)
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(R.string.more_export_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = {
                scope.launch {
                    // Disk write off the main thread; the share sheet after.
                    val file = withContext(Dispatchers.IO) {
                        runCatching { DataExport.writeFile(ctx) }
                            .onFailure { Log.w(TAG, "data export write failed", it) }
                            .getOrNull()
                    } ?: return@launch
                    ctx.startActivity(shareIntent(ctx, file, subject, chooserTitle))
                }
            }) {
                Text(stringResource(R.string.more_export_button))
            }
        }
    }
}

/**
 * Chooser for sending [file] as an attachment.
 *
 * The document travels as a content URI, not as `EXTRA_TEXT`: an extra rides
 * in the Binder transaction that starts the chooser, and a large export used
 * to exceed its ~1 MB limit. The receiver gets a read grant for this one URI
 * only. The URI is also set as ClipData, which is what carries the grant
 * through the chooser to the app the rider picks.
 */
private fun shareIntent(ctx: Context, file: File, subject: String, chooserTitle: String): Intent {
    val uri = FileProvider.getUriForFile(
        ctx,
        DataExport.fileProviderAuthority(ctx.packageName),
        file,
    )
    val send = Intent(Intent.ACTION_SEND).apply {
        type = DataExport.MIME_TYPE
        putExtra(Intent.EXTRA_SUBJECT, subject)
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(file.name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    return Intent.createChooser(send, chooserTitle)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}
