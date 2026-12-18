package com.misterdownloadmanager.android.ui

import android.app.Activity
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.misterdownloadmanager.android.R
import com.misterdownloadmanager.android.engine.StatusLoadResult
import com.misterdownloadmanager.android.engine.StatusMediaItem
import com.misterdownloadmanager.android.engine.WhatsAppStatusManager
import com.misterdownloadmanager.android.engine.WhatsAppVariant
import com.misterdownloadmanager.android.ui.theme.LocalVdmColors
import kotlinx.coroutines.launch

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WhatsAppStatusScreen(
    onNotice: (String) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val vdmColors = LocalVdmColors.current

    var selectedVariant by remember { mutableStateOf(WhatsAppVariant.STANDARD) }
    var selectedMediaTab by remember { mutableIntStateOf(0) } // 0 = Images, 1 = Videos
    var refreshTick by remember { mutableIntStateOf(0) }
    var isLoading by remember { mutableStateOf(true) }
    var loadResult by remember {
        mutableStateOf(StatusLoadResult(hasAccess = false, items = emptyList(), activeHintPath = selectedVariant.scopedRelativePath))
    }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var previewItem by remember { mutableStateOf<StatusMediaItem?>(null) }

    val multiSelectActive = selectedIds.isNotEmpty()

    BackHandler {
        when {
            previewItem != null -> previewItem = null
            multiSelectActive -> selectedIds = emptySet()
            else -> onClose()
        }
    }

    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val uri = res.data?.data
            if (uri != null) {
                WhatsAppStatusManager.saveTreeUri(context, selectedVariant, uri)
                refreshTick++
            }
        }
    }

    LaunchedEffect(selectedVariant, refreshTick) {
        isLoading = true
        selectedIds = emptySet()
        loadResult = WhatsAppStatusManager.loadStatuses(context, selectedVariant)
        isLoading = false
    }

    val filteredItems = remember(loadResult.items, selectedMediaTab) {
        val wantVideo = selectedMediaTab == 1
        loadResult.items.filter { it.isVideo == wantVideo }
    }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .testTag("whatsapp_status_screen"),
        color = MaterialTheme.colorScheme.background,
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    navigationIcon = {
                        IconButton(
                            onClick = {
                                if (multiSelectActive) selectedIds = emptySet() else onClose()
                            },
                            modifier = Modifier.testTag("wa_back_button"),
                        ) {
                            Icon(
                                imageVector = if (multiSelectActive) Icons.Outlined.Close else Icons.AutoMirrored.Outlined.ArrowBack,
                                contentDescription = stringResource(R.string.btn_cancel),
                            )
                        }
                    },
                    title = {
                        Text(
                            text = if (multiSelectActive) {
                                stringResource(R.string.wa_selected_count, selectedIds.size)
                            } else {
                                stringResource(R.string.wa_status_title)
                            },
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                    ),
                    actions = {
                        if (multiSelectActive) {
                            IconButton(
                                onClick = {
                                    selectedIds = filteredItems.map { it.id }.toSet()
                                },
                                modifier = Modifier.testTag("wa_select_all_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.SelectAll,
                                    contentDescription = stringResource(R.string.btn_select_all),
                                )
                            }
                            Button(
                                onClick = {
                                    val chosen = filteredItems.filter { it.id in selectedIds }
                                    scope.launch {
                                        val saved = WhatsAppStatusManager.saveMultiple(context, chosen)
                                        selectedIds = emptySet()
                                        onNotice(context.getString(R.string.wa_saved_batch, saved))
                                    }
                                },
                                modifier = Modifier
                                    .padding(end = 8.dp)
                                    .heightIn(min = 48.dp)
                                    .testTag("wa_save_selected_button"),
                            ) {
                                Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.wa_btn_save_selected, selectedIds.size))
                            }
                        } else {
                            if (loadResult.hasAccess) {
                                IconButton(
                                    onClick = {
                                        folderPickerLauncher.launch(
                                            WhatsAppStatusManager.createOpenStatusesTreeIntent(selectedVariant),
                                        )
                                    },
                                    modifier = Modifier.testTag("wa_change_folder_button"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.FolderOpen,
                                        contentDescription = stringResource(R.string.wa_btn_change_folder),
                                    )
                                }
                            }
                            IconButton(
                                onClick = { refreshTick++ },
                                modifier = Modifier.testTag("wa_refresh_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Refresh,
                                    contentDescription = stringResource(R.string.wa_refresh),
                                )
                            }
                        }
                    },
                )
            },
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                // Variant selector (WhatsApp vs WhatsApp Business)
                SingleChoiceSegmentedButtonRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    val variants = listOf(
                        WhatsAppVariant.STANDARD to stringResource(R.string.wa_variant_standard),
                        WhatsAppVariant.BUSINESS to stringResource(R.string.wa_variant_business),
                    )
                    variants.forEachIndexed { idx, (variant, label) ->
                        SegmentedButton(
                            selected = selectedVariant == variant,
                            onClick = { selectedVariant = variant },
                            shape = SegmentedButtonDefaults.itemShape(idx, variants.size),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("wa_variant_${variant.name.lowercase()}"),
                        ) {
                            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }

                // Images / Videos tabs
                val imagesCount = loadResult.items.count { !it.isVideo }
                val videosCount = loadResult.items.count { it.isVideo }
                PrimaryTabRow(selectedTabIndex = selectedMediaTab) {
                    Tab(
                        selected = selectedMediaTab == 0,
                        onClick = {
                            selectedMediaTab = 0
                            selectedIds = emptySet()
                        },
                        text = {
                            Text("${stringResource(R.string.wa_tab_images)} ($imagesCount)")
                        },
                        icon = { Icon(Icons.Outlined.Image, contentDescription = null) },
                        modifier = Modifier.testTag("wa_tab_images"),
                    )
                    Tab(
                        selected = selectedMediaTab == 1,
                        onClick = {
                            selectedMediaTab = 1
                            selectedIds = emptySet()
                        },
                        text = {
                            Text("${stringResource(R.string.wa_tab_videos)} ($videosCount)")
                        },
                        icon = { Icon(Icons.Outlined.Videocam, contentDescription = null) },
                        modifier = Modifier.testTag("wa_tab_videos"),
                    )
                }

                when {
                    isLoading -> {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator()
                        }
                    }
                    !loadResult.hasAccess -> {
                        val variantLabel = if (selectedVariant == WhatsAppVariant.STANDARD) {
                            stringResource(R.string.wa_variant_standard)
                        } else {
                            stringResource(R.string.wa_variant_business)
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(24.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Surface(
                                shape = MaterialTheme.shapes.large,
                                color = MaterialTheme.colorScheme.primaryContainer,
                                modifier = Modifier.size(64.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Outlined.FolderOpen,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.size(32.dp),
                                    )
                                }
                            }
                            Spacer(Modifier.height(14.dp))
                            Text(
                                text = stringResource(R.string.wa_grant_folder_title, variantLabel),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = stringResource(R.string.wa_grant_folder_body, loadResult.activeHintPath),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(18.dp))
                            Button(
                                onClick = {
                                    folderPickerLauncher.launch(
                                        WhatsAppStatusManager.createOpenStatusesTreeIntent(selectedVariant),
                                    )
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("wa_grant_folder_button"),
                            ) {
                                Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.wa_btn_grant_folder))
                            }
                        }
                    }
                    filteredItems.isEmpty() -> {
                        val mediaWord = if (selectedMediaTab == 0) {
                            stringResource(R.string.wa_tab_images)
                        } else {
                            stringResource(R.string.wa_tab_videos)
                        }
                        val variantWord = if (selectedVariant == WhatsAppVariant.STANDARD) {
                            stringResource(R.string.wa_variant_standard)
                        } else {
                            stringResource(R.string.wa_variant_business)
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(24.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = stringResource(R.string.wa_empty_statuses, mediaWord, variantWord),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(14.dp))
                            OutlinedButton(
                                onClick = { refreshTick++ },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.wa_refresh))
                            }
                        }
                    }
                    else -> {
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(minSize = 112.dp),
                            contentPadding = PaddingValues(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            items(filteredItems, key = { it.id }) { item ->
                                val selected = item.id in selectedIds
                                StatusThumbnailTile(
                                    item = item,
                                    multiSelectActive = multiSelectActive,
                                    isSelected = selected,
                                    onTap = {
                                        if (multiSelectActive) {
                                            selectedIds = if (selected) selectedIds - item.id else selectedIds + item.id
                                        } else {
                                            previewItem = item
                                        }
                                    },
                                    onLongPress = {
                                        selectedIds = if (selected) selectedIds - item.id else selectedIds + item.id
                                    },
                                    onQuickSave = {
                                        scope.launch {
                                            WhatsAppStatusManager.saveStatus(context, item)
                                                .onSuccess { path ->
                                                    onNotice(context.getString(R.string.wa_saved_single, path))
                                                }
                                                .onFailure { err ->
                                                    onNotice(context.getString(R.string.wa_save_failed, err.localizedMessage ?: ""))
                                                }
                                        }
                                    },
                                    saveColor = vdmColors.go,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    val currentPreview = previewItem
    if (currentPreview != null) {
        StatusPreviewDialog(
            item = currentPreview,
            onSave = {
                scope.launch {
                    WhatsAppStatusManager.saveStatus(context, currentPreview)
                        .onSuccess { path ->
                            onNotice(context.getString(R.string.wa_saved_single, path))
                        }
                        .onFailure { err ->
                            onNotice(context.getString(R.string.wa_save_failed, err.localizedMessage ?: ""))
                        }
                }
            },
            onShare = {
                runCatching {
                    context.startActivity(
                        android.content.Intent.createChooser(
                            WhatsAppStatusManager.createShareIntent(context, currentPreview),
                            currentPreview.name,
                        ),
                    )
                }
            },
            onDismiss = { previewItem = null },
        )
    }
}

@kotlin.OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StatusThumbnailTile(
    item: StatusMediaItem,
    multiSelectActive: Boolean,
    isSelected: Boolean,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    onQuickSave: () -> Unit,
    saveColor: Color,
) {
    val context = LocalContext.current
    val thumbBitmap by produceState<Bitmap?>(initialValue = null, item.id) {
        value = WhatsAppStatusManager.loadThumbnail(context, item)
    }

    Card(
        shape = MaterialTheme.shapes.medium,
        border = if (isSelected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(0.82f)
            .combinedClickable(
                onClick = onTap,
                onLongClick = onLongPress,
            )
            .testTag("wa_tile_${item.name}"),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            val bmp = thumbBitmap
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = item.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (item.isVideo) Icons.Outlined.Videocam else Icons.Outlined.Image,
                        contentDescription = item.name,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(28.dp),
                    )
                }
            }

            if (item.isVideo) {
                Icon(
                    imageVector = Icons.Outlined.PlayCircle,
                    contentDescription = stringResource(R.string.wa_tab_videos),
                    tint = Color.White,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(36.dp),
                )
            }

            if (multiSelectActive) {
                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.55f),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp),
                ) {
                    Icon(
                        imageVector = if (isSelected) Icons.Outlined.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                        contentDescription = null,
                        tint = if (isSelected) MaterialTheme.colorScheme.primary else Color.White,
                        modifier = Modifier
                            .padding(4.dp)
                            .size(20.dp),
                    )
                }
            } else {
                IconButton(
                    onClick = onQuickSave,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .testTag("wa_quick_save_${item.name}"),
                ) {
                    Surface(
                        shape = CircleShape,
                        color = Color.Black.copy(alpha = 0.65f),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Download,
                            contentDescription = stringResource(R.string.wa_btn_save),
                            tint = saveColor,
                            modifier = Modifier
                                .padding(6.dp)
                                .size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun StatusPreviewDialog(
    item: StatusMediaItem,
    onSave: () -> Unit,
    onShare: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val vdmColors = LocalVdmColors.current

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Color.Black,
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = stringResource(R.string.btn_cancel),
                            tint = Color.White,
                        )
                    }
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            text = item.name,
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    if (item.isVideo) {
                        val player = remember(item.uri) {
                            ExoPlayer.Builder(context).build().apply {
                                setMediaItem(MediaItem.fromUri(item.uri))
                                prepare()
                                playWhenReady = true
                            }
                        }
                        DisposableEffect(player) {
                            onDispose { player.release() }
                        }
                        AndroidView(
                            factory = { ctx ->
                                PlayerView(ctx).apply {
                                    this.player = player
                                    useController = true
                                }
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        val bmp by produceState<Bitmap?>(initialValue = null, item.id) {
                            value = WhatsAppStatusManager.loadThumbnail(context, item)
                        }
                        val loaded = bmp
                        if (loaded != null) {
                            Image(
                                bitmap = loaded.asImageBitmap(),
                                contentDescription = item.name,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            CircularProgressIndicator(color = Color.White)
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.85f))
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedButton(
                        onClick = onShare,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("wa_preview_share_button"),
                    ) {
                        Icon(Icons.Outlined.Share, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.action_share), color = Color.White)
                    }
                    Button(
                        onClick = onSave,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = vdmColors.go,
                            contentColor = vdmColors.onGo,
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("wa_preview_save_button"),
                    ) {
                        Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.wa_btn_save), fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
