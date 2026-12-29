package pl.mzych.noxoairlog.data

import android.content.Context
import android.content.SharedPreferences
import android.icu.util.TimeZone
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * User settings, saved on the phone (SharedPreferences = a small key/value file in app storage).
 *
 * Every value is Compose state: when it changes in Settings, the screens that read it redraw.
 * Defaults are the dashboard's DEFAULT_SETTINGS in app.py. Call [init] once at app start.
 */
/** App colour theme: follow the phone, or force light / dark. */
enum class ThemeMode(val label: String) { SYSTEM("Device"), LIGHT("Light"), DARK("Dark") }

object AppSettings {
    const val DEFAULT_ROOM_M3 = 45.0
    const val DEFAULT_HOME_LAT = 52.1653
    const val DEFAULT_HOME_LON = 21.0903
    const val HOME_FROM_PHONE = "From this phone"
    val DEFAULT_THRESHOLDS = mapOf("pm25" to 15.0, "pm10" to 45.0, "voc" to 4.0, "nox" to 4.0, "hcho" to 0.100)
    val DEFAULT_TEMP_COMFORT = 19.0..24.0
    val DEFAULT_HUM_BAND = 30.0..60.0           // HUM_FLOOR / HUM_CEIL
    private val DEW_COMFORT = 7.0..12.0          // dashboard's default dew-point comfort

    private lateinit var prefs: SharedPreferences

    var themeMode by mutableStateOf(ThemeMode.SYSTEM)
        private set
    /** Material You: colours from the wallpaper; false = the brand night violet. */
    var dynamicColor by mutableStateOf(true)
        private set
    /** Range the Charts tab opens with: "H6", "H24", "D3" or "D7" (ChartRange names). */
    var defaultChartRange by mutableStateOf("H24")
        private set
    /** Air quality index chosen in Settings; null = the one for [homeCountry]. */
    var airScaleChoice by mutableStateOf<AirScale?>(null)
        private set
    /** Air quality index on the Outside tab and in reports. */
    val airScale: AirScale get() = airScaleChoice ?: AirScale.forCountry(homeCountry)
    /** "" = not set up yet (new install). */
    var collectorUrl by mutableStateOf("")
        private set
    /** The flat's location for the Tips tab (set once in Settings; default = the dashboard's OUTDOOR_LAT/LON). */
    var homeLat by mutableStateOf(DEFAULT_HOME_LAT)
        private set
    var homeLon by mutableStateOf(DEFAULT_HOME_LON)
        private set
    /** Name of the home place: "Krakow, Poland", "From this phone", or "" = the default (Warsaw). */
    var homeLabel by mutableStateOf("")
        private set
    /** ISO code of the home's country ("PL"); null = unknown. */
    var homeCountry by mutableStateOf<String?>("PL")
        private set
    val homeIsDefault: Boolean get() = homeLabel.isEmpty()
    var roomVolumeM3 by mutableStateOf(DEFAULT_ROOM_M3)
        private set
    /** false = "I don't know my room's volume": the air-changes estimate is hidden. */
    var roomVolumeKnown by mutableStateOf(true)
        private set
    var thresholds by mutableStateOf(DEFAULT_THRESHOLDS)
        private set
    var tempComfort by mutableStateOf(DEFAULT_TEMP_COMFORT)
        private set
    var humBand by mutableStateOf(DEFAULT_HUM_BAND)
        private set
    /** true once the Welcome Screen was answered (Get started / Skip, or the guide finished). */
    var onboardingSeen by mutableStateOf(false)
        private set
    /** Collector device chosen in the setup guide; null = not chosen yet. */
    var onboardingDevice by mutableStateOf<CollectorDevice?>(null)
        private set
    /** Optional guide steps that were skipped: shown as reminders at the top of Settings until done or dismissed. */
    var pendingSteps by mutableStateOf<Set<String>>(emptySet())
        private set
    /** "Don't show again" ticked on the beta notice. */
    var betaNoticeHidden by mutableStateOf(false)
        private set
    /** "What's changed" opens by itself after an app update; Settings → About has it either way. */
    var showWhatsChanged by mutableStateOf(true)
        private set
    /** Last app version whose "What's changed" was closed; null = never (a new install, or updated from before 1.3). */
    var whatsChangedSeen by mutableStateOf<String?>(null)
        private set
    /** Quick Tiles on Now, in order (max 3); empty by default. */
    var quickTiles by mutableStateOf<List<QuickTile>>(emptyList())
        private set
    /** false = the whole Quick Tiles section is hidden on Now. */
    var quickTilesVisible by mutableStateOf(true)
        private set
    /** Turn Tailscale on when AirLog opens (Tailscale.kt). */
    var tailscaleOnOpen by mutableStateOf(false)
        private set
    /** ...and off again when it closes, if AirLog turned it on. */
    var tailscaleOffOnClose by mutableStateOf(false)
        private set
    /** AirLog turned Tailscale on and has not turned it off yet. Saved: the app may be ended in between. */
    var tailscaleStarted = false
        private set
    /** Demo mode: sample data instead of a collector (data/Demo.kt). */
    var demoMode by mutableStateOf(false)
        private set
    /** A collector is set up, or the demo stands in for one: the data tabs can show something. */
    val collectorSet: Boolean get() = collectorUrl.isNotBlank() || demoMode
    /** Bumped by [resetToDefaults], so text fields know to show the default values again. */
    var resetCount by mutableStateOf(0)
        private set

