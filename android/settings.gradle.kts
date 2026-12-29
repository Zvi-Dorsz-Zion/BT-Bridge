pluginManagement {
    // What the app needs for Android 4.4 (only the app: app/build.gradle.kts)
    includeBuild("oldcalls")
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "BtBridge"
include(":app")
// The library for other apps, and an example of one
include(":link", ":sample")
// The apps that work through the bridge (chat, mail, Gemini) have a repository of their own: BT-Bridge-Apps
// The template from which maker/ makes an app of a site
include(":site")
// What maker/edit.js puts into another app, so that its internet goes through the bridge
include(":inject")
