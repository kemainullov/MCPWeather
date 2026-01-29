plugins {
    kotlin("jvm") version "2.0.0"
    kotlin("plugin.serialization") version "2.0.0"
    application
}

group = "com.weather.mcp"
version = "1.0.0"

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.6.3")
}

application {
    mainClass.set("McpWeatherServerKt")
}

tasks.jar {
    manifest {
        attributes["Main-Class"] = "McpWeatherServerKt"
    }
    // Создаём fat JAR со всеми зависимостями
    from(configurations.runtimeClasspath.get().map { if (it.isDirectory) it else zipTree(it) })
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}

// Создаём отдельный JAR для AI агента
tasks.register<Jar>("agentJar") {
    archiveClassifier.set("agent")
    manifest {
        attributes["Main-Class"] = "AIAgentKt"
    }
    from(sourceSets.main.get().output)
    from(configurations.runtimeClasspath.get().map { if (it.isDirectory) it else zipTree(it) })
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}

kotlin {
    jvmToolchain(22)
}

