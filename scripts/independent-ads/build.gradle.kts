plugins {
    id("com.android.library") version "9.2.1"
}

android {
    namespace = "com.hebi.ads.preview"
    compileSdk = 36
    defaultConfig {
        minSdk = 29
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    debugImplementation("com.google.android.gms:play-services-ads:25.5.0")
    debugImplementation("com.google.android.ump:user-messaging-platform:4.0.0")
    debugImplementation("androidx.activity:activity:1.13.0")
    testImplementation("junit:junit:4.13.2")
}
