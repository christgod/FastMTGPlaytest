// Compiles the unmodified Forge sources that tools/fetch_forge.sh puts in ../forge.
plugins { `java-library` }

val forge = rootDir.resolve("forge")
check(forge.resolve("forge-game/src/main/java").exists()) { "Run tools/fetch_forge.sh first" }

sourceSets.main {
    java.setSrcDirs(listOf("core", "game", "ai", "gui").map { forge.resolve("forge-$it/src/main/java") })
    resources.setSrcDirs(listOf(forge.resolve("forge-gui/src/main/resources")))
}
tasks.withType<JavaCompile>().configureEach {
    options.release = 17
    options.encoding = "UTF-8"
    options.isWarnings = false
    options.compilerArgs.add("-Xlint:none")
}
dependencies {
    api("com.google.guava:guava:33.3.1-android")
    api("org.apache.commons:commons-lang3:3.18.0")
    api("org.tinylog:tinylog-api:2.7.0")
    implementation("org.apache.commons:commons-text:1.12.0")
    implementation("org.apache.commons:commons-math3:3.6.1")
    implementation("com.apptasticsoftware:rssreader:3.8.2")
    implementation("org.tinylog:slf4j-tinylog:2.7.0")
    implementation("org.tinylog:tinylog-impl:2.7.0")
    implementation("io.sentry:sentry:8.21.1")
    implementation("org.jgrapht:jgrapht-core:1.5.2")
    implementation("com.thoughtworks.xstream:xstream:1.4.21")
    implementation("com.google.code.gson:gson:2.13.2")
    implementation("at.yawk.lz4:lz4-java:1.10.2")
    implementation("io.netty:netty-all:4.1.115.Final")
    api("org.jupnp:org.jupnp:3.0.5")
    implementation("org.jupnp:org.jupnp.support:3.0.5")
}

// Forge's card scripts and lists, packed into the single file that the app ships and the tests use.
val res = forge.resolve("forge-gui/res")
val cardScripts = tasks.register<Zip>("cardScripts") {
    from(res.resolve("cardsfolder")) { include("**/*.txt") }
    archiveFileName = "cardsfolder.zip"
    destinationDirectory = layout.buildDirectory.dir("cards")
}
tasks.register<Zip>("forgeData") {
    into("res") {
        from(res) {
            include("ai/**", "blockdata/**", "defaults/**", "editions/**", "formats/**", "lists/**", "setlookup/**", "tokenscripts/**")
            include("languages/en-US.properties")
        }
        from(cardScripts) { into("cardsfolder") }
        from(res.resolve("quest/commanderprecons")) { into("precons") }
        // Two Secret Lair decks that Forge only has among its adventure decks.
        from(res.resolve("adventure/Realm of Legends/decks/starter/commanderprecon")) {
            into("precons")
            include("SLD - 20 Ways to Win.dck", "SLD - Everyone's Invited.dck")
            rename("SLD - 20 Ways to Win.dck", "20 Ways to Win [SLD] [2024].dck")
            rename("SLD - Everyone's Invited.dck", "Everyone's Invited! [SLD] [2025].dck")
        }
    }
    archiveFileName = "forge-data.zip"
    destinationDirectory = layout.buildDirectory.dir("data")
}
tasks.withType<AbstractArchiveTask>().configureEach { isPreserveFileTimestamps = false; isReproducibleFileOrder = true }
