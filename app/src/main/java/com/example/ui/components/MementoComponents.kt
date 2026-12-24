package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.R
import com.example.data.local.entity.BookWithProgress
import com.example.data.model.BookSource
import com.example.data.model.ReadingStatus
import com.example.ui.common.labelRes
import com.example.util.DateFormatters
import java.io.File

@Composable
fun EditorialMasthead(
    modifier: Modifier = Modifier,
    trailingContent: @Composable () -> Unit = {}
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_memento_fg),
                    contentDescription = stringResource(R.string.brand_logo_cd),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(10.dp))
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.brand_wordmark),
                        style = MaterialTheme.typography.titleMedium.copy(
                            letterSpacing = 2.2.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp
                        ),
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = stringResource(R.string.brand_tagline),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            trailingContent()
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
    }
}

@Composable
fun StatusPill(
    status: ReadingStatus,
    modifier: Modifier = Modifier
) {
    val (bgColor, textColor) = when (status) {
        ReadingStatus.READING ->
            MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        ReadingStatus.COMPLETED ->
            MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
        ReadingStatus.UNREAD ->
            MaterialTheme.colorScheme.surfaceContainer to MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        modifier = modifier,
        color = bgColor,
        shape = RoundedCornerShape(6.dp)
    ) {
        Text(
            text = stringResource(status.labelRes()),
            style = MaterialTheme.typography.labelSmall,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
fun SourceMetaChip(
    source: BookSource,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(
            imageVector = source.iconVector(),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(14.dp)
        )
        Text(
            text = stringResource(source.labelRes()),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
    }
}

fun BookSource.iconVector(): ImageVector = when (this) {
    BookSource.PAPER -> Icons.AutoMirrored.Outlined.MenuBook
    BookSource.EBOOK -> Icons.Outlined.Description
    BookSource.SCAN -> Icons.Outlined.DocumentScanner
    BookSource.OTHER -> Icons.Outlined.Inventory2
}

@Composable
fun spineColorForBook(book: BookWithProgress): Color {
    return when (book.book.readingStatus) {
        ReadingStatus.READING -> MaterialTheme.colorScheme.primary
        ReadingStatus.COMPLETED -> MaterialTheme.colorScheme.secondary
        ReadingStatus.UNREAD -> when (book.book.source) {
            BookSource.PAPER -> MaterialTheme.colorScheme.tertiary
            BookSource.EBOOK -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.72f)
            BookSource.SCAN -> MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
            BookSource.OTHER -> MaterialTheme.colorScheme.outline
        }
    }
}

@Composable
fun BookCoverImage(
    coverPath: String?,
    bookTitle: String,
    width: Dp,
    height: Dp,
    modifier: Modifier = Modifier
) {
    val coverFile = coverPath?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() && it.length() > 0L }
    val model: Any = coverFile ?: R.drawable.img_default_book_cover
    val previewPainter = if (LocalInspectionMode.current) {
        painterResource(R.drawable.img_default_book_cover)
    } else {
        null
    }
    val cd = if (coverFile != null) {
        stringResource(R.string.cover_custom_cd, bookTitle)
    } else {
        stringResource(R.string.cover_default_cd)
    }

    Surface(
        modifier = modifier.size(width = width, height = height),
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        AsyncImage(
            model = model,
            contentDescription = cd,
            placeholder = previewPainter,
            error = painterResource(R.drawable.img_default_book_cover),
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(width = width, height = height)
                .clip(RoundedCornerShape(8.dp))
        )
    }
}

@Composable
fun LibraryBookCard(
    item: BookWithProgress,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val book = item.book
    val spineColor = spineColorForBook(item)

    Surface(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .testTag("book_card_${book.id}"),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .fillMaxHeight()
                    .background(spineColor)
            )
            BookCoverImage(
                coverPath = book.coverPath,
                bookTitle = book.title,
                width = 60.dp,
                height = 88.dp,
                modifier = Modifier.padding(start = 12.dp, top = 12.dp, bottom = 12.dp)
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 14.dp, vertical = 12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = book.title,
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 10.dp)
                    )
                    StatusPill(status = book.readingStatus)
                }

                Spacer(modifier = Modifier.height(4.dp))

                Text(
                    text = book.author,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                if (book.description.isNotBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = book.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    SourceMetaChip(source = book.source)

                    val pageLabel = item.progress?.let { progress ->
                        when {
                            book.readingStatus == ReadingStatus.READING && book.totalPages > 0 ->
                                stringResource(R.string.continue_page_of, progress.currentPage, book.totalPages)
                            book.readingStatus == ReadingStatus.READING ->
                                stringResource(R.string.continue_page_only, progress.currentPage)
                            else -> DateFormatters.formatShortDate(book.addedAt)
                        }
                    } ?: DateFormatters.formatShortDate(book.addedAt)

                    Text(
                        text = pageLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (book.readingStatus == ReadingStatus.READING && book.totalPages > 0) {
                    val ratio = ((item.progress?.currentPage ?: 1).toFloat() / book.totalPages.toFloat())
                        .coerceIn(0f, 1f)
                    Spacer(modifier = Modifier.height(8.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(ratio)
                                .fillMaxHeight()
                                .background(MaterialTheme.colorScheme.primary)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun DeleteBookConfirmDialog(
    bookTitle: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.delete_dialog_title),
                style = MaterialTheme.typography.headlineSmall
            )
        },
        text = {
            Text(
                text = stringResource(R.string.delete_dialog_message, bookTitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                ),
                modifier = Modifier.testTag("confirm_delete_book_button")
            ) {
                Text(stringResource(R.string.delete_dialog_confirm))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("cancel_delete_book_button")
            ) {
                Text(stringResource(R.string.delete_dialog_cancel))
            }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    )
}

@Composable
fun DeletePageConfirmDialog(
    pageNumber: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.reader_delete_page_title, pageNumber),
                style = MaterialTheme.typography.headlineSmall
            )
        },
        text = {
            Text(
                text = stringResource(R.string.reader_delete_page_message),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                ),
                modifier = Modifier.testTag("confirm_delete_page_button")
            ) {
                Text(stringResource(R.string.reader_delete_page_confirm))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("cancel_delete_page_button")
            ) {
                Text(stringResource(R.string.delete_dialog_cancel))
            }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    )
}

@Composable
fun BulkDeletePagesConfirmDialog(
    count: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.detail_multi_delete_title, count),
                style = MaterialTheme.typography.headlineSmall
            )
        },
        text = {
            Text(
                text = stringResource(R.string.detail_multi_delete_message, count),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.testTag("confirm_bulk_delete_pages_button")
            ) {
                Text(stringResource(R.string.detail_multi_delete_btn, count))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("cancel_bulk_delete_pages_button")
            ) {
                Text(stringResource(R.string.delete_dialog_cancel))
            }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    )
}
