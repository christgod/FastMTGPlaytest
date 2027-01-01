import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The release key lives outside the project. Losing it means nobody can update the app any more.
val signingDir = File(System.getProperty("user.home"), ".local/share/fast-mtg-playtest-signing")
val signing = Properties().apply {
    signingDir.resolve("signing.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    namespace = "app.fastmtgplaytest"
    compileSdk = 37
    defaultConfig {
        applicationId = "app.fastmtgplaytest"
        minSdk = 31
        targetSdk = 36
        // Raise both for every version you hand out. A new versionCode also unpacks the card data again.
        versionCode = 7
        versionName = "0.5.0"
        // Plain HTTP only for the device test, which talks to a stand-in for Claude on the phone itself.
        manifestPlaceholders["cleartext"] = providers.gradleProperty("deviceTest").isPresent
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    signingConfigs {
        if (!signing.isEmpty) create("release") {
            storeFile = signingDir.resolve(signing.getProperty("storeFile"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("storePassword")
        }
    }
    buildTypes {
        release {
            // Without the key the APK stays unsigned and can't be installed by accident.
            signingConfig = signingConfigs.findByName("release")
            // The Claude SDK alone is 56 MB of classes, nearly all of them unused here.
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // The device test calls code that the app itself doesn't: ./gradlew :app:connectedReleaseAndroidTest -PdeviceTest
            if (providers.gradleProperty("deviceTest").isPresent) proguardFiles("device-test.pro")
        }
    }
    testBuildType = "release"
    sourceSets["androidTest"].kotlin.directories.add("../engine/src/testShared/kotlin")
    buildFeatures { compose = true; buildConfig = true }
    androidResources { noCompress += "zip" }
    packaging { resources { excludes += listOf("META-INF/**.md", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/DEPENDENCIES", "META-INF/INDEX.LIST", "META-INF/io.netty.versions.properties", "META-INF/native/**", "META-INF/native-image/**", "META-INF/versions/9/OSGI-INF/**") } }
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint { checkReleaseBuilds = false }
}

/** Puts Forge's card data into the app's assets. */
abstract class CopyData : DefaultTask() {
    @get:InputFile abstract val data: RegularFileProperty
    @get:OutputDirectory abstract val output: DirectoryProperty
    @TaskAction fun copy() { data.get().asFile.copyTo(output.get().asFile.resolve("forge-data.zip"), overwrite = true) }
}
val copyData = tasks.register<CopyData>("copyForgeData") {
    dependsOn(":forge-engine:forgeData")
    data = rootProject.layout.projectDirectory.file("forge-engine/build/data/forge-data.zip")
}

androidComponents {
    onVariants { it.sources.assets?.addGeneratedSourceDirectory(copyData, CopyData::output) }
    onVariants(selector().withBuildType("release")) { variant ->
        variant.outputs.forEach { it.outputFileName.set("Fast-MTG-Playtest-${android.defaultConfig.versionName}.apk") }
    }
}

dependencies {
    implementation(project(":engine"))
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")
    implementation(platform("androidx.compose:compose-bom:2026.08.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
