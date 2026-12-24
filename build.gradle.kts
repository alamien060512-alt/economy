plugins {
    java
}

group = "dev.smpcore"
version = "1.6.0"
description = "All-in-one survival SMP core for PaperMC"

val paperVersion = "26.3.build.277-stable"
val placeholderApiVersion = "2.12.3"
val packetEventsVersion = "2.15.1"
val hikariVersion = "7.1.0"
val sqliteVersion = "3.55.0.0"

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://repo.extendedclip.com/releases/")
    maven("https://repo.codemc.io/repository/maven-releases/")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:$paperVersion")
    compileOnly("me.clip:placeholderapi:$placeholderApiVersion")
    compileOnly("net.luckperms:api:5.4")
    compileOnly("com.github.retrooper:packetevents-spigot:$packetEventsVersion")

    // Downloaded by the server at runtime through the `libraries` section of plugin.yml.
    compileOnly("com.zaxxer:HikariCP:$hikariVersion")
    compileOnly("org.xerial:sqlite-jdbc:$sqliteVersion")
}

tasks {
    withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        options.release.set(25)
        options.compilerArgs.add("-Xlint:deprecation,removal")
    }

    processResources {
        val tokens = mapOf(
            "version" to project.version.toString(),
            "description" to project.description.orEmpty(),
            "hikariVersion" to hikariVersion,
            "sqliteVersion" to sqliteVersion,
        )
        inputs.properties(tokens)
        filesMatching("plugin.yml") {
            expand(tokens)
        }
    }

    jar {
        archiveBaseName.set("SMPCore")
    }
}
