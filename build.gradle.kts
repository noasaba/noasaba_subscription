plugins {
    java
    id("com.gradleup.shadow") version "9.2.2"
}

group = "com.noasaba"
version = "0.7.6"

repositories {
    mavenCentral()
    maven("https://repo.william278.net/releases")
    maven("https://repo.lucko.me/")
    maven("https://hub.spigotmc.org/nexus/content/repositories/snapshots/")
    maven("https://nexus.bencodez.com/repository/maven-public/")
    maven("https://repo.extendedclip.com/content/repositories/placeholderapi/")
}

dependencies {
    compileOnly("org.spigotmc:spigot-api:26.2-R0.1-SNAPSHOT")
    compileOnly("net.luckperms:api:5.5")
    compileOnly("net.william278.huskhomes:huskhomes-bukkit:4.11")
    compileOnly("com.bencodez:votingplugin:7.1.1")
    compileOnly("me.clip:placeholderapi:2.12.3")
    implementation("org.xerial:sqlite-jdbc:3.50.3.0")
    testImplementation(platform("org.junit:junit-bom:5.13.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation("org.spigotmc:spigot-api:26.2-R0.1-SNAPSHOT")
    testImplementation("net.luckperms:api:5.5")
    testImplementation("me.clip:placeholderapi:2.12.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(25)
}

tasks.processResources {
    filteringCharset = "UTF-8"
    filesMatching("plugin.yml") { expand(mapOf("version" to project.version)) }
}

tasks.test { useJUnitPlatform() }

tasks.shadowJar {
    archiveClassifier.set("")
    relocate("org.sqlite", "com.noasaba.subscription.lib.sqlite")
}

tasks.jar { archiveClassifier.set("plain") }