    fun init(context: Context) {
        prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        themeMode = ThemeMode.entries.firstOrNull { it.name == prefs.getString("theme", null) } ?: ThemeMode.SYSTEM
        dynamicColor = prefs.getBoolean("dynamic_color", true)
        defaultChartRange = prefs.getString("chart_range", null) ?: "H24"
        airScaleChoice = AirScale.fromKey(prefs.getString("air_scale", null))
        collectorUrl = prefs.getString("collector_url", null) ?: ""
        homeLat = prefs.double("home_lat", DEFAULT_HOME_LAT)
        homeLon = prefs.double("home_lon", DEFAULT_HOME_LON)
        // Before town search only the phone's position could be saved (home_from_phone).
        homeLabel = prefs.getString("home_label", null)
            ?: if (prefs.getBoolean("home_from_phone", false)) HOME_FROM_PHONE else ""
        // Homes saved before 2.0 have no country.
        homeCountry = prefs.getString("home_country", null) ?: if (homeIsDefault) "PL" else phoneCountry()
        roomVolumeM3 = prefs.double("room_m3", DEFAULT_ROOM_M3)
        roomVolumeKnown = prefs.getBoolean("room_known", true)
        thresholds = DEFAULT_THRESHOLDS.mapValues { (k, v) -> prefs.double("thr_$k", v) }
        tempComfort = prefs.double("temp_lo", DEFAULT_TEMP_COMFORT.start)..prefs.double("temp_hi", DEFAULT_TEMP_COMFORT.endInclusive)
        humBand = prefs.double("hum_lo", DEFAULT_HUM_BAND.start)..prefs.double("hum_hi", DEFAULT_HUM_BAND.endInclusive)
        // Installs from before the Welcome Screen (they already have an address) never get it later.
        onboardingSeen = prefs.getBoolean("onboarding_seen", false) || collectorUrl.isNotBlank()
        onboardingDevice = CollectorDevice.entries.firstOrNull { it.name == prefs.getString("onboarding_device", null) }
        pendingSteps = prefs.getStringSet("pending_steps", null)?.toSet() ?: emptySet()
        betaNoticeHidden = prefs.getBoolean("beta_notice_hidden", false)
        showWhatsChanged = prefs.getBoolean("show_whats_changed", true)
        whatsChangedSeen = prefs.getString("whats_changed_seen", null)
        quickTiles = parseQuickTiles(prefs.getString("quick_tiles", null))
        quickTilesVisible = prefs.getBoolean("quick_tiles_visible", true)
        tailscaleOnOpen = prefs.getBoolean("tailscale_on_open", false)
        tailscaleOffOnClose = prefs.getBoolean("tailscale_off_on_close", false)
        tailscaleStarted = prefs.getBoolean("tailscale_started", false)
        demoMode = prefs.getBoolean("demo_mode", false)
        outsideDay = prefs.getString("outside_day", null)?.toDoubleOrNull()?.let { it to prefs.getLong("outside_day_at", 0) }
    }

