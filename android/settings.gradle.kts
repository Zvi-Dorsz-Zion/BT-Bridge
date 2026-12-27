pluginManagement {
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
// "גשר צ'אט": Google Chat through the bridge
include(":chat")
// "גשר מייל": Gmail through the bridge
include(":mail")
// "גשר ג'מיני": Gemini through the bridge
include(":gemini")
// The template from which maker/ makes an app of a site
include(":site")
// What maker/edit.js puts into another app, so that its internet goes through the bridge
include(":inject")
