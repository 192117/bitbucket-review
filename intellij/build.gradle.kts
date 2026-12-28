import java.security.MessageDigest
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

plugins {
    java
    id("org.jetbrains.intellij.platform") version "2.20.1"
    kotlin("jvm") version "2.3.20"
}

group = "dev.bbreview"
val descriptor = DocumentBuilderFactory.newInstance().newDocumentBuilder()
    .parse(file("src/main/resources/META-INF/plugin.xml"))
version = descriptor.getElementsByTagName("version").item(0).textContent

repositories {
    mavenCentral()
    intellijPlatform { defaultRepositories() }
    exclusiveContent {
        forRepository {
            ivy {
                url = uri("https://plugins.jetbrains.com/files")
                patternLayout { artifact("26071/902740/[artifact]-[revision].[ext]") }
                metadataSources { artifact() }
            }
        }
        filter { includeModule("jetbrains.marketplace", "mcpserver") }
    }
}

// MCP first shipped in 252. Compile only the optional toolset against its API, keeping the IDE baseline at 251.
val mcpArchive by configurations.creating { isTransitive = false }
val mcpJar = layout.buildDirectory.file("mcp-api/mcpserver.jar")
val extractMcpApi by tasks.registering {
    val archive = providers.gradleProperty("mcpArchive").map { file(it) }.orElse(provider { mcpArchive.singleFile })
    inputs.file(archive)
    outputs.file(mcpJar)
    doLast {
        val source = archive.get()
        val hash = MessageDigest.getInstance("SHA-256").digest(source.readBytes()).joinToString("") { "%02x".format(it) }
        check(hash == "557e15375137d536c724b7122d0e8ca13973c7e0a73fcc259c20ea35ee9e19a8") { "Unexpected JetBrains MCP archive" }
        ZipFile(source).use { zip ->
            val jar = mcpJar.get().asFile
            jar.parentFile.mkdirs()
            zip.getInputStream(zip.getEntry("mcpserver/lib/mcpserver.jar")).use { jar.writeBytes(it.readBytes()) }
        }
    }
}

val localIde = providers.environmentVariable("PYCHARM_HOME")
val pycharmVersion = providers.gradleProperty("pycharmVersion").orElse("2025.1")
dependencies {
    mcpArchive("jetbrains.marketplace:mcpserver:252.28238.29@zip")
    compileOnly(files(mcpJar).builtBy(extractMcpApi))
    intellijPlatform {
        if (localIde.isPresent) local(localIde.get()) else pycharm(pycharmVersion.get())
        bundledPlugin("Git4Idea")
        // VCS moved out of the platform in 263. The runtime alias com.intellij.modules.vcs works on both.
        if (pycharmVersion.get().startsWith("2026.3")) bundledPlugin("com.intellij.platform.vcs")
    }
    testImplementation("org.junit.jupiter:junit-jupiter:5.14.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.14.2")
    // The 251 platform test bootstrap still loads JUnit 4 rules.
    testRuntimeOnly("junit:junit:4.13.2")
    testUiRuntimeOnly("junit:junit:4.13.2")
}

java { toolchain.languageVersion = JavaLanguageVersion.of(25) }
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
    compilerOptions.languageVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_1)
}