    /** Use [Demo.start] / [Demo.stop]. */
    fun updateDemoMode(on: Boolean) {
        demoMode = on
        prefs.edit().putBoolean("demo_mode", on).apply()
    }

    fun updateTailscaleOnOpen(on: Boolean) {
        tailscaleOnOpen = on
        prefs.edit().putBoolean("tailscale_on_open", on).apply()
    }

    fun updateTailscaleOffOnClose(on: Boolean) {
        tailscaleOffOnClose = on
        prefs.edit().putBoolean("tailscale_off_on_close", on).apply()
    }

    fun updateTailscaleStarted(started: Boolean) {
        tailscaleStarted = started
        prefs.edit().putBoolean("tailscale_started", started).apply()
    }

    fun updateThemeMode(mode: ThemeMode) {
        themeMode = mode
        prefs.edit().putString("theme", mode.name).apply()
    }

    fun updateDynamicColor(on: Boolean) {
        dynamicColor = on
        prefs.edit().putBoolean("dynamic_color", on).apply()
    }

    fun updateDefaultChartRange(key: String) {
        defaultChartRange = key
        prefs.edit().putString("chart_range", key).apply()
    }

    fun updateAirScale(scale: AirScale?) {
        airScaleChoice = scale
        prefs.edit().putString("air_scale", scale?.name).apply()
    }

    /** Country of the phone's time zone: tells where a GPS position is without sending it anywhere. */
    fun phoneCountry(): String? = runCatching { TimeZone.getRegion(TimeZone.getDefault().id) }.getOrNull()

    /** [label] = what Settings shows ("" = the default place). */
    fun updateHomeLocation(lat: Double, lon: Double, label: String, country: String?) {
        homeLat = lat
        homeLon = lon
        homeLabel = label
        homeCountry = country
        prefs.edit().putDouble("home_lat", lat).putDouble("home_lon", lon).putString("home_label", label)
            .putString("home_country", country ?: "")
            .remove("home_from_phone").apply()
        if (label.isNotEmpty()) setStepPending("HOME_LOCATION", false)
    }

    fun setStepPending(id: String, pending: Boolean) {
        pendingSteps = if (pending) pendingSteps + id else pendingSteps - id
        prefs.edit().putStringSet("pending_steps", pendingSteps).apply()
    }

    fun hideBetaNotice() {
        betaNoticeHidden = true
        prefs.edit().putBoolean("beta_notice_hidden", true).apply()
    }

    fun updateShowWhatsChanged(on: Boolean) {
        showWhatsChanged = on
        prefs.edit().putBoolean("show_whats_changed", on).apply()
    }

    fun updateWhatsChangedSeen(version: String) {
        whatsChangedSeen = version
        prefs.edit().putString("whats_changed_seen", version).apply()
    }

    fun resetHomeLocation() = updateHomeLocation(DEFAULT_HOME_LAT, DEFAULT_HOME_LON, label = "", country = "PL")

    fun updateCollectorUrl(url: String) {
        collectorUrl = normalizeCollectorUrl(url)
        prefs.edit().putString("collector_url", collectorUrl).apply()
        if (collectorUrl.isNotBlank() && demoMode) Demo.stop()   // a real collector ends the demo
    }

    fun updateRoomVolume(m3: Double) {
        roomVolumeM3 = m3
        prefs.edit().putDouble("room_m3", m3).apply()
    }

    fun updateRoomVolumeKnown(known: Boolean) {
        roomVolumeKnown = known
        prefs.edit().putBoolean("room_known", known).apply()
    }

