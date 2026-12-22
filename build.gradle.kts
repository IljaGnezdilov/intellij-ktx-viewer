import org.gradle.api.tasks.JavaExec
import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.intellij.platform.gradle.tasks.VerifyPluginTask
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    id("java")
    id("org.jetbrains.kotlin.jvm") version "2.4.21"
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = "org.cprime"
version = "1.1.0"

/**
 * IDE used to compile against. The release artifact is built against the oldest supported
 * IDE (2025.1, build 251) so that one jar works on 2025.1 through 2026.3 and newer:
 *
 *   gradlew clean build buildPlugin
 *
 * Use `-PtargetIde=local` to compile against the locally installed IDE instead; that build is
 * for the development loop only and must never be published.
 */
val targetIde: String = providers.gradleProperty("targetIde").getOrElse("2025.1")

/**
 * IntelliJ IDEA Community is not published for 2025.3 and newer; those releases ship as the
 * unified "IntelliJ IDEA" product.
 */
fun communityAvailable(version: String): Boolean {
    val major = version.substringBefore('.').toIntOrNull() ?: return false
    val minor = version.substringAfter('.', "0").substringBefore('.').toIntOrNull() ?: 0
    return major < 2025 || (major == 2025 && minor <= 2)
}

val idePath: String = providers.gradleProperty("idePath").getOrElse(
    "D:/Program Files/JetBrains/Toolbox2/IntelliJ IDEA Community Edition",
)

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    intellijPlatform {
        // Build against the oldest supported IDE, not the local one: APIs present in that build
        // are guaranteed to exist in every newer build in range.
        if (targetIde == "local") {
            local(idePath)
        } else if (communityAvailable(targetIde)) {
            create(IntelliJPlatformType.IntellijIdeaCommunity, targetIde)
        } else {
            create(IntelliJPlatformType.IntellijIdea, targetIde)
        }
        testFramework(TestFrameworkType.Platform)
    }

    // aircompressor: pure Java Zstandard (Apache-2.0, ~250 KB, Java 8 bytecode). KTX2 files
    // written by the Basis Universal encoder default to ZSTD supercompression, so it is required
    // to open real UASTC textures.
    implementation("io.airlift:aircompressor:2.0.3")

    testImplementation(kotlin("test"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testRuntimeOnly("org.junit.vintage:junit-vintage-engine:5.11.4")
}

kotlin {
    // JDK 25 compiles the code; the class files must stay at 21. IntelliJ 2025.1-2026.1 run on
    // JBR 21, so a 25 target would fail there with UnsupportedClassVersionError.
    jvmToolchain(25)
}

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

intellijPlatform {
    pluginConfiguration {
        id = "org.cprime.ktxviewer"
        name = "KTX Viewer"
        // `version` defaults to the project version above; keep it defined in one place only.

        // The first sentence is what the Marketplace search card shows (about 40 characters).
        description = """
            <p>Preview KTX and KTX2 textures in the IDE.</p>
            <p>Opens Khronos texture containers (<code>.ktx</code>, <code>.ktx2</code>) in a read-only
            viewer and decodes the compressed payload to an image, so texture atlases can be inspected
            without leaving the IDE or starting the game.</p>
            <ul>
              <li>KTX1 and KTX2 containers with mipmaps, texture arrays, cubemaps and 3D textures</li>
              <li>Decoders: ASTC (all block sizes, LDR), Basis Universal UASTC, ETC1/ETC2 and
              uncompressed formats (RGBA8, RGB8, R8, RG8, RGBA16F and friends)</li>
              <li>ZLIB and Zstandard supercompression</li>
              <li>Zoom, pan, checkerboard for transparency, per-channel view (R, G, B, A) for
              normal and roughness maps, pixel values under the cursor</li>
              <li>Metadata panel: format, block size, dimensions, mip levels, key/value data</li>
              <li>Export the current view to PNG</li>
              <li>Side-by-side comparison of two textures with UV-synced pan and zoom (Ctrl+D in the
              Project view), the same view for KTX versions in VCS diffs (Git Log, Commit tool
              window), and a subtract comparison mode with a threshold and match colour overlay</li>
            </ul>
            <p>Requires IntelliJ IDEA 2025.1 or newer. The plugin only reads textures and never
            modifies them. Source code and issue tracker:
            <a href="https://github.com/IljaGnezdilov/intellij-ktx-viewer">GitHub</a>.
            Licensed under MIT.</p>
        """.trimIndent()

        changeNotes = """
            <ul>
              <li>1.1.0: now supports IntelliJ IDEA 2025.1 (build 251) as the minimum supported
              version; the same plugin artifact works on 2025.1 through 2026.3 and newer.</li>
              <li>1.0.1: custom filename associations for KTX textures. Users can associate additional
              filename patterns with the <em>KTX Texture</em> file type in Settings | Editor | File
              Types; the viewer, Ctrl+D comparison and VCS diffs now honour those custom associations
              while the plugin stays read-only.</li>
              <li>1.0.0: subtract comparison mode. Toggle <em>Subtract comparison</em> in the comparison
              tab (and in the VCS diff tool) to compare two textures in one viewport, switching between
              the left texture, the subtraction overlay in UV coordinates and the right texture;
              matching pixels are covered with a configurable match colour with alpha, and the
              threshold slider (0-10%) controls how much channel difference counts as a match. The
              match colour popup has R/G/B/A sliders with a live preview. Toolbars are restyled to
              compact flat IDEA icon buttons that wrap on narrow widths; the mode controls live in an
              always-present top toolbar, and the subtract mode stays usable on every stage.</li>
              <li>0.2.0: side-by-side texture comparison. Select exactly two <code>.ktx</code>/<code>.ktx2</code>
              files in the Project view and press Ctrl+D to open a comparison tab with independent
              mip/layer/face/slice/channel controls on both sides; <em>Sync views</em> keeps the two
              views aligned by UV coordinates. KTX file versions in Git Log and Local Changes diffs
              open in the same side-by-side view instead of the binary diff.</li>
              <li>0.1.2: fixed a race in Zstandard decompression. The diff view decodes the two sides
              of a comparison in parallel, and the shared decompressor made one of them fail with
              "Invalid ZSTD payload: Bit stream is not fully consumed".</li>
              <li>0.1.1: <code>.ktx</code>/<code>.ktx2</code> are registered as a read-only binary file
              type, so textures open in the viewer straight from the Project view instead of asking
              to associate the extension with a file type.</li>
              <li>0.1.0: initial release - KTX/KTX2 viewer with UASTC, ASTC, ETC1/ETC2 and uncompressed
              decoders, ZLIB/Zstandard supercompression, mip/layer/face navigation, channel isolation,
              metadata panel and PNG export.</li>
            </ul>
        """.trimIndent()

        vendor {
            name = "c-prime"
            url = "https://c-prime.org"
            email = "ilja_gnezdilov@mail.ru"
        }

        ideaVersion {
            sinceBuild = "251"
        }
    }

    publishing {
        // Token comes from -PintellijPlatformPublishingToken=... and is never stored in the repository.
        token = providers.gradleProperty("intellijPlatformPublishingToken")
    }

    pluginVerification {
        ides {
            create(IntelliJPlatformType.IntellijIdeaCommunity, "2025.1")
            create(IntelliJPlatformType.IntellijIdeaCommunity, "2025.2")
            create(IntelliJPlatformType.IntellijIdea, "2026.2")
            create(IntelliJPlatformType.IntellijIdea, "2026.3")
        }

        // Marketplace review rejects internal API usages; a regression must break the build.
        failureLevel = listOf(
            VerifyPluginTask.FailureLevel.INTERNAL_API_USAGES,
            VerifyPluginTask.FailureLevel.DEPRECATED_API_USAGES,
            VerifyPluginTask.FailureLevel.COMPATIBILITY_PROBLEMS,
            VerifyPluginTask.FailureLevel.MISSING_DEPENDENCIES,
            VerifyPluginTask.FailureLevel.INVALID_PLUGIN,
            VerifyPluginTask.FailureLevel.PLUGIN_STRUCTURE_WARNINGS,
        )
    }
}

tasks {
    matching { it.name == "buildSearchableOptions" }.configureEach {
        enabled = false
    }

    matching { it.name == "runIde" }.configureEach {
        val sample = providers.gradleProperty("sample").orNull
        if (this is JavaExec && !sample.isNullOrBlank()) {
            args(File(projectDir, sample).absolutePath)
        }
    }

    test {
        useJUnitPlatform()
        testLogging {
            events("failed", "skipped")
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
            showStandardStreams = true
        }
        // Forward the opt-in sample oracle switches to the forked test JVM.
        listOf(
            "ktx.samples",
            "ktx.samples.limit",
            "ktx.samples.minPsnr",
            "ktx.dump",
            "ktx.file",
            "ktx.oracle",
            "ktx.etc",
            "ktx.screenshots",
        ).forEach { key ->
            System.getProperty(key)?.let { systemProperty(key, it) }
        }
    }

    compileKotlin {
        compilerOptions {
            freeCompilerArgs.add("-Xjsr305=strict")
            jvmTarget.set(JvmTarget.JVM_21)
            // 2025.1+ bundles Kotlin stdlib (2.1.10 in 2025.1, 2.1.21 in 2025.2) and the stdlib is
            // not packaged with the plugin.
            languageVersion.set(KotlinVersion.KOTLIN_2_1)
            apiVersion.set(KotlinVersion.KOTLIN_2_1)
        }
    }

    compileTestKotlin {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_21)
            languageVersion.set(KotlinVersion.KOTLIN_2_1)
            apiVersion.set(KotlinVersion.KOTLIN_2_1)
        }
    }
}
