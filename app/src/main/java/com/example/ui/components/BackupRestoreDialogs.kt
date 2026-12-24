package com.example.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.pdf.CompactPdfWriter
import com.example.ui.state.BackupUiState
import com.example.util.DateFormatters

@Composable
fun BackupRestoreDialogHost(
    state: BackupUiState,
    onStartBackup: (fileName: String, password: CharArray?) -> Unit,
    onStartBackupToSavedFolder: (fileName: String, password: CharArray?) -> Unit = { name, pwd -> onStartBackup(name, pwd) },
    onPickBackupFolder: () -> Unit = {},
    onClearBackupFolder: () -> Unit = {},
    onConfirmRestore: (password: CharArray?) -> Unit,
    onRestoreFinishedReload: () -> Unit,
    onDismiss: () -> Unit
) {
    when (state) {
        BackupUiState.Idle -> Unit

        is BackupUiState.ConfiguringBackup -> {
            var fileName by remember(state.defaultFileName) { mutableStateOf(state.defaultFileName) }
            var useEncryption by remember { mutableStateOf(false) }
            var password by remember { mutableStateOf("") }
            var confirmPassword by remember { mutableStateOf("") }
            var localError by remember { mutableStateOf<Int?>(null) }

            fun resolvePasswordOrError(): Pair<Boolean, CharArray?> {
                return if (useEncryption) {
                    when {
                        password.length < 6 -> {
                            localError = R.string.backup_password_short
                            false to null
                        }
                        password != confirmPassword -> {
                            localError = R.string.backup_password_mismatch
                            false to null
                        }
                        else -> true to password.toCharArray()
                    }
                } else {
                    true to null
                }
            }

            AlertDialog(
                onDismissRequest = onDismiss,
                title = {
                    Text(
                        text = stringResource(R.string.backup_dialog_title),
                        style = MaterialTheme.typography.headlineSmall
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = stringResource(R.string.backup_dialog_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (!state.savedFolderLabel.isNullOrBlank()) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = stringResource(R.string.backup_saved_folder_label, state.savedFolderLabel),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(
                                        onClick = onPickBackupFolder,
                                        modifier = Modifier.testTag("backup_change_folder_btn")
                                    ) {
                                        Text(stringResource(R.string.backup_pick_folder_btn))
                                    }
                                    TextButton(
                                        onClick = onClearBackupFolder,
                                        modifier = Modifier.testTag("backup_clear_folder_btn")
                                    ) {
                                        Text(stringResource(R.string.backup_clear_folder_btn))
                                    }
                                }
                            }
                        } else {
                            TextButton(
                                onClick = onPickBackupFolder,
                                modifier = Modifier.testTag("backup_pick_folder_btn")
                            ) {
                                Text(stringResource(R.string.backup_pick_folder_btn))
                            }
                        }
                        Text(
                            text = stringResource(R.string.backup_drive_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = fileName,
                            onValueChange = { fileName = it },
                            label = { Text(stringResource(R.string.backup_filename_label)) },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("backup_filename_input")
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = stringResource(R.string.backup_encrypt_toggle),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                            Switch(
                                checked = useEncryption,
                                onCheckedChange = {
                                    useEncryption = it
                                    localError = null
                                },
                                modifier = Modifier.testTag("backup_encrypt_switch")
                            )
                        }
                        if (useEncryption) {
                            OutlinedTextField(
                                value = password,
                                onValueChange = {
                                    password = it
                                    localError = null
                                },
                                label = { Text(stringResource(R.string.backup_password_label)) },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("backup_password_input")
                            )
                            OutlinedTextField(
                                value = confirmPassword,
                                onValueChange = {
                                    confirmPassword = it
                                    localError = null
                                },
                                label = { Text(stringResource(R.string.backup_password_confirm_label)) },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("backup_password_confirm_input")
                            )
                            Text(
                                text = stringResource(R.string.backup_password_warning),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        if (localError != null) {
                            Text(
                                text = stringResource(localError!!),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        if (!state.savedFolderLabel.isNullOrBlank()) {
                            Button(
                                onClick = {
                                    val (ok, pwd) = resolvePasswordOrError()
                                    if (ok) onStartBackupToSavedFolder(fileName, pwd)
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("backup_quick_saved_folder_button")
                            ) {
                                Text(stringResource(R.string.backup_save_to_saved_folder_btn))
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            val (ok, pwd) = resolvePasswordOrError()
                            if (ok) onStartBackup(fileName, pwd)
                        },
                        modifier = Modifier.testTag("backup_confirm_button")
                    ) {
                        Text(stringResource(R.string.backup_confirm_btn))
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.delete_dialog_cancel))
                    }
                },
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
            )
        }

        is BackupUiState.BackingUp -> {
            AlertDialog(
                onDismissRequest = {},
                title = {
                    Text(
                        text = stringResource(R.string.backup_working_title),
                        style = MaterialTheme.typography.headlineSmall
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(
                            text = state.statusText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                confirmButton = {},
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
            )
        }

        is BackupUiState.BackupDone -> {
            val summary = state.summary
            val encryptedSuffix = if (summary.encrypted) {
                stringResource(R.string.backup_encrypted_suffix)
            } else ""
            AlertDialog(
                onDismissRequest = onDismiss,
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = stringResource(R.string.backup_success_title),
                            style = MaterialTheme.typography.headlineSmall
                        )
                    }
                },
                text = {
                    Text(
                        text = stringResource(
                            R.string.backup_success_body,
                            summary.fileName,
                            summary.bookCount,
                            summary.pageCount,
                            CompactPdfWriter.formatFileSize(summary.sizeBytes),
                            encryptedSuffix
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                confirmButton = {
                    Button(onClick = onDismiss) {
                        Text(stringResource(R.string.export_close_btn))
                    }
                },
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
            )
        }

        is BackupUiState.ConfirmingRestore -> {
            val m = state.inspectResult.manifest
            var password by remember(state.inspectResult) { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = onDismiss,
                title = {
                    Text(
                        text = stringResource(R.string.restore_dialog_title),
                        style = MaterialTheme.typography.headlineSmall
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = stringResource(
                                R.string.restore_dialog_summary,
                                DateFormatters.formatShortDate(m.createdAt),
                                m.bookCount,
                                m.pageCount,
                                CompactPdfWriter.formatFileSize(m.totalBytes)
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(R.string.restore_dialog_warning),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (m.encrypted) {
                            OutlinedTextField(
                                value = password,
                                onValueChange = { password = it },
                                label = { Text(stringResource(R.string.restore_password_label)) },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                isError = state.errorMessage != null,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("restore_password_input")
                            )
                        }
                        if (state.errorMessage != null) {
                            Text(
                                text = state.errorMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            onConfirmRestore(if (m.encrypted) password.toCharArray() else null)
                        },
                        modifier = Modifier.testTag("restore_confirm_button")
                    ) {
                        Text(stringResource(R.string.restore_confirm_btn))
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.delete_dialog_cancel))
                    }
                },
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
            )
        }

        is BackupUiState.Restoring -> {
            AlertDialog(
                onDismissRequest = {},
                title = {
                    Text(
                        text = stringResource(R.string.restore_working_title),
                        style = MaterialTheme.typography.headlineSmall
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(
                            text = state.statusText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                confirmButton = {},
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
            )
        }

        is BackupUiState.RestoreDone -> {
            val summary = state.summary
            AlertDialog(
                onDismissRequest = onRestoreFinishedReload,
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = stringResource(R.string.restore_success_title),
                            style = MaterialTheme.typography.headlineSmall
                        )
                    }
                },
                text = {
                    Text(
                        text = stringResource(
                            R.string.restore_success_body,
                            summary.bookCount,
                            summary.pageCount
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                confirmButton = {
                    Button(
                        onClick = onRestoreFinishedReload,
                        modifier = Modifier.testTag("restore_reload_button")
                    ) {
                        Text(stringResource(R.string.restore_done_btn))
                    }
                },
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
            )
        }
    }
}
