plugins {
    `java-gradle-plugin`
}

// What the build of the app does for Android 4.4 (OldAndroid.java). The versions are those of android/build.gradle.kts; the
// libraries themselves are there already when it runs.
dependencies {
    compileOnly("com.android.tools.build:gradle-api:8.11.1")
    compileOnly("com.android.tools.build:builder:8.11.1")
    compileOnly("org.ow2.asm:asm:9.7.1")
}

tasks.withType<JavaCompile>().configureEach { options.encoding = "UTF-8" }

gradlePlugin {
    plugins {
        create("oldcalls") {
            id = "com.btbridge.oldcalls"
            implementationClass = "com.btbridge.oldcalls.OldAndroid"
        }
    }
}
