package com.example.dvdreader.ui

import android.hardware.usb.UsbDevice
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Eject
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.dvdreader.fs.DiscFileEntry
import com.example.dvdreader.fs.DiscFileSystem
import com.example.dvdreader.player.PlayableDvdMedia
import com.example.dvdreader.usb.UsbDeviceHelper

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DvdReaderApp(
    state: DvdUiState,
    fileSystem: DiscFileSystem?,
    onRefreshUsb: () -> Unit,
    onConnectUsb: (UsbDevice) -> Unit,
    onOpenLocalIso: () -> Unit,
    onReloadDisc: () -> Unit,
    onEjectTray: () -> Unit,
    onCloseTray: () -> Unit,
    onExportIso: () -> Unit,
    onOpenDirectory: (String) -> Unit,
    onNavigateUp: () -> Unit,
    onSaveFile: (DiscFileEntry) -> Unit,
    onPlayFile: (DiscFileEntry) -> Unit,
    onPlayTitle: (PlayableDvdMedia) -> Unit,
    onClosePlayer: () -> Unit,
    onCancelTransfer: () -> Unit,
    onToastShown: () -> Unit
) {
    val snackbarHostState = remember { SnackbarHostState() }
    var selectedTab by remember { mutableIntStateOf(0) }

    LaunchedEffect(state.toastMessage) {
        state.toastMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            onToastShown()
        }
    }

    // Show full-screen in-app Media3 DVD player when playback is active
    val activePlayback = state.activePlayback
    if (activePlayback != null && fileSystem != null) {
        DvdPlayerScreen(
            media = activePlayback,
            fileSystem = fileSystem,
            onClose = onClosePlayer
        )
        return
    }

    val isMounted = state.connectionMode == ConnectionMode.MOUNTED_USB ||
        state.connectionMode == ConnectionMode.MOUNTED_ISO

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Album,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(26.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "DVD Reader",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            val sub = when (state.connectionMode) {
                                ConnectionMode.DISCONNECTED -> "No drive connected"
                                ConnectionMode.CONNECTING -> state.statusMessage ?: "Connecting..."
                                ConnectionMode.USB_DRIVE_NO_MEDIA -> "Drive connected • No disc"
                                ConnectionMode.MOUNTED_USB -> state.volumeInfo?.label ?: "DVD Mounted"
                                ConnectionMode.MOUNTED_ISO -> "ISO Image • ${state.volumeInfo?.label ?: ""}"
                            }
                            Text(
                                text = sub,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                actions = {
                    if (isMounted && state.connectionMode == ConnectionMode.MOUNTED_USB) {
                        IconButton(onClick = onEjectTray) {
                            Icon(Icons.Default.Eject, contentDescription = "Eject tray")
                        }
                    }
                    IconButton(onClick = if (isMounted) onReloadDisc else onRefreshUsb) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        bottomBar = {
            if (isMounted) {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                    NavigationBarItem(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        icon = { Icon(Icons.Default.Album, contentDescription = "Drive") },
                        label = { Text("Drive") }
                    )
                    NavigationBarItem(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        icon = { Icon(Icons.Default.Folder, contentDescription = "Files") },
                        label = { Text("Files") }
                    )
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(MaterialTheme.colorScheme.background)
        ) {
            // Live transfer banner (copying file or exporting .iso)
            state.transfer?.let { transfer ->
                TransferBanner(transfer = transfer, onCancel = onCancelTransfer)
            }

            // Main content
            if (!isMounted) {
                ConnectionScreen(
                    state = state,
                    onRefreshUsb = onRefreshUsb,
                    onConnectUsb = onConnectUsb,
                    onOpenLocalIso = onOpenLocalIso,
                    onReloadDisc = onReloadDisc,
                    onEjectTray = onEjectTray,
                    onCloseTray = onCloseTray
                )
            } else {
                when (selectedTab) {
                    0 -> DriveOverviewScreen(
                        state = state,
                        onEjectTray = onEjectTray,
                        onCloseTray = onCloseTray,
                        onReloadDisc = onReloadDisc,
                        onExportIso = onExportIso,
                        onPlayTitle = onPlayTitle,
                        onBrowseFiles = { selectedTab = 1 },
                        onOpenLocalIso = onOpenLocalIso
                    )
                    1 -> FileBrowserScreen(
                        state = state,
                        onOpenDirectory = onOpenDirectory,
                        onNavigateUp = onNavigateUp,
                        onSaveFile = onSaveFile,
                        onPlayFile = onPlayFile
                    )
                }
            }
        }
    }
}

@Composable
private fun TransferBanner(
    transfer: TransferState,
    onCancel: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = transfer.title,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val pct = Formatters.formatPercent(transfer.bytesDone, transfer.totalBytes)
                    Text(
                        text = "${Formatters.formatBytes(transfer.bytesDone)} / ${Formatters.formatBytes(transfer.totalBytes)} ($pct%)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                    )
                }
                IconButton(onClick = onCancel) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Cancel",
                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { transfer.progressFraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
            )
        }
    }
}

