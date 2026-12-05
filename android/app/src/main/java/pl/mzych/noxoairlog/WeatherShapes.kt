package pl.mzych.noxoairlog

/** The kind of weather now, from the WMO code (picks the weather icon). */
enum class SkyShape { SUN, CLOUD, RAIN, SNOW, STORM }

/** WMO weather code → shape: clear = sun, cloud/fog = cloud, rain = drop, snow = flower, storm = burst. */
fun skyShapeFor(weatherCode: Int?): SkyShape = when (weatherCode) {
    0, 1 -> SkyShape.SUN
    in 51..67, in 80..82 -> SkyShape.RAIN
    in 71..77, 85, 86 -> SkyShape.SNOW
    in 95..99 -> SkyShape.STORM
    else -> SkyShape.CLOUD          // 2, 3, 45, 48 and unknown
}
