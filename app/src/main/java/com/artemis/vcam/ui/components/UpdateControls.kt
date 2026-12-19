package com.artemis.vcam.ui.components

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artemis.vcam.BuildConfig
import com.artemis.vcam.R
import com.artemis.vcam.update.ReleaseUpdates

@Composable
internal fun UpdatePrompt(updates: ReleaseUpdates) {
    val pending by updates.prompt.collectAsStateWithLifecycle()
    val release = pending ?: return
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = updates::dismiss,
        title = { Text(stringResource(R.string.update_available, release.tag)) },
        text = { Text(stringResource(R.string.update_prompt_body)) },
        confirmButton = {
            TextButton(onClick = { if (openRelease(context, release)) updates.dismiss() }) {
                Text(stringResource(R.string.update_open_github))
            }
        },
        dismissButton = {
            TextButton(onClick = updates::dismiss) { Text(stringResource(R.string.update_later)) }
        }
    )
}

@Composable
internal fun UpdateSettings(updates: ReleaseUpdates) {
    val automatic by updates.automatic.collectAsStateWithLifecycle()
    val result by updates.result.collectAsStateWithLifecycle()
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.update_title), style = MaterialTheme.typography.titleMedium)
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.update_installed, BuildConfig.VERSION_NAME))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.update_automatic), Modifier.weight(1f))
                    Switch(checked = automatic, onCheckedChange = updates::setAutomatic)
                }
                OutlinedButton(onClick = { updates.check(manual = true) }, enabled = result != ReleaseUpdates.Result.Checking) {
                    Text(stringResource(R.string.update_check))
                }
                when (val status = result) {
                    ReleaseUpdates.Result.Idle -> Unit
                    ReleaseUpdates.Result.Checking -> Text(stringResource(R.string.update_checking))
                    ReleaseUpdates.Result.Current -> Text(stringResource(R.string.update_current))
                    ReleaseUpdates.Result.Error -> Text(stringResource(R.string.update_error))
                    is ReleaseUpdates.Result.Available -> {
                        Text(stringResource(R.string.update_available, status.tag))
                        TextButton(onClick = { openRelease(context, status) }) { Text(stringResource(R.string.update_open_github)) }
                    }
                }
            }
        }
    }
}

private fun openRelease(context: Context, release: ReleaseUpdates.Result.Available): Boolean = try {
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.url)))
    true
} catch (_: ActivityNotFoundException) {
    Toast.makeText(context, R.string.usb_help_browser_error, Toast.LENGTH_SHORT).show()
    false
}
