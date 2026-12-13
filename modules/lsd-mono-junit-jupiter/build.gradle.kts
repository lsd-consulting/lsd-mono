import io.github.lsdconsulting.lsd.mono.gradle.nodeCommandLine
import io.github.lsdconsulting.lsd.mono.gradle.registerIntegrationReadmeSamples

plugins {
    id("lsd.kotlin-jvm")
    `java-library`
}

// Line coverage was 71.7% when the floor was set (#30), with the readme sample counted. Without it
// (lsd.coverage leaves the readme source set out) it is 100%.
lsdCoverage {
    lineFloor.set(97)
}

// The live demo is a slow documentation test. Kover makes its reports depend on every Test task, so
// without this `build` and `check` would run it and count its coverage.
kover {
    currentProject {
        instrumentation {
            disabledForTestTasks.add("liveDemo")
        }
    }
}

// Reads its configuration through core's integration-only API.
kotlin {
    compilerOptions {
        optIn.add("io.github.lsdconsulting.lsd.mono.jvm.InternalLsdApi")
    }
}

description = "LSD Mono JUnit Jupiter 6 integration — extension for living sequence diagram reports"

val readmeSourceSet = sourceSets.create("readme")

dependencies {
    api(project(":modules:lsd-mono-jvm"))
    api(libs.junit.jupiter.api)

    testImplementation(platform(libs.junit.bom))
    // LsdTestConfig and ReportJson (#74).
    testImplementation(testFixtures(project(":modules:lsd-mono-jvm")))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.junit.platform.launcher)

    // readme source set does not inherit main deps; need core for LsdContext.
    "readmeImplementation"(sourceSets.named("main").get().output)
    "readmeImplementation"(project(":modules:lsd-mono-jvm"))

    // The live demo (#204 slice 3): a JUnit test in the `readme` source set.
    "readmeImplementation"(platform(libs.junit.bom))
    "readmeImplementation"(libs.junit.jupiter)
    "readmeRuntimeOnly"(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform {
        // Engine fixtures are launched explicitly from LsdExtensionOutcomesTest.
        excludeTags("lsd-fixture")
    }
    systemProperty("lsd.mono.report.outputDir", "build/reports/lsd-test")
}

// README samples (captureReadmeReport, readmeSamples). Same titles LsdExtension would use.
registerIntegrationReadmeSamples(
    readmeSourceSet,
    "io.github.lsdconsulting.lsd.mono.junitjupiter.readme.JunitReadmeSampleKt",
    "Capture the JUnit README scenario",
)

val liveDemo =
    tasks.register<Test>("liveDemo") {
        group = "documentation"
        description = "Run the slow live demo test (readme source set). Streams to LSD Studio when lsd.mono.studio.url is set."
        testClassesDirs = readmeSourceSet.output.classesDirs
        classpath = readmeSourceSet.runtimeClasspath
        useJUnitPlatform {
            includeEngines("junit-jupiter")
        }
        filter {
            includeTestsMatching("*.LiveDemoTest")
        }
        systemProperty(
            "lsd.mono.report.outputDir",
            layout.buildDirectory
                .dir("live-demo-reports")
                .get()
                .asFile.absolutePath,
        )
        outputs.upToDateWhen { false }
        // -Plsd.demo.pauseMs=<ms> sets the pause between the demo's steps (400 by default).
        providers.gradleProperty("lsd.demo.pauseMs").orNull?.let { systemProperty("lsd.demo.pauseMs", it) }
    }

val studioDir = rootProject.layout.projectDirectory.dir("modules/lsd-mono-studio")
val studioDocsDir = studioDir.dir("docs")

tasks.register<Exec>("liveDemoGif") {
    group = "documentation"
    description =
        "Record modules/lsd-mono-studio/docs/live-from-your-tests.gif: LSD Studio showing the live demo test as it runs. Not part of build or check."
    dependsOn(tasks.named("compileReadmeKotlin"))
    workingDir = studioDir.asFile
    val gif = studioDocsDir.file("live-from-your-tests.gif")
    val still = studioDocsDir.file("live-from-your-tests.png")
    outputs.files(gif, still)
    outputs.upToDateWhen { false }
    nodeCommandLine(
        "scripts/live-demo-gif.mjs",
        rootProject.file("gradlew").absolutePath,
        gif.asFile.absolutePath,
        still.asFile.absolutePath,
    )
}
