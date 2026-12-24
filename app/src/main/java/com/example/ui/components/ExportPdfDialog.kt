package com.example.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.pdf.CompactPdfWriter
import com.example.data.pdf.ExportMode
import com.example.data.pdf.ExportSummary
import com.example.data.pdf.PdfExporter
import com.example.ui.state.ExportPdfState

@Composable
fun ExportPdfDialogHost(
    state: ExportPdfState,
    onModeChange: (ExportMode) -> Unit,
    onRangeChange: (String, String) -> Unit,
    onFileNameChange: (String) -> Unit,
    onConfirmSaveLocation: (suggestedFileName: String) -> Unit,
    onCancelExport: () -> Unit,
    onSharePdf: (ExportSummary) -> Unit,
    onDismiss: () -> Unit
) {
    when (state) {
        ExportPdfState.Idle -> Unit

        is ExportPdfState.Configuring -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = {
                    Text(
                        text = stringResource(R.string.export_dialog_title),
                        style = MaterialTheme.typography.headlineSmall
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(
                                selected = state.mode == ExportMode.FULL_BOOK,
                                onClick = { onModeChange(ExportMode.FULL_BOOK) },
                                label = {
                                    Text(stringResource(R.string.export_mode_full, state.totalPages))
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("export_mode_full_chip")
                            )
                            FilterChip(
                                selected = state.mode == ExportMode.PAGE_RANGE,
                                onClick = { onModeChange(ExportMode.PAGE_RANGE) },
                                label = { Text(stringResource(R.string.export_mode_range)) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("export_mode_range_chip")
                            )
                            if (state.selectedPageIds.isNotEmpty()) {
                                FilterChip(
                                    selected = state.mode == ExportMode.SELECTED_PAGES,
                                    onClick = { onModeChange(ExportMode.SELECTED_PAGES) },
                                    label = {
                                        Text(stringResource(R.string.export_mode_selected, state.selectedPageIds.size))
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("export_mode_selected_chip")
                                )
                            }
                        }

                        if (state.mode == ExportMode.PAGE_RANGE) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = state.rangeFromText,
                                    onValueChange = { onRangeChange(it, state.rangeToText) },
                                    label = { Text(stringResource(R.string.export_range_from)) },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("export_range_from_input")
                                )
                                OutlinedTextField(
                                    value = state.rangeToText,
                                    onValueChange = { onRangeChange(state.rangeFromText, it) },
                                    label = { Text(stringResource(R.string.export_range_to)) },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("export_range_to_input")
                                )
                            }
                        }

                        OutlinedTextField(
                            value = state.fileNameInput,
                            onValueChange = onFileNameChange,
                            label = { Text(stringResource(R.string.export_filename_label)) },
                            supportingText = {
                                Text(
                                    text = state.errorMessage ?: stringResource(R.string.export_filename_hint),
                                    color = if (state.errorMessage != null) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            },
                            isError = state.errorMessage != null,
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("export_filename_input")
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            val safeName = PdfExporter.sanitizeFileName(
                                state.fileNameInput,
                                fallback = "MementoRead_Book"
                            )
                            onConfirmSaveLocation(safeName)
                        },
                        modifier = Modifier.testTag("export_confirm_save_button")
                    ) {
                        Text(stringResource(R.string.export_confirm_btn))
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

        is ExportPdfState.Exporting -> {
            val progress = if (state.total > 0) state.current.toFloat() / state.total.toFloat() else 0f
            AlertDialog(
                onDismissRequest = {},
                title = {
                    Text(
                        text = stringResource(R.string.export_working_title),
                        style = MaterialTheme.typography.headlineSmall
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        LinearProgressIndicator(
                            progress = { progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            text = stringResource(
                                R.string.export_working_progress,
                                state.current,
                                state.total
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(
                        onClick = onCancelExport,
                        modifier = Modifier.testTag("export_cancel_button")
                    ) {
                        Text(stringResource(R.string.export_cancel_btn))
                    }
                },
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
            )
        }

        is ExportPdfState.Success -> {
            val summary = state.summary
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
                            text = stringResource(R.string.export_success_title),
                            style = MaterialTheme.typography.headlineSmall
                        )
                    }
                },
                text = {
                    Text(
                        text = stringResource(
                            R.string.export_success_body,
                            summary.fileName,
                            summary.pageCount,
                            CompactPdfWriter.formatFileSize(summary.sizeBytes)
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                confirmButton = {
                    Button(
                        onClick = { onSharePdf(summary) },
                        modifier = Modifier.testTag("export_share_pdf_button")
                    ) {
                        Icon(imageVector = Icons.Outlined.Share, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.export_share_btn))
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.export_close_btn))
                    }
                },
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
            )
        }
    }
}
