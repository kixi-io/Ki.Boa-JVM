// Ki.Boa-JVM/build.gradle.kts

plugins {
    `java-library`
    kotlin("jvm") version "2.3.0"
    `maven-publish`
    application
    id("org.jetbrains.dokka") version "2.1.0"
    signing
}

group = "io.kixi"
version = project.property("boaVersion") as String
description = "ki-boa"

val coreVersion = project.property("coreVersion") as String
val kdVersion = project.property("kdVersion") as String

// `./gradlew run` launches the Boa REPL (development convenience).
application {
    mainClass.set("io.kixi.boa.tools.ReplKt")
}

repositories {
    mavenCentral()
}

dependencies {
    // === Ki Dependencies (resolved via composite builds — see settings.gradle.kts) ===
    // Same style as Ki.KS-JVM: exposed as `api` so downstream consumers of Boa
    // transitively get Core + KD.
    api("io.kixi:Ki.Core-JVM:$coreVersion")
    api("io.kixi:Ki.KD-JVM:$kdVersion")

    // === JLine (REPL terminal handling) ===
    implementation("org.jline:jline:3.26.3")

    // === Kotlin Reflection (full library) ===
    implementation(kotlin("reflect"))

    // === Kotest (testing) ===
    testImplementation("io.kotest:kotest-runner-junit5:6.0.7")
    testImplementation("io.kotest:kotest-assertions-core:6.0.7")
    testImplementation("io.kotest:kotest-property:6.0.7")
}

// ============================================================================
// JVM Configuration
// ============================================================================

kotlin {
    jvmToolchain(21)

    compilerOptions {
        allWarningsAsErrors.set(false)
    }
}

java {
    withSourcesJar()
}

// ============================================================================
// Testing (Kotest runs on JUnit Platform)
// ============================================================================

tasks.register("javaPath") {
    doLast {
        println(javaToolchains.launcherFor {
            languageVersion.set(JavaLanguageVersion.of(21))
        }.get().executablePath.asFile.absolutePath)
    }
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed")
        showStandardStreams = true
    }
}

tasks.withType<Test>().configureEach {
    testLogging {
        showStandardStreams = true
    }
}

// ============================================================================
// Run Configuration
// ============================================================================

tasks.named<JavaExec>("run") {
    workingDir = project.projectDir
    standardInput = System.`in`
}

// ============================================================================
// Documentation (Dokka 2.1.0 — v2 API)
// ============================================================================

val dokkaJavadocJar by tasks.registering(Jar::class) {
    dependsOn(tasks.named("dokkaGenerate"))
    from(layout.buildDirectory.dir("dokka/html"))
    archiveClassifier.set("javadoc")
}

// ============================================================================
// REPL (fat JAR) — mirrors KS's replJar
// ============================================================================

/** Fat JAR containing the Boa REPL and all dependencies. */
tasks.register<Jar>("replJar") {
    archiveFileName.set("boa-repl.jar")
    manifest { attributes("Main-Class" to "io.kixi.boa.tools.ReplKt") }
    from(sourceSets["main"].output)
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    dependsOn(configurations.runtimeClasspath)
    from({ configurations.runtimeClasspath.get().map { if (it.isDirectory) it else zipTree(it) } })
}

// ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
//  Distribution Tasks for Boa
//
//  Usage:
//      ./gradlew kiDist        Create distribution archive (.tar.gz)
//      ./gradlew kiDistZip     Create distribution archive (.zip, Windows)
//      ./gradlew installLocal  Install to ~/.ki directly
// ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

// ── Fat JAR (all dependencies bundled) ──────────────────────────────────────
// Primary entry point is the script runner (`boa`); the REPL (`boar`) selects
// its entry class via -cp + class name in the launcher scripts.
tasks.register<Jar>("runtimeJar") {
    group = "distribution"
    description = "Build the Boa runtime (fat JAR with all dependencies)"

    archiveBaseName.set("boa-runtime")
    archiveVersion.set("")  // no version suffix — just boa-runtime.jar
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE

    manifest {
        attributes(
            "Main-Class" to "io.kixi.boa.Run",
            "Implementation-Title" to "Boa",
            "Implementation-Version" to version
        )
    }

    from(configurations.runtimeClasspath.get().map { if (it.isDirectory) it else zipTree(it) })
    with(tasks.jar.get())
}

