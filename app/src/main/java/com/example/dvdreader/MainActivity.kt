package com.example.dvdreader

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.example.dvdreader.fs.DiscFileEntry
import com.example.dvdreader.ui.DvdReaderApp
import com.example.dvdreader.ui.DvdReaderTheme
import com.example.dvdreader.ui.DvdViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: DvdViewModel by viewModels()
    private lateinit var usbManager: UsbManager

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    val device = intent.parcelableExtraCompat<UsbDevice>(UsbManager.EXTRA_DEVICE)
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    if (device != null && granted) {
                        viewModel.openUsbDrive(device)
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    viewModel.refreshUsbDevices()
                    intent.parcelableExtraCompat<UsbDevice>(UsbManager.EXTRA_DEVICE)?.let { device ->
                        requestPermissionAndOpen(device)
                    }
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    intent.parcelableExtraCompat<UsbDevice>(UsbManager.EXTRA_DEVICE)?.let { device ->
                        viewModel.onUsbDeviceDetached(device)
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        usbManager = getSystemService(Context.USB_SERVICE) as UsbManager

        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(
            this,
            usbReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        // Handle cold launch via USB_DEVICE_ATTACHED intent
        if (intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            intent.parcelableExtraCompat<UsbDevice>(UsbManager.EXTRA_DEVICE)?.let { device ->
                requestPermissionAndOpen(device)
            }
        }

        setContent {
            DvdReaderTheme {
                val state by viewModel.uiState.collectAsState()
                var pendingSaveEntry by remember { mutableStateOf<DiscFileEntry?>(null) }

                val createFileLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.CreateDocument("*/*")
                ) { uri ->
                    val entry = pendingSaveEntry
                    pendingSaveEntry = null
                    if (uri != null && entry != null) {
                        contentResolver.openOutputStream(uri)?.let { out ->
                            viewModel.copyFileToStream(entry, out)
                        }
                    }
                }

                val createIsoLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.CreateDocument("application/x-iso9660-image")
                ) { uri ->
                    if (uri != null) {
                        contentResolver.openOutputStream(uri)?.let { out ->
                            viewModel.exportDiscToIso(out)
                        }
                    }
                }

                val openIsoLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocument()
                ) { uri ->
                    if (uri != null) {
                        viewModel.openLocalIso(uri)
                    }
                }

                DvdReaderApp(
                    state = state,
                    fileSystem = viewModel.currentFileSystem,
                    onRefreshUsb = { viewModel.refreshUsbDevices() },
                    onConnectUsb = { device -> requestPermissionAndOpen(device) },
                    onOpenLocalIso = {
                        openIsoLauncher.launch(arrayOf("*/*"))
                    },
                    onReloadDisc = { viewModel.reloadDisc() },
                    onEjectTray = { viewModel.ejectTray() },
                    onCloseTray = { viewModel.closeTray() },
                    onExportIso = {
                        val safeName = (state.volumeInfo?.label ?: "dvd_disc")
                            .replace(Regex("[^A-Za-z0-9._-]"), "_")
                        createIsoLauncher.launch("$safeName.iso")
                    },
                    onOpenDirectory = { path -> viewModel.loadDirectory(path) },
                    onNavigateUp = { viewModel.navigateUp() },
                    onSaveFile = { entry ->
                        pendingSaveEntry = entry
                        createFileLauncher.launch(entry.name)
                    },
                    onPlayFile = { entry -> viewModel.playFile(entry) },
                    onPlayTitle = { title -> viewModel.playTitle(title) },
                    onClosePlayer = { viewModel.closePlayer() },
                    onCancelTransfer = { viewModel.cancelTransfer() },
                    onToastShown = { viewModel.consumeToast() }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            intent.parcelableExtraCompat<UsbDevice>(UsbManager.EXTRA_DEVICE)?.let { device ->
                requestPermissionAndOpen(device)
            }
        }
    }

    private fun requestPermissionAndOpen(device: UsbDevice) {
        if (viewModel.hasPermission(device)) {
            viewModel.openUsbDrive(device)
        } else {
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE
            } else {
                0
            }
            val permissionIntent = PendingIntent.getBroadcast(
                this,
                0,
                Intent(ACTION_USB_PERMISSION).setPackage(packageName),
                flags
            )
            usbManager.requestPermission(device, permissionIntent)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(usbReceiver)
        } catch (_: Exception) {
        }
    }

    private inline fun <reified T : android.os.Parcelable> Intent.parcelableExtraCompat(key: String): T? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(key, T::class.java)
        } else {
            @Suppress("DEPRECATION")
            getParcelableExtra(key)
        }
    }

    companion object {
        private const val ACTION_USB_PERMISSION = "com.example.dvdreader.USB_PERMISSION"
    }
}
