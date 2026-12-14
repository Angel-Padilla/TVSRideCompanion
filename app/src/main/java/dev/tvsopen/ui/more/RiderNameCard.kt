package dev.tvsopen.ui.more

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.tvsopen.R

/** Longest greeting the cluster takes; the same cap the service enforces. */
private const val MAX_RIDER_NAME = 17

/**
 * Rider-name editor.
 *
 * The draft is `rememberSaveable`, not `remember`: this card is a LazyColumn
 * item, and scrolling it off screen disposes the item, which used to drop
 * unsaved typing. The lazy list saves item state across that disposal, and
 * the same mechanism carries the draft across activity recreation. Keyed on
 * [name] so a save (or a change from elsewhere) still resets the draft.
 */
@Composable
internal fun RiderNameCard(
    name: String?,
    onNameChange: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    var editing by rememberSaveable(name) { mutableStateOf(name.orEmpty()) }
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.more_rider_title), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.more_rider_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = editing,
                onValueChange = { if (it.length <= MAX_RIDER_NAME) editing = it },
                label = { Text(stringResource(R.string.more_rider_label)) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
                supportingText = {
                    Text(stringResource(R.string.more_rider_counter, editing.length))
                },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    val trimmed = editing.trim().takeIf { it.isNotEmpty() }
                    onNameChange(trimmed)
                    editing = trimmed.orEmpty()
                }) { Text(stringResource(R.string.more_rider_save)) }
                OutlinedButton(onClick = {
                    editing = ""
                    onNameChange(null)
                }) { Text(stringResource(R.string.more_rider_clear)) }
            }
            Text(
                if (name.isNullOrBlank()) stringResource(R.string.more_rider_default)
                else stringResource(R.string.more_rider_saved, name),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