// ── Distribution Layout ─────────────────────────────────────────────────────

val distDir = layout.buildDirectory.dir("dist/boa")

tasks.register<Copy>("distLayout") {
    group = "distribution"
    description = "Assemble the distribution directory layout"
    dependsOn("runtimeJar")

    // Launcher scripts (Unix)
    from("packaging/bin/boa")   { into("bin") }
    from("packaging/bin/boar")  { into("bin") }

    // Launcher scripts (Windows)
    from("packaging/bin/boa.cmd")  { into("bin") }
    from("packaging/bin/boar.cmd") { into("bin") }

    // Runtime JAR
    from(tasks.named("runtimeJar").map { (it as Jar).archiveFile }) {
        into("lib")
        rename { "boa-runtime.jar" }
    }

    // Installers
    from("packaging/install.sh")
    from("packaging/install.ps1")

    // Version file
    doFirst {
        file("${layout.buildDirectory.get()}/VERSION").writeText(version.toString())
    }
    from(layout.buildDirectory.file("VERSION"))

    into(distDir)
}

tasks.named<ProcessResources>("processResources") {
    val boaVersion = version.toString()
    inputs.property("boaVersion", boaVersion)
    doFirst {
        file("$destinationDir/boa-version.txt").writeText(boaVersion)
    }
}

// Make Unix scripts executable after copy
tasks.named("distLayout") {
    doLast {
        val binDir = distDir.get().dir("bin").asFile
        listOf("boa", "boar").forEach { name ->
            val f = File(binDir, name)
            if (f.exists()) f.setExecutable(true, false)
        }
        val installSh = File(distDir.get().asFile, "install.sh")
        if (installSh.exists()) installSh.setExecutable(true, false)
    }
}

// ── Archive ─────────────────────────────────────────────────────────────────

tasks.register<Tar>("kiDist") {
    group = "distribution"
    description = "Create Boa distribution archive (.tar.gz)"
    dependsOn("distLayout")

    archiveBaseName.set("boa")
    archiveVersion.set("")  // use VERSION file content instead
    compression = Compression.GZIP

    from(distDir)
    into("boa")
}

tasks.register<Zip>("kiDistZip") {
    group = "distribution"
    description = "Create Boa distribution archive (.zip, for Windows)"
    dependsOn("distLayout")

    archiveBaseName.set("boa")
    archiveVersion.set("")

    from(distDir)
    into("boa")
}

// ── Local Install ───────────────────────────────────────────────────────────

tasks.register("installLocal") {
    group = "distribution"
    description = "Install Boa to ~/.ki (runs the installer)"
    dependsOn("distLayout")

    doLast {
        val distRoot = distDir.get().asFile
        val installer = File(distRoot, "install.sh")

        if (!installer.exists()) {
            throw GradleException("install.sh not found in distribution layout")
        }

        val result = ProcessBuilder("sh", "install.sh")
            .directory(distRoot)
            .inheritIO()
            .start()
            .waitFor()

        if (result != 0) {
            throw GradleException("install.sh failed with exit code $result")
        }
    }
}

// ── Dev REPL (preserves the ksr.sh-style workflow) ──────────────────────────
// Equivalent to boar.sh. Run from a real terminal (not IntelliJ's Run panel):
//     ./gradlew -q --console=plain repl
tasks.register<JavaExec>("repl") {
    group = "application"
    description = "Launch the Boa interactive REPL (development)"
    mainClass.set("io.kixi.boa.tools.ReplKt")
    classpath = sourceSets["main"].runtimeClasspath
    standardInput = System.`in`
}

// ============================================================================
// Publishing
// ============================================================================

