plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "pl.mzych.noxoairlog"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "pl.mzych.noxoairlog"
        minSdk = 31
        targetSdk = 37
        versionCode = 4
        versionName = "1.2.1"
    }

    buildTypes {
        release {
            optimization {
                enable = true
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.work.runtime)
    testImplementation(libs.junit)
    testImplementation(libs.org.json)  // real org.json for JVM tests (Android only ships a stub there)
}
// The app follows the phone's time zone and number format; the tests expect Warsaw times and "11.9", not "11,9".
tasks.withType<Test>().configureEach {
    systemProperty("user.timezone", "Europe/Warsaw")
    systemProperty("user.language", "en")
    systemProperty("user.country", "US")
}