@Composable
private fun ConnectionScreen(
    state: DvdUiState,
    onRefreshUsb: () -> Unit,
    onConnectUsb: (UsbDevice) -> Unit,
    onOpenLocalIso: () -> Unit,
    onReloadDisc: () -> Unit,
    onEjectTray: () -> Unit,
    onCloseTray: () -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Hero card
        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.linearGradient(
                                listOf(
                                    Color(0xFF122638),
                                    Color(0xFF141B23)
                                )
                            )
                        )
                        .padding(24.dp)
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Box(
                            modifier = Modifier
                                .size(76.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            if (state.connectionMode == ConnectionMode.CONNECTING) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(36.dp),
                                    color = MaterialTheme.colorScheme.primary
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Usb,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(38.dp)
                                )
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                        Text(
                            text = when (state.connectionMode) {
                                ConnectionMode.CONNECTING -> state.statusMessage ?: "Connecting..."
                                ConnectionMode.USB_DRIVE_NO_MEDIA -> "Optical Drive Connected"
                                else -> "Connect External DVD Drive"
                            },
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = when (state.connectionMode) {
                                ConnectionMode.USB_DRIVE_NO_MEDIA ->
                                    state.statusMessage ?: "Insert a DVD or CD into your external drive, then tap Reload."
                                ConnectionMode.CONNECTING ->
                                    "Initializing USB Mass Storage BOT & SCSI/MMC..."
                                else ->
                                    "Plug in a USB DVD/CD drive via USB-C / OTG adapter. Reads ISO 9660, Joliet & UDF discs directly without root."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        state.errorMessage?.let { err ->
                            Spacer(Modifier.height(12.dp))
                            Surface(
                                color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = err,
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        }

                        Spacer(Modifier.height(20.dp))
                        if (state.connectionMode == ConnectionMode.USB_DRIVE_NO_MEDIA) {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(onClick = onReloadDisc) {
                                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Reload Disc")
                                }
                                FilledTonalButton(onClick = onEjectTray) {
                                    Icon(Icons.Default.Eject, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Eject")
                                }
                                OutlinedButton(onClick = onCloseTray) {
                                    Text("Close")
                                }
                            }
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(onClick = onRefreshUsb) {
                                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Scan USB Drives")
                                }
                                OutlinedButton(onClick = onOpenLocalIso) {
                                    Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Open .ISO")
                                }
                            }
                        }
                    }
                }
            }
        }

        // Detected USB Mass Storage drives
        if (state.candidateDevices.isNotEmpty() && state.connectionMode == ConnectionMode.DISCONNECTED) {
            item {
                Text(
                    text = "Detected USB Optical Drives (${state.candidateDevices.size})",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }
            items(state.candidateDevices) { device ->
                Card(
                    onClick = { onConnectUsb(device) },
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Album,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(32.dp)
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = UsbDeviceHelper.describeDevice(device),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "VID:${device.vendorId.toString(16).uppercase()} PID:${device.productId.toString(16).uppercase()}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Button(onClick = { onConnectUsb(device) }) {
                            Text("Connect")
                        }
                    }
                }
            }
        }

        // Tips card
        item {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Hardware & Disc Tips",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "• Optical drives draw higher power than flash drives. Use a powered USB hub or Y-cable if your phone cannot spin up the disc.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "• Supports ISO 9660, Joliet (Unicode), and UDF data/video DVDs plus local .iso image files.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "• In-app Media3 player streams unencrypted VIDEO_TS / .VOB, .MP4, .MKV, and audio files straight from the drive.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun DriveOverviewScreen(
    state: DvdUiState,
    onEjectTray: () -> Unit,
    onCloseTray: () -> Unit,
    onReloadDisc: () -> Unit,
    onExportIso: () -> Unit,
    onPlayTitle: (PlayableDvdMedia) -> Unit,
    onBrowseFiles: () -> Unit,
    onOpenLocalIso: () -> Unit
) {
    val volume = state.volumeInfo ?: return

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Disc info hero card
        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(20.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Album,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(32.dp)
                            )
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = volume.label,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(4.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                StatusChip(volume.fileSystemType)
                                state.mediaProfile?.let { StatusChip(it) }
                                if (volume.hasVideoTs) StatusChip("DVD-Video")
                            }
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                    Spacer(Modifier.height(14.dp))

                    InfoRow("Capacity", Formatters.formatBytes(volume.totalBytes))
                    InfoRow("Sectors", "${volume.totalSectors} × ${volume.sectorSize} B")
                    state.driveInquiry?.let { inq ->
                        InfoRow("Drive", "${inq.vendor} ${inq.product} ${inq.revision}".trim())
                    } ?: state.connectedUsbDeviceName?.let {
                        InfoRow("Source", it)
                    }
                    volume.publisher?.let { InfoRow("Publisher", it) }

                    Spacer(Modifier.height(16.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onBrowseFiles,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Browse")
                        }
                        FilledTonalButton(
                            onClick = onExportIso,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Export ISO")
                        }
                    }

                    if (state.connectionMode == ConnectionMode.MOUNTED_USB) {
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = onEjectTray,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.Eject, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Eject")
                            }
                            OutlinedButton(
                                onClick = onCloseTray,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Close Tray")
                            }
                            OutlinedButton(onClick = onReloadDisc) {
                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                        }
                    } else {
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = onOpenLocalIso,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Open Another .ISO Image")
                        }
                    }
                }
            }
        }

        // Detected DVD-Video Titles
        if (state.dvdTitles.isNotEmpty()) {
            item {
                Text(
                    text = "DVD-Video Titles (${state.dvdTitles.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 4.dp, start = 4.dp)
                )
            }
            items(state.dvdTitles) { title ->
                Card(
                    onClick = { onPlayTitle(title) },
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.secondaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Movie,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = title.title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "${title.subtitle} • ${Formatters.formatBytes(title.totalSizeBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        FilledTonalButton(onClick = { onPlayTitle(title) }) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Play")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FileBrowserScreen(
    state: DvdUiState,
    onOpenDirectory: (String) -> Unit,
    onNavigateUp: () -> Unit,
    onSaveFile: (DiscFileEntry) -> Unit,
    onPlayFile: (DiscFileEntry) -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        // Breadcrumb bar
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (state.currentPath != "/") {
                    IconButton(onClick = onNavigateUp, modifier = Modifier.size(36.dp)) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Up"
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = { onOpenDirectory("/") }) {
                        Text("Root")
                    }
                    val parts = state.currentPath.split('/').filter { it.isNotEmpty() }
                    var acc = ""
                    for (part in parts) {
                        acc += "/$part"
                        val target = acc
                        Text(
                            text = "/",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        TextButton(onClick = { onOpenDirectory(target) }) {
                            Text(part)
                        }
                    }
                }
            }
        }

        if (state.isLoadingDirectory) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else if (state.entries.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "This folder is empty",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(state.entries, key = { it.path }) { entry ->
                    FileEntryRow(
                        entry = entry,
                        onOpen = {
                            if (entry.isDirectory) {
                                onOpenDirectory(entry.path)
                            } else if (entry.isPlayableMedia) {
                                onPlayFile(entry)
                            } else {
                                onSaveFile(entry)
                            }
                        },
                        onPlay = { onPlayFile(entry) },
                        onSave = { onSaveFile(entry) }
                    )
                }
            }
        }
    }
}

