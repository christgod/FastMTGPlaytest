import java.time.Duration

plugins { id("org.jetbrains.kotlin.jvm") }

kotlin { compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17 } }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

// Shared with the device test in :app.
kotlin.sourceSets["test"].kotlin.srcDir("src/testShared/kotlin")

dependencies {
    api(project(":forge-engine"))
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    implementation("com.anthropic:anthropic-java:3.24.0")
    implementation("com.google.code.gson:gson:2.13.2")
    testImplementation("junit:junit:4.13.2")
}
tasks.withType<Test>().configureEach {
    maxHeapSize = "1200m"
    maxParallelForks = 3 // one process per test class; Forge is global state, so not more within one
    timeout = Duration.ofMinutes(5)
    dependsOn(":forge-engine:forgeData")
    val data = rootDir.resolve("forge-engine/build/data/forge-data.zip")
    inputs.file(data)
    systemProperty("forge.data", data.path)
    testLogging { events("passed", "failed", "skipped"); showStandardStreams = false }
}