intellijPlatform {
    buildSearchableOptions = false
    instrumentCode = false
    autoReload = true
    pluginConfiguration {
        ideaVersion {
            val bounds = descriptor.getElementsByTagName("idea-version").item(0).attributes
            sinceBuild = bounds.getNamedItem("since-build").nodeValue
            untilBuild = bounds.getNamedItem("until-build").nodeValue
        }
    }
    pluginVerification {
        ides { current() }
        // On 251, the optional mcp.xml toolset stays unloaded but the verifier scans its bytecode.
        val target = pycharmVersion.get()
        if (target == "2025.1" || target.startsWith("2025.1.")) {
            externalPrefixes.set(listOf(
                "com.intellij.mcpserver.McpCallInfoKt",
                "com.intellij.mcpserver.McpToolKt",
                "com.intellij.mcpserver.McpToolset",
            ))
        }
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(21)
    options.encoding = "UTF-8"
    options.compilerArgs.add("-proc:none")
}

tasks.buildPlugin {
    destinationDirectory = layout.projectDirectory.dir("dist")
    archiveFileName = "${project.name}-${project.version}.zip"
}

val fixtures = layout.projectDirectory.dir("../shared/fixtures")
tasks.test {
    useJUnitPlatform { includeEngines("junit-jupiter") }
    enableAssertions = true
    inputs.dir(fixtures)
    systemProperty("review.fixtures", fixtures.asFile.absolutePath)
    systemProperty("java.awt.headless", "true")
    systemProperty("review.skipHttps", providers.gradleProperty("skipHttps").orElse("false").get())
    testLogging { events("passed", "failed", "skipped") }
}

val python = providers.environmentVariable("PYTHON").orElse(if (File.separatorChar == '\\') "python" else "python3")
val checkArchive by tasks.registering(Exec::class) {
    group = "verification"
    description = "Validate the distributable plugin, its descriptor, resources and embedded hosts."
    dependsOn(tasks.buildPlugin)
    commandLine(python.get(), "-B", "test-ide.py", "--check-archive")
}

val prepareProbe by tasks.registering {
    dependsOn(checkArchive, tasks.testClasses)
    doLast {
        val actual = intellijPlatform.productInfo.version
        check(actual == pycharmVersion.get()) { "Expected PyCharm ${pycharmVersion.get()}, found $actual" }
        file("build/probe-sdk.txt").writeText(intellijPlatform.platformPath.toString())
    }
}

fun registerProbe(name: String, help: String, vararg flags: String) = tasks.register<Exec>(name) {
    group = "verification"
    description = help
    dependsOn(prepareProbe)
    commandLine(python.get(), "-B", "test-ide.py", *flags)
    doFirst { environment("BBREVIEW_SDK", file("build/probe-sdk.txt").readText()) }
}
val smoke = registerProbe("smoke", "Load the archive in clean profiles and exercise the UI and HTTPS API.", "--https")
val visual = registerProbe("visual", "Render the standard dark profile.", "--theme", "dark")
val visualMatrix = registerProbe("visualMatrix", "Render all twelve theme, density and scale profiles.", "--matrix")
tasks.check { dependsOn(smoke) }

tasks.register<JavaExec>("compareVisual") {
    group = "verification"
    description = "Compare a fresh capture with the gallery or -Pbaseline=<previous full matrix>."
    val previous = providers.gradleProperty("baseline").orNull
    dependsOn(if (previous == null) visual else visualMatrix)
    classpath = sourceSets.test.get().output
    mainClass = "dev.bbreview.VisualCompare"
    args(if (previous == null) "gallery" else "matrix", previous ?: "docs/design",
        "build/visual/${project.name}-${project.version}", "build/visual-diff")
}

tasks.named<Test>("testUi") {
    dependsOn(checkArchive)
    useJUnitPlatform { includeEngines("junit-jupiter") }
    testLogging.exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    val home = layout.buildDirectory.dir("ui-home")
    doFirst {
        home.get().asFile.mkdirs()
        systemProperty("user.home", home.get().asFile)
        systemProperty("review.ide", intellijPlatform.platformPath)
    }
}

tasks.runIde {
    // Use the development sandbox even with a local IDE installation.
    systemProperty("idea.initially.ask.config", "never")
}

tasks.register<JavaExec>("demoBitbucket") {
    group = "verification"
    description = "Serve the synthetic review on a temporary loopback HTTPS port until Enter."
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().output + sourceSets.test.get().compileClasspath
    mainClass = "dev.bbreview.ApiTest"
    args("--demo")
    standardInput = System.`in`
}
