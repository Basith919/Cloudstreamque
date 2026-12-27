plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("com.lagradost.cloudstream3.gradle")
}

android {
    namespace = "com.kuramaanime"
    compileSdk = 35
    defaultConfig {
        minSdk = 21
    }
}

cloudstream {
    language = "id"
    description = "Katalog publik KuramaAnime. Pemutaran media belum diaktifkan."
    authors = listOf("Basith919")
    status = 2
    tvTypes = listOf("Anime")
    iconUrl = ""
}

dependencies {
    compileOnly("com.lagradost:cloudstream3:pre-release")
    implementation("org.jsoup:jsoup:1.18.3")
}
