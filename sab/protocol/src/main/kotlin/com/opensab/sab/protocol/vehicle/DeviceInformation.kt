// SPDX-License-Identifier: GPL-3.0-or-later
// With an additional permission under section 7 for the Apple App Store: see APP-STORE-PERMISSION.md

package com.opensab.sab.protocol.vehicle

/**
 * Metadata read from standard BLE Device Information Service (DIS 0x180A).
 */
data class DeviceInformation(
    val manufacturerName: String? = null,
    val modelNumber: String? = null,
    val serialNumber: String? = null,
    val hardwareRevision: String? = null,
    val firmwareRevision: String? = null,
    val softwareRevision: String? = null
) {
    override fun toString(): String =
        "DeviceInformation(manufacturer=$manufacturerName, model=$modelNumber, hardware=$hardwareRevision, " +
            "firmware=$firmwareRevision, software=$softwareRevision)"
}