publishing {
    repositories {
        maven {
            name = "GitHubPackages"
            url = uri("https://maven.pkg.github.com/kixi-io/Ki.Boa-JVM")
            credentials {
                username = System.getenv("GITHUB_ACTOR")
                password = System.getenv("GITHUB_TOKEN")
            }
        }
    }
    publications {
        create<MavenPublication>("mavenJava") {
            from(components["java"])
            artifact(dokkaJavadocJar)

            pom {
                groupId = "${project.group}"
                artifactId = "Ki.Boa-JVM"
                name.set("Ki.Boa")
                description.set("A JVM implementation of Ki.Boa — Python-syntax scripting for the Ki universe")
                url.set("https://kixi.io")

                licenses {
                    license {
                        name.set("MIT License")
                        url.set("https://raw.githubusercontent.com/kixi-io/Ki.Boa-JVM/master/LICENSE")
                        distribution.set("repo")
                    }
                }
                developers {
                    developer {
                        id.set("dleuck")
                        name.set("Daniel Leuck")
                    }
                }
                scm {
                    connection.set("scm:git:git://github.com/kixi-io/Ki.Boa-JVM.git")
                    developerConnection.set("scm:git:ssh://github.com/kixi-io/Ki.Boa-JVM.git")
                    url.set("https://github.com/kixi-io/Ki.Boa-JVM/")
                }
            }
        }
    }
}

// ============================================================================
// Convenience Tasks
// ============================================================================

tasks.register("buildAll") {
    description = "Builds JAR, sources JAR, and Javadoc JAR"
    dependsOn("jar", "sourcesJar", "dokkaJavadocJar")
}

// ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
//  Benchmarks
//
//  Usage:
//      ./gradlew -q bench      Run Boa vs CPython benchmarks from bench/
//
//  Scans bench/ for matching NAME.py / NAME.boa pairs, verifies both produce
//  identical output, then times fresh subprocesses (best of 3). Requires
//  python3 on the PATH. Boa runs as `java -jar boa-runtime.jar` on the same
//  JDK 21 toolchain the build uses, so numbers reflect the shipped runtime.
// ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

tasks.register("bench") {
    group = "verification"
    description = "Run Boa vs CPython benchmarks from bench/ (best of 3, outputs verified)"
    dependsOn("runtimeJar")
    notCompatibleWithConfigurationCache("launches and times external processes")

    doLast {
        val benchDir = file("bench")
        if (!benchDir.isDirectory) throw GradleException("bench/ directory not found")

        val jar = (tasks.named("runtimeJar").get() as Jar).archiveFile.get().asFile
        val javaExe = javaToolchains.launcherFor {
            languageVersion.set(JavaLanguageVersion.of(21))
        }.get().executablePath.asFile.absolutePath

        val python = listOf("python3", "python").firstOrNull { candidate ->
            try {
                ProcessBuilder(candidate, "--version").start().waitFor() == 0
            } catch (e: Exception) {
                false
            }
        } ?: throw GradleException("python3 not found on PATH — needed for the CPython side")

        fun capture(cmd: List<String>): String {
            val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            p.waitFor()
            return out
        }

        fun bestMs(cmd: List<String>, runs: Int = 3): Long {
            var best = Long.MAX_VALUE
            repeat(runs) {
                val t0 = System.nanoTime()
                val p = ProcessBuilder(cmd)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start()
                p.waitFor()
                best = minOf(best, (System.nanoTime() - t0) / 1_000_000)
            }
            return best
        }

        val names = (benchDir.listFiles { f: File -> f.extension == "boa" } ?: emptyArray())
            .map { it.nameWithoutExtension }
            .filter { File(benchDir, "$it.py").exists() }
            .sortedWith(compareBy({ it != "startup" }, { it }))
        if (names.isEmpty()) throw GradleException("no NAME.py / NAME.boa pairs found in bench/")

        println("Python: ${capture(listOf(python, "--version")).trim()}")
        println("Boa:    ${jar.name} on JDK 21 toolchain")
        println()

        val width = names.maxOf { it.length }
        for (name in names) {
            val pyCmd = listOf(python, File(benchDir, "$name.py").absolutePath)
            val boaCmd = listOf(javaExe, "-jar", jar.absolutePath, File(benchDir, "$name.boa").absolutePath)

            if (capture(pyCmd) != capture(boaCmd)) {
                println("${name.padEnd(width)}  OUTPUT MISMATCH — not timed")
                continue
            }
            val p = bestMs(pyCmd)
            val b = bestMs(boaCmd)
            val ratio = if (p > 0) String.format("%.1fx", b.toDouble() / p) else "—"
            println("${name.padEnd(width)}  python=${"%6d".format(p)} ms   boa=${"%6d".format(b)} ms   ($ratio)")
        }
    }
}