    fun updateThreshold(key: String, value: Double) {
        thresholds = thresholds + (key to value)
        prefs.edit().putDouble("thr_$key", value).apply()
    }

    /** The limits from another paired phone, see [limitsStep]. */
    fun adoptThresholds(limits: Map<String, Double>) {
        limits.forEach { (key, value) -> updateThreshold(key, value) }
        resetCount++   // refills the fields in Settings
    }

    fun updateTempComfort(range: ClosedFloatingPointRange<Double>) {
        tempComfort = range
        prefs.edit().putDouble("temp_lo", range.start).putDouble("temp_hi", range.endInclusive).apply()
    }

    fun updateHumBand(range: ClosedFloatingPointRange<Double>) {
        humBand = range
        prefs.edit().putDouble("hum_lo", range.start).putDouble("hum_hi", range.endInclusive).apply()
    }

    fun markOnboardingSeen() {
        onboardingSeen = true
        prefs.edit().putBoolean("onboarding_seen", true).apply()
    }

    /** null = "Computer" tapped but its system not picked yet. */
    fun updateOnboardingDevice(device: CollectorDevice?) {
        onboardingDevice = device
        prefs.edit().putString("onboarding_device", device?.name).apply()
    }

    fun updateQuickTiles(list: List<QuickTile>) {
        quickTiles = list
        prefs.edit().putString("quick_tiles", list.serialize()).apply()
    }

    fun updateQuickTilesVisible(visible: Boolean) {
        quickTilesVisible = visible
        prefs.edit().putBoolean("quick_tiles_visible", visible).apply()
    }

    /** Alert limits, room and comfort back to the defaults; everything else is kept. */
    fun resetToDefaults() {
        prefs.edit()
            .remove("room_m3").remove("room_known").remove("temp_lo").remove("temp_hi").remove("hum_lo").remove("hum_hi")
            .apply { DEFAULT_THRESHOLDS.keys.forEach { remove("thr_$it") } }
            .apply()
        roomVolumeM3 = DEFAULT_ROOM_M3
        roomVolumeKnown = true
        thresholds = DEFAULT_THRESHOLDS
        tempComfort = DEFAULT_TEMP_COMFORT
        humBand = DEFAULT_HUM_BAND
        resetCount++
    }

    /** Average temperature outside over the 24 h after the last forecast; null when that was over a day ago. */
    val outsideDayC: Double? get() = outsideDay?.takeIf { System.currentTimeMillis() / 1000 - it.second < 86_400 }?.first
    private var outsideDay by mutableStateOf<Pair<Double, Long>?>(null)

    /** Saved for the widgets, which are also drawn while the app is closed. */
    fun updateOutsideDay(tempC: Double) {
        val now = System.currentTimeMillis() / 1000
        outsideDay = tempC to now
        prefs.edit().putDouble("outside_day", tempC).putLong("outside_day_at", now).apply()
    }

    /**
     * Healthy humidity at [tempC]: the relative humidity that gives a 7–12 °C dew point, but in the cold only as much as a
     * cold wall takes without mould ([wallHumidityLimit]); kept inside [humBand].
     */
    fun optimalHumidity(tempC: Double, outsideC: Double? = outsideDayC): ClosedFloatingPointRange<Double> {
        fun rh(dew: Double) = 100.0 * vapour(dew) / vapour(tempC)
        val top = minOf(rh(DEW_COMFORT.endInclusive), outsideC?.let { wallHumidityLimit(tempC, it) } ?: 100.0)
            .coerceIn(humBand.start, humBand.endInclusive)
        return rh(DEW_COMFORT.start).coerceIn(humBand.start, top)..top
    }

    // SharedPreferences has no Double: store the number as text.
    private fun SharedPreferences.double(key: String, default: Double) =
        getString(key, null)?.toDoubleOrNull() ?: default

    private fun SharedPreferences.Editor.putDouble(key: String, value: Double) = putString(key, value.toString())
}
