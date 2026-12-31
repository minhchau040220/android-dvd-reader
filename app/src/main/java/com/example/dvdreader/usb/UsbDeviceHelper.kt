package com.example.dvdreader.usb

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager

object UsbDeviceHelper {

    fun findCandidateDrives(usbManager: UsbManager): List<UsbDevice> {
        return usbManager.deviceList.values.filter { device ->
            UsbBotTransport.findMassStorageInterface(device) != null
        }
    }

    fun describeDevice(device: UsbDevice): String {
        val name = device.productName ?: "USB Optical Drive"
        val vendor = device.manufacturerName ?: "VID:${device.vendorId.toString(16).uppercase()}"
        return "$vendor $name"
    }
}
