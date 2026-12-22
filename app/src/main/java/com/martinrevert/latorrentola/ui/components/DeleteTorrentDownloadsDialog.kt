package com.martinrevert.latorrentola.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.MaterialTheme as TvMaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import com.martinrevert.latorrentola.R
import com.martinrevert.latorrentola.ui.theme.LaTorrentolaTheme
import com.martinrevert.latorrentola.ui.theme.TvLaTorrentolaTheme
import com.martinrevert.latorrentola.utils.PreferenceManager
import com.martinrevert.latorrentola.utils.isTvDevice
import kotlinx.coroutines.delay

/**
 * Dialog prompting the user to delete downloaded torrent media files and subtitles upon playback completion.
 *
 * @param mediaTitle User-visible title of the finished movie or episode.
 * @param onConfirmDelete Callback triggered when the user confirms deleting the torrent content.
 * @param onKeep Callback triggered when the user decides to keep the downloaded files.
 * @param onDismiss Callback when the dialog is dismissed via back gesture.
 */
@Composable
fun DeleteTorrentDownloadsDialog(
    mediaTitle: String,
    onConfirmDelete: () -> Unit,
    onKeep: () -> Unit,
    onDismiss: () -> Unit = onKeep,
    themeMode: Int? = null,
    onConfirmDeleteAndUnfavorite: (() -> Unit)? = null,
    isDeleting: Boolean = false
) {
    val context = LocalContext.current
    val isTv = remember(context) { context.isTvDevice() }
    val effectiveThemeMode = remember(context, themeMode) {
        themeMode ?: PreferenceManager(context).getTheme()
    }
    val deleteButtonFocusRequester = remember { FocusRequester() }

    BackHandler(enabled = !isDeleting, onBack = onDismiss)

    if (isTv && !isDeleting) {
        LaunchedEffect(Unit) {
            delay(100)
            try {
                deleteButtonFocusRequester.requestFocus()
            } catch (_: Exception) { }
        }
    }

    Dialog(
        onDismissRequest = { if (!isDeleting) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        DeleteTorrentDownloadsDialogContent(
            mediaTitle = mediaTitle,
            isTv = isTv,
            effectiveThemeMode = effectiveThemeMode,
            onConfirmDelete = onConfirmDelete,
            onKeep = onKeep,
            onConfirmDeleteAndUnfavorite = onConfirmDeleteAndUnfavorite,
            deleteButtonFocusRequester = deleteButtonFocusRequester,
            isDeleting = isDeleting
        )
    }
}

@Composable
internal fun DeleteTorrentDownloadsDialogContent(
    mediaTitle: String,
    isTv: Boolean,
    effectiveThemeMode: Int,
    onConfirmDelete: () -> Unit,
    onKeep: () -> Unit,
    onConfirmDeleteAndUnfavorite: (() -> Unit)? = null,
    deleteButtonFocusRequester: FocusRequester = remember { FocusRequester() },
    isDeleting: Boolean = false
) {
    val deleteLabel = stringResource(
        if (onConfirmDeleteAndUnfavorite != null) R.string.delete_torrent_dialog_confirm_keep_favorite
        else R.string.delete_torrent_dialog_confirm
    )
    val configuration = LocalConfiguration.current
    val isConstrainedWidth = configuration.screenWidthDp < 360
    val themedDialog = @Composable {
        Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        (if (isTv) TvMaterialTheme.colorScheme.scrim else MaterialTheme.colorScheme.scrim)
                            .copy(alpha = 0.85f)
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    ),
                contentAlignment = Alignment.Center
            ) {
            val dialogBody: @Composable () -> Unit = {
                Column(
                    modifier = Modifier
                        .verticalScroll(rememberScrollState())
                        .padding(if (isConstrainedWidth && !isTv) 16.dp else 24.dp)
                        .fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Text(
                        text = stringResource(R.string.delete_torrent_dialog_title),
                        style = if (isTv) TvMaterialTheme.typography.titleLarge else MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = if (isTv) TvMaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center
                    )

                    if (mediaTitle.isNotBlank()) {
                        Text(
                            text = mediaTitle,
                            style = if (isTv) TvMaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isTv) TvMaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primary,
                            textAlign = TextAlign.Center
                        )
                    }

                    Text(
                        text = stringResource(R.string.delete_torrent_dialog_message),
                        style = if (isTv) TvMaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                        color = if (isTv) TvMaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    if (isDeleting) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(32.dp),
                                color = if (isTv) TvMaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primary,
                                strokeWidth = 3.dp
                            )
                            Text(
                                text = stringResource(R.string.delete_torrent_dialog_deleting),
                                style = if (isTv) TvMaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyMedium,
                                color = if (isTv) TvMaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                        }
                    } else if (isTv) {
                        if (onConfirmDeleteAndUnfavorite != null) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                androidx.tv.material3.Button(
                                    onClick = onConfirmDelete,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .focusRequester(deleteButtonFocusRequester)
                                ) {
                                    androidx.tv.material3.Text(
                                        text = deleteLabel,
                                        modifier = Modifier.fillMaxWidth(),
                                        textAlign = TextAlign.Center
                                    )
                                }

                                androidx.tv.material3.OutlinedButton(
                                    onClick = onConfirmDeleteAndUnfavorite,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    androidx.tv.material3.Text(
                                        text = stringResource(R.string.delete_torrent_dialog_confirm_remove_favorite),
                                        modifier = Modifier.fillMaxWidth(),
                                        textAlign = TextAlign.Center
                                    )
                                }

                                androidx.tv.material3.OutlinedButton(
                                    onClick = onKeep,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    androidx.tv.material3.Text(
                                        text = stringResource(R.string.delete_torrent_dialog_keep),
                                        modifier = Modifier.fillMaxWidth(),
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                androidx.tv.material3.Button(
                                    onClick = onConfirmDelete,
                                    modifier = Modifier
                                        .weight(1f)
                                        .focusRequester(deleteButtonFocusRequester)
                                ) {
                                    androidx.tv.material3.Text(
                                        text = deleteLabel,
                                        modifier = Modifier.fillMaxWidth(),
                                        textAlign = TextAlign.Center
                                    )
                                }

                                androidx.tv.material3.OutlinedButton(
                                    onClick = onKeep,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    androidx.tv.material3.Text(
                                        text = stringResource(R.string.delete_torrent_dialog_keep),
                                        modifier = Modifier.fillMaxWidth(),
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                        }
                    } else {
                        if (onConfirmDeleteAndUnfavorite != null) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                androidx.compose.material3.Button(
                                    onClick = onConfirmDelete,
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.error,
                                        contentColor = MaterialTheme.colorScheme.onError
                                    )
                                ) {
                                    Text(
                                        text = deleteLabel,
                                        textAlign = TextAlign.Center,
                                        maxLines = 2
                                    )
                                }
                                OutlinedButton(
                                    onClick = onConfirmDeleteAndUnfavorite,
                                    modifier = Modifier.fillMaxWidth(),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.7f)),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        contentColor = MaterialTheme.colorScheme.error
                                    )
                                ) {
                                    Text(
                                        text = stringResource(R.string.delete_torrent_dialog_confirm_remove_favorite),
                                        textAlign = TextAlign.Center,
                                        maxLines = 2
                                    )
                                }
                                TextButton(
                                    onClick = onKeep,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = stringResource(R.string.delete_torrent_dialog_keep),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        } else {
                            val keepButton: @Composable (Modifier) -> Unit = { buttonModifier ->
                                OutlinedButton(
                                    onClick = onKeep,
                                    modifier = buttonModifier
                                ) {
                                    Text(
                                        text = stringResource(R.string.delete_torrent_dialog_keep),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                            val deleteButton: @Composable (Modifier) -> Unit = { buttonModifier ->
                                androidx.compose.material3.Button(
                                    onClick = onConfirmDelete,
                                    modifier = buttonModifier,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.error,
                                        contentColor = MaterialTheme.colorScheme.onError
                                    )
                                ) {
                                    Text(
                                        text = deleteLabel,
                                        textAlign = TextAlign.Center,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                            if (isConstrainedWidth) {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    deleteButton(Modifier.fillMaxWidth())
                                    keepButton(Modifier.fillMaxWidth())
                                }
                            } else {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    keepButton(Modifier.weight(1f))
                                    deleteButton(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }

            if (isTv) {
                Surface(
                    modifier = Modifier
                        .widthIn(max = 500.dp)
                        .padding(24.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = SurfaceDefaults.colors(
                        containerColor = TvMaterialTheme.colorScheme.surface,
                        contentColor = TvMaterialTheme.colorScheme.onSurface
                    )
                ) {
                    dialogBody()
                }
            } else {
                Card(
                    modifier = Modifier
                        .widthIn(max = 480.dp)
                        .padding(if (isConstrainedWidth) 12.dp else 24.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    ),
                    elevation = CardDefaults.cardElevation(defaultElevation = 8.dp)
                ) {
                    dialogBody()
                }
            }
        }
    }

    if (isTv) {
        TvLaTorrentolaTheme(themeMode = effectiveThemeMode) {
            themedDialog()
        }
    } else {
        LaTorrentolaTheme(themeMode = effectiveThemeMode) {
            themedDialog()
        }
    }
}

@Preview(name = "Mobile Delete Dialog - Light")
@Composable
private fun DeleteTorrentDownloadsDialogMobileLightPreview() {
    DeleteTorrentDownloadsDialogContent(
        mediaTitle = "Inception (2010)",
        isTv = false,
        effectiveThemeMode = PreferenceManager.THEME_LIGHT,
        onConfirmDelete = {},
        onKeep = {}
    )
}

@Preview(name = "Mobile Delete Dialog - Dark")
@Composable
private fun DeleteTorrentDownloadsDialogMobilePreview() {
    DeleteTorrentDownloadsDialogContent(
        mediaTitle = "Inception (2010)",
        isTv = false,
        effectiveThemeMode = PreferenceManager.THEME_DARK,
        onConfirmDelete = {},
        onKeep = {}
    )
}

@Preview(name = "Mobile Delete Dialog - Foldable 320dp", widthDp = 320, locale = "es")
@Composable
private fun DeleteTorrentDownloadsDialogMobileFoldablePreview() {
    DeleteTorrentDownloadsDialogContent(
        mediaTitle = "Inception (2010)",
        isTv = false,
        effectiveThemeMode = PreferenceManager.THEME_DARK,
        onConfirmDelete = {},
        onKeep = {}
    )
}

@Preview(name = "Mobile Delete Dialog (Favorite) - Light")
@Composable
private fun DeleteTorrentDownloadsDialogFavoriteLightPreview() {
    DeleteTorrentDownloadsDialogContent(
        mediaTitle = "Inception (2010)",
        isTv = false,
        effectiveThemeMode = PreferenceManager.THEME_LIGHT,
        onConfirmDelete = {},
        onKeep = {},
        onConfirmDeleteAndUnfavorite = {}
    )
}

@Preview(name = "Mobile Delete Dialog (Favorite) - Dark")
@Composable
private fun DeleteTorrentDownloadsDialogFavoriteDarkPreview() {
    DeleteTorrentDownloadsDialogContent(
        mediaTitle = "Inception (2010)",
        isTv = false,
        effectiveThemeMode = PreferenceManager.THEME_DARK,
        onConfirmDelete = {},
        onKeep = {},
        onConfirmDeleteAndUnfavorite = {}
    )
}

@Preview(name = "Mobile Delete Dialog (Favorite) - Foldable 320dp", widthDp = 320)
@Composable
private fun DeleteTorrentDownloadsDialogFavoriteFoldablePreview() {
    DeleteTorrentDownloadsDialogContent(
        mediaTitle = "Breaking Bad S01E01",
        isTv = false,
        effectiveThemeMode = PreferenceManager.THEME_DARK,
        onConfirmDelete = {},
        onKeep = {},
        onConfirmDeleteAndUnfavorite = {}
    )
}

@Preview(name = "TV Delete Dialog - Light", widthDp = 960, heightDp = 540)
@Composable
private fun DeleteTorrentDownloadsDialogTvLightPreview() {
    DeleteTorrentDownloadsDialogContent(
        mediaTitle = "Breaking Bad S01E01",
        isTv = true,
        effectiveThemeMode = PreferenceManager.THEME_LIGHT,
        onConfirmDelete = {},
        onKeep = {}
    )
}

@Preview(name = "TV Delete Dialog - Dark", widthDp = 960, heightDp = 540)
@Composable
private fun DeleteTorrentDownloadsDialogTvPreview() {
    DeleteTorrentDownloadsDialogContent(
        mediaTitle = "Breaking Bad S01E01",
        isTv = true,
        effectiveThemeMode = PreferenceManager.THEME_DARK,
        onConfirmDelete = {},
        onKeep = {}
    )
}

@Preview(name = "TV Delete Dialog (Favorite) - Light", widthDp = 960, heightDp = 540)
@Composable
private fun DeleteTorrentDownloadsDialogTvFavoriteLightPreview() {
    DeleteTorrentDownloadsDialogContent(
        mediaTitle = "Breaking Bad S05E16",
        isTv = true,
        effectiveThemeMode = PreferenceManager.THEME_LIGHT,
        onConfirmDelete = {},
        onKeep = {},
        onConfirmDeleteAndUnfavorite = {}
    )
}

@Preview(name = "TV Delete Dialog (Favorite) - Dark", widthDp = 960, heightDp = 540)
@Composable
private fun DeleteTorrentDownloadsDialogTvFavoritePreview() {
    DeleteTorrentDownloadsDialogContent(
        mediaTitle = "Breaking Bad S05E16",
        isTv = true,
        effectiveThemeMode = PreferenceManager.THEME_DARK,
        onConfirmDelete = {},
        onKeep = {},
        onConfirmDeleteAndUnfavorite = {}
    )
}
