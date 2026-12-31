plugins { id("com.android.application") }

android {
    namespace = "inc.fun.joyride"
    compileSdk = 37
    // F-Droid requires the APK signature block to omit Play dependency metadata.
    dependenciesInfo { includeInApk = false }
    // Package native libraries unchanged so builds match with or without the NDK.
    packaging.jniLibs.keepDebugSymbols += "**/*.so"
    defaultConfig {
        // The tailnet login belongs to this id: another one is another device.
        applicationId = "io.github.yhzion.veloride"
        minSdk = 36
        targetSdk = 37
        versionCode = 53
        versionName = "0.10.4"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    sourceSets.named("main") {
        java.directories.add("../kernel/service/src")
        kotlin.directories.add("../kernel/service/src")
        jniLibs.directories.add(layout.buildDirectory.dir("tailnet/jniLibs").get().asFile.path)
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    val releaseStore = providers.environmentVariable("VELORIDE_STORE").orNull
    if (releaseStore != null) {
        signingConfigs.create("release") {
            storeFile = file(releaseStore)
            storePassword = providers.environmentVariable("VELORIDE_PASSWORD").get()
            keyAlias = "veloride"
            keyPassword = storePassword
        }
    }
    // Only what Joy tells the owner is translated (res/*/told.xml); menus and settings stay English.
    lint { disable += "MissingTranslation" }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (releaseStore != null) signingConfig = signingConfigs.getByName("release")
        }
        debug { applicationIdSuffix = ".debug" }
    }
    // emulatorDebugAndroidTest runs the screen tests on an emulator that Gradle downloads, starts and removes.
    // The Google Play image is x86, but also runs ARM code, and the app has no other.
    testOptions.managedDevices.localDevices.create("emulator") {
        device = "Small Phone" // Without a graphics card every pixel costs time.
        apiLevel = 36
        systemImageSource = "google_apis_playstore"
        testedAbi = "arm64-v8a"
    }
}

// The app's Tailscale node, built with Go and the NDK.
for (abi in listOf("arm64-v8a", "armeabi-v7a")) {
    val build = tasks.register<Exec>("tailnet_${abi.replace('-', '_')}") {
        val dir = rootProject.file("native/tailscale")
        val out = layout.buildDirectory.dir("tailnet/jniLibs/$abi").get().asFile
        inputs.files(fileTree(dir))
        outputs.dir(out)
        environment("ANDROID_HOME", androidComponents.sdkComponents.sdkDirectory.get().asFile.path)
        commandLine(dir.resolve("build.sh").path, abi, out.path)
    }
    tasks.named("preBuild") { dependsOn(build) }
}

dependencies {
    implementation("androidx.activity:activity:1.13.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}
