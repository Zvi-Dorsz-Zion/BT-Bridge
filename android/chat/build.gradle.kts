import java.util.Properties

plugins {
    id("com.android.application")
}

// "גשר צ'אט": גוגל צ'אט דרך גשר בלוטוס. המסכים מבוססים על ביטיצ'אט מאת DHOC979 (https://github.com/Xnet2/btchat), באישורו.
android {
    namespace = "com.btbridge.chat"
    compileSdk = 36
    buildToolsVersion = "36.1.0"

    defaultConfig {
        applicationId = "com.btbridge.chat"
        minSdk = 19
        targetSdk = 34
        // בכל גרסה חדשה להגדיל את versionCode, אחרת הטלפון לא יתקין עדכון
        versionCode = 2
        versionName = "0.2.0"
    }

    // אותה חתימה כמו של גשר בלוטוס
    val ks = Properties().apply {
        val f = rootProject.file("signing/keystore.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }
    signingConfigs {
        create("fixed") {
            storeFile = rootProject.file("signing/" + ks.getProperty("storeFile", "btbridge.jks"))
            storePassword = ks.getProperty("storePassword")
            keyAlias = ks.getProperty("keyAlias")
            keyPassword = ks.getProperty("keyPassword")
        }
    }

    buildTypes {
        release { signingConfig = signingConfigs.getByName("fixed") }
        debug { signingConfig = signingConfigs.getByName("fixed") }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    lint {
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation(project(":link"))
}
