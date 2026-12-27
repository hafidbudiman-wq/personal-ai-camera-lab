import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Halaman web dipakai bersama dengan versi Termux: satu sumber di ../camlab/static.
abstract class CopyWebAssets : DefaultTask() {
    @get:InputDirectory abstract val source: DirectoryProperty
    @get:OutputDirectory abstract val out: DirectoryProperty
    @get:Inject abstract val fs: FileSystemOperations

    @TaskAction fun run() {
        val models = listOf("pose_landmarker_lite.task", "efficientdet_lite0.tflite")
        check(models.all { source.file("vendor/mediapipe/$it").get().asFile.exists() }) { "Model AI belum ada. Jalankan dulu: bash bin/fetch-models.sh" }
        fs.sync {
            from(source) { exclude("camera.html", "camera.js", "ticker.js", "**/.version") }
            into(out.dir("web"))
        }
    }
}
val webAssets = tasks.register<CopyWebAssets>("copyWebAssets") {
    source.set(rootProject.layout.projectDirectory.dir("../camlab/static"))
}
androidComponents.onVariants { it.sources.assets?.addGeneratedSourceDirectory(webAssets, CopyWebAssets::out) }

// Kunci tanda tangan APK disimpan DI LUAR repo; lokasinya lewat env CAMLAB_SIGNING.
val signing = System.getenv("CAMLAB_SIGNING")?.let { path ->
    Properties().apply { file(path).inputStream().use { load(it) } }
}

android {
    namespace = "id.camlab.camera"
    compileSdk = 36 // diminta Media3; targetSdk tetap 35
    defaultConfig {
        applicationId = "id.camlab.camera"
        minSdk = 28
        targetSdk = 35
        versionCode = 6
        versionName = "0.6.0"
        buildConfigField("int", "PORT", "8090") // not 8080, so it can run next to the Termux version
        manifestPlaceholders["appLabel"] = "CamLab"
    }
    signingConfigs {
        if (signing != null) create("camlab") {
            storeFile = file(signing.getProperty("storeFile"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("storePassword")
        }
    }
    buildTypes {
        release { signingConfig = signingConfigs.findByName("camlab") }
        // Dipasang berdampingan dengan CamLab biasa: nama paket, port, dan datanya terpisah, dan tidak punya tombol Update.
        create("preview") {
            initWith(getByName("release"))
            applicationIdSuffix = ".preview"
            versionNameSuffix = "-preview1"
            buildConfigField("int", "PORT", "8091")
            manifestPlaceholders["appLabel"] = "CamLab Preview"
        }
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
    implementation("androidx.camera:camera-camera2:1.4.2")
    implementation("androidx.camera:camera-lifecycle:1.4.2")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")
    implementation("androidx.media3:media3-exoplayer:1.11.2")
    implementation("androidx.media3:media3-exoplayer-rtsp:1.11.2")
    implementation("com.google.zxing:core:3.5.3")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
