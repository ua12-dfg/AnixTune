plugins {
    id("com.android.library")
}

android {
    namespace = "moe.rukamori.archivetune.morideobfuscator"
    compileSdk = 37
    defaultConfig { minSdk = 26 }
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    api("com.squareup.okhttp3:okhttp:5.1.0")
    implementation("io.github.dokar3:quickjs-kt:1.0.18")
}
