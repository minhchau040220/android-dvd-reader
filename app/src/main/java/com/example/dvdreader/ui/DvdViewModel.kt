package com.example.dvdreader.ui

import android.app.Application
import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.dvdreader.fs.DiscFileEntry
import com.example.dvdreader.fs.DiscFileSystem
import com.example.dvdreader.fs.DiscOperations
import com.example.dvdreader.fs.DiscVolumeInfo
import com.example.dvdreader.fs.FileBlockDevice
import com.example.dvdreader.player.DvdTitleDetector
import com.example.dvdreader.player.PlayableDvdMedia
import com.example.dvdreader.usb.BlockDevice
import com.example.dvdreader.usb.DriveInquiry
import com.example.dvdreader.usb.ScsiDvdDrive
import com.example.dvdreader.usb.UsbDeviceHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream

data class TransferState(
    val title: String,
    val bytesDone: Long,
    val totalBytes: Long,
    val isIsoExport: Boolean
) {
    val progressFraction: Float
        get() = if (totalBytes > 0) (bytesDone.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

enum class ConnectionMode {
    DISCONNECTED,
    CONNECTING,
    USB_DRIVE_NO_MEDIA,
    MOUNTED_USB,
    MOUNTED_ISO
}

data class DvdUiState(
    val connectionMode: ConnectionMode = ConnectionMode.DISCONNECTED,
    val candidateDevices: List<UsbDevice> = emptyList(),
    val connectedUsbDeviceName: String? = null,
    val driveInquiry: DriveInquiry? = null,
    val mediaProfile: String? = null,
    val volumeInfo: DiscVolumeInfo? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val currentPath: String = "/",
    val entries: List<DiscFileEntry> = emptyList(),
    val isLoadingDirectory: Boolean = false,
    val dvdTitles: List<PlayableDvdMedia> = emptyList(),
    val activePlayback: PlayableDvdMedia? = null,
    val transfer: TransferState? = null,
    val toastMessage: String? = null
)

class DvdViewModel(application: Application) : AndroidViewModel(application) {

    private val usbManager: UsbManager =
        application.getSystemService(Context.USB_SERVICE) as UsbManager

    private val _uiState = MutableStateFlow(DvdUiState())
    val uiState: StateFlow<DvdUiState> = _uiState.asStateFlow()

    private var activeBlockDevice: BlockDevice? = null
    private var activeScsiDrive: ScsiDvdDrive? = null
    private var activeFileSystem: DiscFileSystem? = null
    private var transferJob: Job? = null
    private var tempIsoFile: File? = null

    val currentFileSystem: DiscFileSystem?
        get() = activeFileSystem

    init {
        refreshUsbDevices()
    }

    fun refreshUsbDevices() {
        val drives = UsbDeviceHelper.findCandidateDrives(usbManager)
        _uiState.update { it.copy(candidateDevices = drives) }
    }

    fun hasPermission(device: UsbDevice): Boolean = usbManager.hasPermission(device)

    fun openUsbDrive(device: UsbDevice) {
        viewModelScope.launch {
            closeCurrentConnection()
            _uiState.update {
                it.copy(
                    connectionMode = ConnectionMode.CONNECTING,
                    connectedUsbDeviceName = UsbDeviceHelper.describeDevice(device),
                    statusMessage = "Connecting to USB optical drive...",
                    errorMessage = null
                )
            }

            try {
                val (drive, inquiry, profile) = withContext(Dispatchers.IO) {
                    val conn = usbManager.openDevice(device)
                        ?: throw IllegalStateException("USB permission denied or failed to open device.")
                    val scsi = ScsiDvdDrive.open(device, conn)
                    val inq = scsi.inquiry()
                    val prof = scsi.getMediaProfileName()
                    Triple(scsi, inq, prof)
                }

                activeScsiDrive = drive
                activeBlockDevice = drive
                _uiState.update {
                    it.copy(
                        driveInquiry = inquiry,
                        mediaProfile = profile,
                        statusMessage = "Checking disc readiness..."
                    )
                }
                mountCurrentScsiDisc()
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        connectionMode = ConnectionMode.DISCONNECTED,
                        statusMessage = null,
                        errorMessage = e.message ?: "Failed to initialize USB DVD drive."
                    )
                }
            }
        }
    }

    fun reloadDisc() {
        if (activeScsiDrive == null) {
            refreshUsbDevices()
            return
        }
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    connectionMode = ConnectionMode.CONNECTING,
                    statusMessage = "Reloading disc...",
                    errorMessage = null,
                    activePlayback = null
                )
            }
            mountCurrentScsiDisc()
        }
    }

    private suspend fun mountCurrentScsiDisc() {
        val drive = activeScsiDrive ?: return
        try {
            val result = withContext(Dispatchers.IO) {
                // Retry TEST UNIT READY while disc is spinning up
                var lastSense = drive.testUnitReady()
                var attempts = 0
                while (lastSense != null && (lastSense.isBecomingReady || lastSense.isUnitAttention) && attempts < 6) {
                    delay(1200)
                    lastSense = drive.testUnitReady()
                    attempts++
                }
                if (lastSense != null) {
                    return@withContext Result.failure<Triple<DiscFileSystem, List<PlayableDvdMedia>, String>>(
                        IllegalStateException(lastSense.message)
                    )
                }

                val profile = drive.getMediaProfileName()
                drive.readCapacity()
                val fs = DiscFileSystem.mount(drive)
                val titles = DvdTitleDetector.detectTitles(fs)
                Result.success(Triple(fs, titles, profile))
            }

            result.onSuccess { (fs, titles, profile) ->
                activeFileSystem = fs
                _uiState.update {
                    it.copy(
                        connectionMode = ConnectionMode.MOUNTED_USB,
                        mediaProfile = profile,
                        volumeInfo = fs.volumeInfo,
                        dvdTitles = titles,
                        currentPath = "/",
                        statusMessage = null,
                        errorMessage = null
                    )
                }
                loadDirectory("/")
            }.onFailure { err ->
                activeFileSystem = null
                _uiState.update {
                    it.copy(
                        connectionMode = ConnectionMode.USB_DRIVE_NO_MEDIA,
                        volumeInfo = null,
                        entries = emptyList(),
                        dvdTitles = emptyList(),
                        statusMessage = err.message ?: "No readable disc found.",
                        errorMessage = null
                    )
                }
            }
        } catch (e: Exception) {
            activeFileSystem = null
            _uiState.update {
                it.copy(
                    connectionMode = ConnectionMode.USB_DRIVE_NO_MEDIA,
                    volumeInfo = null,
                    entries = emptyList(),
                    dvdTitles = emptyList(),
                    statusMessage = null,
                    errorMessage = e.message ?: "Could not read disc."
                )
            }
        }
    }

    /**
     * Opens a local .iso image selected via SAF so users can browse and play ripped DVDs.
     */
    fun openLocalIso(uri: Uri) {
        viewModelScope.launch {
            closeCurrentConnection()
            _uiState.update {
                it.copy(
                    connectionMode = ConnectionMode.CONNECTING,
                    statusMessage = "Opening ISO image...",
                    errorMessage = null
                )
            }
            try {
                val (blockDev, fs, titles, fileName) = withContext(Dispatchers.IO) {
                    val cacheFile = File(getApplication<Application>().cacheDir, "opened_disc.iso")
                    tempIsoFile = cacheFile
                    getApplication<Application>().contentResolver.openInputStream(uri)?.use { input ->
                        cacheFile.outputStream().use { out -> input.copyTo(out) }
                    } ?: throw IllegalStateException("Cannot open selected ISO file.")

                    val bd = FileBlockDevice(cacheFile)
                    val mounted = DiscFileSystem.mount(bd)
                    val detected = DvdTitleDetector.detectTitles(mounted)
                    val label = uri.lastPathSegment?.substringAfterLast('/') ?: mounted.volumeInfo.label
                    arrayOf(bd, mounted, detected, label)
                }
                @Suppress("UNCHECKED_CAST")
                val bd = blockDev as BlockDevice
                val mounted = fs as DiscFileSystem
                @Suppress("UNCHECKED_CAST")
                val detected = titles as List<PlayableDvdMedia>
                val label = fileName as String

                activeBlockDevice = bd
                activeFileSystem = mounted
                _uiState.update {
                    it.copy(
                        connectionMode = ConnectionMode.MOUNTED_ISO,
                        connectedUsbDeviceName = "Local ISO ($label)",
                        driveInquiry = null,
                        mediaProfile = "ISO Image",
                        volumeInfo = mounted.volumeInfo,
                        dvdTitles = detected,
                        currentPath = "/",
                        statusMessage = null,
                        errorMessage = null
                    )
                }
                loadDirectory("/")
            } catch (e: Exception) {
                closeCurrentConnection()
                _uiState.update {
                    it.copy(
                        connectionMode = ConnectionMode.DISCONNECTED,
                        statusMessage = null,
                        errorMessage = e.message ?: "Failed to mount ISO image."
                    )
                }
            }
        }
    }

    fun loadDirectory(path: String) {
        val fs = activeFileSystem ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingDirectory = true, errorMessage = null) }
            try {
                val list = withContext(Dispatchers.IO) { fs.listDirectory(path) }
                _uiState.update {
                    it.copy(
                        currentPath = path,
                        entries = list,
                        isLoadingDirectory = false
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoadingDirectory = false,
                        errorMessage = "Failed to read folder $path: ${e.message}"
                    )
                }
            }
        }
    }

    fun navigateUp() {
        val current = _uiState.value.currentPath
        if (current == "/") return
        val parent = current.substringBeforeLast('/').ifEmpty { "/" }
        loadDirectory(parent)
    }

    fun playFile(entry: DiscFileEntry) {
        _uiState.update { it.copy(activePlayback = DvdTitleDetector.fromSingleFile(entry)) }
    }

    fun playTitle(media: PlayableDvdMedia) {
        _uiState.update { it.copy(activePlayback = media) }
    }

    fun closePlayer() {
        _uiState.update { it.copy(activePlayback = null) }
    }

    fun ejectTray() {
        val drive = activeScsiDrive ?: return
        viewModelScope.launch {
            try {
                _uiState.update { it.copy(activePlayback = null, statusMessage = "Ejecting tray...") }
                withContext(Dispatchers.IO) { drive.eject() }
                activeFileSystem = null
                _uiState.update {
                    it.copy(
                        connectionMode = ConnectionMode.USB_DRIVE_NO_MEDIA,
                        volumeInfo = null,
                        entries = emptyList(),
                        dvdTitles = emptyList(),
                        statusMessage = "Tray ejected",
                        toastMessage = "DVD tray ejected"
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        statusMessage = null,
                        toastMessage = "Eject failed: ${e.message}"
                    )
                }
            }
        }
    }

    fun closeTray() {
        val drive = activeScsiDrive ?: return
        viewModelScope.launch {
            try {
                _uiState.update { it.copy(statusMessage = "Closing tray...") }
                withContext(Dispatchers.IO) { drive.closeTray() }
                delay(1500)
                mountCurrentScsiDisc()
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        statusMessage = null,
                        toastMessage = "Close tray failed: ${e.message}"
                    )
                }
            }
        }
    }

    fun copyFileToStream(entry: DiscFileEntry, outputStream: OutputStream) {
        val fs = activeFileSystem ?: return
        transferJob?.cancel()
        transferJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    transfer = TransferState(
                        title = "Copying ${entry.name}",
                        bytesDone = 0L,
                        totalBytes = entry.sizeBytes,
                        isIsoExport = false
                    )
                )
            }
            try {
                DiscOperations.copyFile(fs, entry, outputStream) { done, total ->
                    _uiState.update { state ->
                        state.copy(transfer = state.transfer?.copy(bytesDone = done, totalBytes = total))
                    }
                }
                _uiState.update {
                    it.copy(
                        transfer = null,
                        toastMessage = "Saved ${entry.name}"
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        transfer = null,
                        toastMessage = "Copy cancelled or failed: ${e.message}"
                    )
                }
            }
        }
    }

    fun exportDiscToIso(outputStream: OutputStream) {
        val dev = activeBlockDevice ?: return
        val label = _uiState.value.volumeInfo?.label ?: "disc"
        transferJob?.cancel()
        transferJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    transfer = TransferState(
                        title = "Exporting $label.iso",
                        bytesDone = 0L,
                        totalBytes = dev.totalSizeBytes,
                        isIsoExport = true
                    )
                )
            }
            try {
                DiscOperations.exportToIso(dev, outputStream) { done, total ->
                    _uiState.update { state ->
                        state.copy(transfer = state.transfer?.copy(bytesDone = done, totalBytes = total))
                    }
                }
                _uiState.update {
                    it.copy(
                        transfer = null,
                        toastMessage = "ISO export complete!"
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        transfer = null,
                        toastMessage = "ISO export cancelled or failed: ${e.message}"
                    )
                }
            }
        }
    }

    fun cancelTransfer() {
        transferJob?.cancel()
        transferJob = null
        _uiState.update { it.copy(transfer = null, toastMessage = "Transfer cancelled") }
    }

    fun consumeToast() {
        _uiState.update { it.copy(toastMessage = null) }
    }

    fun onUsbDeviceDetached(device: UsbDevice) {
        refreshUsbDevices()
        if (_uiState.value.connectionMode == ConnectionMode.MOUNTED_USB ||
            _uiState.value.connectionMode == ConnectionMode.USB_DRIVE_NO_MEDIA
        ) {
            closeCurrentConnection()
            _uiState.update {
                it.copy(
                    connectionMode = ConnectionMode.DISCONNECTED,
                    connectedUsbDeviceName = null,
                    driveInquiry = null,
                    mediaProfile = null,
                    volumeInfo = null,
                    entries = emptyList(),
                    dvdTitles = emptyList(),
                    activePlayback = null,
                    statusMessage = null,
                    toastMessage = "USB drive disconnected (${device.productName ?: "Optical Drive"})"
                )
            }
        }
    }

    fun closeCurrentConnection() {
        transferJob?.cancel()
        transferJob = null
        activeFileSystem = null
        try {
            activeBlockDevice?.close()
        } catch (_: Exception) {
        }
        activeBlockDevice = null
        activeScsiDrive = null
        tempIsoFile?.delete()
        tempIsoFile = null
    }

    override fun onCleared() {
        super.onCleared()
        closeCurrentConnection()
    }
}
