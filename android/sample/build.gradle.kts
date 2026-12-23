plugins {
    id("com.android.application")
}

// An example of an app that works through the bridge: "הוראות לאפליקציות דרך הגשר.md".
android {
    namespace = "com.btbridge.sample"
    compileSdk = 36
    buildToolsVersion = "36.1.0"

    defaultConfig {
        applicationId = "com.btbridge.sample"
        minSdk = 19
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    buildTypes {
        release {
            // Only an example, so the key that every developer has is enough
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    lint {
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation(project(":link"))
}
