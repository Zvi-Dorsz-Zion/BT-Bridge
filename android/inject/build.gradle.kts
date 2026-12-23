plugins {
    id("com.android.application")
}

// It isn't installed as it is. maker/edit.js takes the code out of it and adds it to another app, so that the internet of that app
// goes through the bridge. The names of the two classes in the manifest are written there too.
// Plain Java with one library, so it stays small, and nothing in it may use resources: the other app has its own.
android {
    namespace = "com.btbridge.inject"
    compileSdk = 36
    buildToolsVersion = "36.1.0"

    defaultConfig {
        applicationId = "com.btbridge.inject"
        minSdk = 21
        targetSdk = 34
        versionCode = 1
        versionName = "1"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    // The certificates of NetFree, the same file as in an app from a site
    sourceSets["main"].assets.srcDir("../site/src/main/res/raw")

    packaging {
        resources {
            excludes += listOf("/kotlin/**", "/META-INF/**")
        }
    }

    lint {
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation(project(":link"))
    // The same as in the site module, for the same reasons
    implementation("androidx.webkit:webkit:1.14.0") {
        exclude(group = "androidx.core")
    }
    implementation("org.jetbrains.kotlin:kotlin-stdlib:2.0.21")
    testImplementation("junit:junit:4.13.2")
}
