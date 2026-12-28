package pl.mzych.noxoairlog.data

import kotlin.math.floor

/** One class of an air quality index. [name] is shown alone, [label] in legends. */
data class AirLevel(val label: String, val color: String, val meaning: String) {
    val name get() = label.substringAfter("· ")
}

/**
 * The air quality index used on the Outside tab and in reports: the home country's, unless one is chosen in Settings → General.
 * [cutoffs]: class = first edge the value is ≤ to. [whiteTextFrom]: first class whose colour needs white text.
 */
enum class AirScale(
    val shortLabel: String,
    val longLabel: String,
    val levels: List<AirLevel>,
    private val cutoffs: Map<String, List<Double>>,
    val whiteTextFrom: Int,
) {
    /** Polish index; VOC, NO₂ and HCHO edges are the app's own, from the old dashboard. */
    IJP(
        "IJP", "Polish index (IJP)",
        listOf(
            AirLevel("0 · Very good", "#16A34A", "Ideal air — no restrictions for anyone."),
            AirLevel("1 · Good", "#22C55E", "Satisfactory — fine for everyone."),
            AirLevel("2 · Moderate", "#EAB308", "Acceptable; very sensitive people may notice it."),
            AirLevel("3 · Sufficient", "#F59E0B", "Sensitive groups should limit exposure."),
            AirLevel("4 · Bad", "#F97316", "Health effects likely — raise purification."),
            AirLevel("5 · Very bad", "#EF4444", "Serious risk — run the purifier at high speed."),
            AirLevel("6 · Hazardous", "#7E22CE", "Emergency — find the source and ventilate."),
        ),
        mapOf(
            "pm25" to listOf(13.0, 35.0, 55.0, 75.0, 110.0, 250.0),
            "pm10" to listOf(20.0, 50.0, 80.0, 110.0, 150.0, 350.0),
            "voc" to listOf(2.0, 4.0, 5.5, 7.0, 8.5, 9.5),
            "nox" to listOf(2.0, 4.0, 5.5, 7.0, 8.5, 9.5),
            "hcho" to listOf(0.050, 0.098, 0.170, 0.246, 0.370, 0.491),
        ),
        whiteTextFrom = 5,
    ),

    /** European Air Quality Index, EEA bands revised in 2024 (hourly values). PM only: Dyson's NO₂ is not in µg/m³. */
    EUROPEAN(
        "European", "European index",
        listOf(
            AirLevel("Good", "#50F0E6", "Fine for everyone."),
            AirLevel("Fair", "#50CCAA", "Fine for almost everyone."),
            AirLevel("Moderate", "#F0E641", "Sensitive people may notice it."),
            AirLevel("Poor", "#FF5050", "Sensitive groups should limit exposure — raise purification."),
            AirLevel("Very poor", "#960032", "Health effects likely — run the purifier at high speed."),
            AirLevel("Extremely poor", "#7D2181", "Serious risk — find the source."),
        ),
        mapOf(
            "pm25" to listOf(5.0, 15.0, 50.0, 90.0, 140.0),
            "pm10" to listOf(15.0, 45.0, 120.0, 195.0, 270.0),
        ),
        whiteTextFrom = 4,
    ),

    /** US EPA index, breakpoints in force since May 2024. Made for 24 h averages. PM only, as above. */
    US(
        "US AQI", "US index (AQI)",
        listOf(
            AirLevel("Good", "#00E400", "Fine for everyone."),
            AirLevel("Moderate", "#FFFF00", "Acceptable; very sensitive people may notice it."),
            AirLevel("Unhealthy for sensitive groups", "#FF7E00", "Sensitive groups should limit exposure."),
            AirLevel("Unhealthy", "#FF0000", "Health effects likely — raise purification."),
            AirLevel("Very unhealthy", "#8F3F97", "Serious risk — run the purifier at high speed."),
            AirLevel("Hazardous", "#7E0023", "Emergency — find the source."),
        ),
        mapOf(
            "pm25" to listOf(9.0, 35.4, 55.4, 125.4, 225.4),
            "pm10" to listOf(54.0, 154.0, 254.0, 354.0, 424.0),
        ),
        whiteTextFrom = 4,
    );

    /** Class index of one pollutant's value; null when this scale has no bands for it. */
    fun classOf(key: String, value: Double): Int? {
        val edges = cutoffs[key] ?: return null
        // The EPA cuts values to the precision of its table first: PM2.5 to 0.1, PM10 to 1.
        val v = when {
            this != US -> value
            key == "pm25" -> floor(value * 10 + 1e-6) / 10
            else -> floor(value)
        }
        return edges.indexOfFirst { v <= it }.let { if (it < 0) edges.size else it }
    }

    /** Class of a reading = its worst pollutant. */
    fun classOf(r: Reading): Int? {
        var worst: Int? = null
        for (k in cutoffs.keys) {
            val c = r.value(k)?.let { classOf(k, it) } ?: continue
            if (worst == null || c > worst) worst = c
        }
        return worst
    }

    fun pm25Level(v: Double): AirLevel = levels[classOf("pm25", v)!!]

    companion object {
        fun fromKey(key: String?) = entries.firstOrNull { it.name == key }

        /** The index for a home in [code] (ISO, "PL"): the European one where neither Poland's nor the US one applies. */
        fun forCountry(code: String?) = when (code) {
            "PL" -> IJP
            "US", "PR", "VI", "GU", "AS", "MP" -> US   // the territories have their own codes
            else -> EUROPEAN
        }
    }
}
