plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("com.lagradost.cloudstream3.gradle")
}

android {
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
    namespace = "com.otakudesu.digital"
    compileSdk = 35
    defaultConfig {
        minSdk = 21
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_1_8)
    }
}

cloudstream {
    language = "id"
    description = "Provider OtakuDesu Digital: katalog, pencarian, movie, detail anime, episode, dan player dari tautan embed publik."
    authors = listOf("Basith919")
    status = 2
    tvTypes = listOf("Anime", "Movie")
    iconUrl = ""
    setRepo("https://github.com/Basith919/Cloudstreamque")
}

dependencies {
    implementation("com.github.recloudstream.cloudstream:library:-SNAPSHOT")
    implementation("com.github.Blatzar:NiceHttp:0.4.11")
    implementation("org.jspecify:jspecify:1.0.0")
    implementation("org.jsoup:jsoup:1.18.3")
}
