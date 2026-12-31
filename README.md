# DVD Reader for Android

An Android app built with **Kotlin** and **Jetpack Compose (Material 3)** that reads external USB DVD/CD optical drives directly over **USB Mass Storage Bulk-Only Transport (BOT)** and **SCSI/MMC** commands — no root required.

## Features

- **USB Optical Drive Support**: Discovers and connects to external USB DVD/CD drives (`USB_CLASS_MASS_STORAGE`, subclasses MMC-5 `2`, SFF-8070i `5`, SCSI transparent `6`, BOT protocol `80`).
- **Disc Control & Metadata**: Shows drive inquiry info (vendor/product/revision), optical media profile (`DVD-ROM`, `DVD-R`, `DVD+R`, `DVD-RW`, `CD-ROM`, etc.), disc label, capacity, sector geometry, and supports **Eject** / **Close Tray** / **Reload**.
- **ISO 9660, Joliet & UDF Filesystems**: Pure Kotlin read-only parsers with automatic UDF-first mounting and Joliet UTF-16BE filename support, plus multi-extent file handling.
- **File Browser & Copy**: Browse folders with breadcrumbs and copy any file off the disc using Android's Storage Access Framework (`CreateDocument`).
- **Export / Rip to `.ISO`**: Dump the entire optical disc to a local `.iso` image file with live progress and cancellation support.
- **Open Local `.ISO` Images**: Mount and browse previously ripped `.iso` files without needing a physical drive plugged in.
- **In-App Media3 DVD Player**: Streams unencrypted `VIDEO_TS` DVD titles (automatically grouping `VTS_XX_1..N.VOB` segments) as well as `.MP4`, `.MKV`, `.VOB`, `.MPG`, and audio files directly from the USB drive using a custom seekable `DataSource` with a 128 KB read-ahead buffer.

## Architecture

```
com.example.dvdreader/
├── usb/
│   ├── BlockDevice.kt         # Random-access sector device abstraction
│   ├── UsbBotTransport.kt     # USB Mass Storage Bulk-Only Transport (CBW/CSW)
│   ├── ScsiDvdDrive.kt        # SCSI/MMC commands (INQUIRY, READ CAPACITY, READ(10), EJECT)
│   └── UsbDeviceHelper.kt     # USB optical drive discovery helpers
├── fs/
│   ├── DiscFileSystem.kt      # Common FS interface & UDF-first auto-mounter
│   ├── Iso9660FileSystem.kt   # ISO 9660 + Joliet (UTF-16BE) reader
│   ├── UdfFileSystem.kt       # ECMA-167 / OSTA UDF reader
│   ├── FileBlockDevice.kt     # BlockDevice backed by a local .iso file
│   └── DiscOperations.kt      # Coroutine file copy & full-disc ISO export
├── player/
│   ├── DiscDataSource.kt      # Custom Media3 DataSource with 128 KB read-ahead cache
│   └── DvdTitleDetector.kt    # VIDEO_TS/VTS_XX_Y.VOB title grouper
└── ui/
    ├── DvdTheme.kt            # Material 3 dark theme
    ├── Formatters.kt          # Byte size & percentage formatters
    ├── DvdViewModel.kt        # State management & USB/disc lifecycle
    ├── DvdPlayerScreen.kt     # Full-screen ExoPlayer Compose screen
    └── DvdReaderApp.kt        # Connection, Drive overview, & File browser UI
```

## Hardware & Playback Notes

- **Power**: External optical drives draw significantly more current than USB flash drives. If your Android device cannot spin up the drive reliably, use a **powered USB hub** or USB Y-cable.
- **DRM**: Commercial DVD-Video discs encrypted with CSS DRM cannot be decrypted with standard Android APIs alone; unencrypted DVDs, home-burned discs, and data DVDs are supported directly.

## Build

Requires Android SDK 35 and JDK 17+.

```bash
gradle testDebugUnitTest assembleDebug
```
