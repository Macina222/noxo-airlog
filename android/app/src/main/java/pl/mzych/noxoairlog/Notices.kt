package pl.mzych.noxoairlog

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import pl.mzych.noxo.design.DemoBanner
import pl.mzych.noxo.design.NoticeDialog

// Draft text: replace with your own words.
private const val BETA_TEXT =
    "Noxo AirLog is a hobby project made by one person, with help from Claude (the AI). " +
        "This is its first release, so some things may be wrong or break. Expect bugs.\n\n" +
        "Your feedback helps a lot: if something looks off or you have an idea, please tell me — " +
        "and feel free to share the app with others who have this purifier. (or maybe they don't have one, but they want to share their thoughts — the demo version is out, so anyone can try the app without a purifier!)\n\n" +
        "If Uni and my crazy life allows me to do so, I'll expand the app to support more devices and add more features. " +
            "This app will stay free forever, maybe in the future you could buy me a coffee :)\n\n" +
            "For now — Enjoy :3"


/** Shown at app start until "Don't show again" is ticked. [onClose] gets the checkbox state. */
@Composable
fun BetaNoticeDialog(onClose: (dontShowAgain: Boolean) -> Unit) {
    val uri = LocalUriHandler.current
    NoticeDialog(
        title = "First Release — Notice from Author",
        text = BETA_TEXT,
        dontShowAgainLabel = "Don't show again",
        confirmLabel = "OK",
        secondaryLabel = "Send feedback",
        onSecondary = { uri.openUri(FEEDBACK_URL) },
        onClose = onClose,
    )
}

/** Always on top of the tabs and Settings while the demo runs, so sample data is never mistaken for yours. */
@Composable
fun AirLogDemoBanner(onExit: () -> Unit, modifier: Modifier = Modifier) {
    DemoBanner(title = "DEMO MODE", subtitle = "Sample data from a real purifier", exitLabel = "Exit", onExit = onExit, modifier = modifier)
}
