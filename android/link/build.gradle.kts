plugins {
    id("com.android.library")
}

// The small library that other apps on the phone use to work through the bridge. Plain Java without any dependency,
// from Android 4.4. See "הוראות לאפליקציות דרך הגשר.md".
android {
    namespace = "com.btbridge.link"
    compileSdk = 36
    buildToolsVersion = "36.1.0"

    defaultConfig {
        minSdk = 19
    }

    buildFeatures {
        aidl = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
}
