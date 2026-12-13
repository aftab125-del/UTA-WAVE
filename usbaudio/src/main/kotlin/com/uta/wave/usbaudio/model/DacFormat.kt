package com.uta.wave.usbaudio.model

/** Audio streaming format exposed by a DAC alternate setting. */
data class DacFormat(
    val interfaceNumber: Int,
    val altSetting: Int,
    val endpointAddress: Int,
    val syncEndpointAddress: Int? = null,
    val bitDepth: Int,
    val subslotBytes: Int,
    val channels: Int,
    val sampleRates: List<Int>
)