@Composable
private fun FileEntryRow(
    entry: DiscFileEntry,
    onOpen: () -> Unit,
    onPlay: () -> Unit,
    onSave: () -> Unit
) {
    val icon = when {
        entry.isDirectory -> Icons.Default.Folder
        entry.isVideoFile -> Icons.Default.Movie
        entry.isAudioFile -> Icons.Default.AudioFile
        entry.isDvdControlFile -> Icons.Default.Description
        else -> Icons.Default.InsertDriveFile
    }
    val iconTint = when {
        entry.isDirectory -> MaterialTheme.colorScheme.primary
        entry.isVideoFile -> MaterialTheme.colorScheme.secondary
        entry.isAudioFile -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(28.dp)
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val meta = if (entry.isDirectory) {
                    entry.lastModified ?: "Folder"
                } else {
                    listOfNotNull(Formatters.formatBytes(entry.sizeBytes), entry.lastModified)
                        .joinToString(" • ")
                }
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!entry.isDirectory) {
                if (entry.isPlayableMedia) {
                    IconButton(onClick = onPlay) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = "Play",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                IconButton(onClick = onSave) {
                    Icon(
                        imageVector = Icons.Default.Download,
                        contentDescription = "Copy to device",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusChip(label: String) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.secondary,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium
        )
    }
}
