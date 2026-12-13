package com.uta.wave.player.dsp

enum class EqFilterType(val shortName: String, val displayName: String) {
    PK("PK", "Peaking"),
    LSC("LSC", "Low Shelf"),
    HSC("HSC", "High Shelf"),
    LPQ("LPQ", "Low Pass"),
    HPQ("HPQ", "High Pass")
}

data class ParametricEqBand(
    val filterType: EqFilterType = EqFilterType.PK,
    val frequency: Double,
    val gain: Double,
    val q: Double = 1.41,
    val enabled: Boolean = true
)

data class ParametricEqProfile(
    val id: String = "custom",
    val name: String = "Custom Parametric",
    val preamp: Double = 0.0,
    val bands: List<ParametricEqBand> = defaultStarterBands(),
    val metadata: Map<String, String> = emptyMap()
) {
    companion object {
        const val MAX_BANDS = 20

        fun defaultStarterBands(): List<ParametricEqBand> = listOf(
            ParametricEqBand(EqFilterType.LSC, frequency = 85.0, gain = 0.0, q = 0.71),
            ParametricEqBand(EqFilterType.PK, frequency = 250.0, gain = 0.0, q = 1.41),
            ParametricEqBand(EqFilterType.PK, frequency = 1000.0, gain = 0.0, q = 1.41),
            ParametricEqBand(EqFilterType.PK, frequency = 4000.0, gain = 0.0, q = 1.41),
            ParametricEqBand(EqFilterType.HSC, frequency = 10000.0, gain = 0.0, q = 0.71)
        )
    }
}
