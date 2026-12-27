plugins {
    java
}

group = "dev.regionlog"
version = "0.1.1"

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

val embed: Configuration by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}

configurations.implementation.get().extendsFrom(embed)

dependencies {
    compileOnly("dev.folia:folia-api:26.3.build.31-stable")

    // SQLite JDBC is intentionally NOT relocated so JNI native library loading
    // (org.sqlite.core.NativeDB) continues to resolve native binaries cleanly.
    embed("org.xerial:sqlite-jdbc:3.55.0.0") {
        // Paper/Folia already ships slf4j-api on the server classpath.
        exclude(group = "org.slf4j")
    }

    testImplementation("dev.folia:folia-api:26.3.build.31-stable")
    testImplementation(platform("org.junit:junit-bom:5.12.2"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(25)
    options.compilerArgs.addAll(listOf("-Xlint:deprecation", "-Xlint:unchecked"))
}

tasks.processResources {
    filteringCharset = "UTF-8"
    filesMatching("plugin.yml") {
        expand("version" to project.version)
    }
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed")
    }
}

tasks.jar {
    archiveBaseName.set("RegionLog")
    archiveClassifier.set("slim")
}

// Package a self-contained plugin JAR with sqlite-jdbc embedded (unrelocated to preserve JNI).
// Rare native binaries are excluded (~62% smaller) while keeping Linux/Linux-Musl/Windows/Mac 64-bit targets.
val pluginJar by tasks.registering(Jar::class) {
    group = "build"
    description = "Builds the self-contained RegionLog plugin JAR with SQLite JDBC embedded."
    archiveBaseName.set("RegionLog")
    archiveClassifier.set("")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE

    from(sourceSets.main.get().output)
    from(rootProject.file("LICENSE"))
    from({
        embed.map { if (it.isDirectory) it else zipTree(it) }
    }) {
        exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/MANIFEST.MF")
        exclude("module-info.class", "META-INF/versions/*/module-info.class")
        exclude(
            "org/sqlite/native/FreeBSD/**",
            "org/sqlite/native/Linux/arm/**",
            "org/sqlite/native/Linux/armv6/**",
            "org/sqlite/native/Linux/armv7/**",
            "org/sqlite/native/Linux/ppc64/**",
            "org/sqlite/native/Linux/riscv64/**",
            "org/sqlite/native/Linux/x86/**",
            "org/sqlite/native/Linux-Musl/x86/**",
            "org/sqlite/native/Windows/aarch64/**",
            "org/sqlite/native/Windows/armv7/**",
            "org/sqlite/native/Windows/x86/**"
        )
    }
}

tasks.assemble {
    dependsOn(pluginJar)
}
