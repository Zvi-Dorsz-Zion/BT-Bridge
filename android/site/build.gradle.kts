plugins {
    id("com.android.application")
}

// The template of "an app from a site": it isn't installed as it is. maker/ takes it, puts in an address, a name, an icon and a
// package name, and signs it. So what is written here in "@@" is looked for there, and has to stay the same in both.
// Plain Java with one library, so it stays small.
android {
    namespace = "com.btbridge.web"
    compileSdk = 36
    buildToolsVersion = "36.1.0"

    defaultConfig {
        applicationId = "com.btbridge.site.template"
        minSdk = 21
        targetSdk = 34
        versionCode = 1
        versionName = "@@version@@"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // Taken off when the app is made, and another one put on
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    lint {
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation(project(":link"))
    // The proxy of this app alone. The same version as in the bridge itself, for the same reason
    implementation("androidx.webkit:webkit:1.14.0")
}
