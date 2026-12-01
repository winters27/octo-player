plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose.multiplatform)
    application
}

// KDT's FFM API needs a recent JDK; FFM is final since Java 22.
kotlin {
    jvmToolchain(25)
    compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_25)
}
java {
    sourceCompatibility = JavaVersion.VERSION_25
    targetCompatibility = JavaVersion.VERSION_25
}

val kdtNative = configurations.create("kdtNative")
// The real production renderer comes with the desktop module, rather than a simplified copy.
dependencies {
    implementation(project(":desktop"))
    implementation(project(":shared:core"))
    implementation(compose.desktop.currentOs)
    implementation(libs.kotlin.desktop.toolkit.common)
    kdtNative(libs.kotlin.desktop.toolkit.linux.x64)
}

val unpackKdt = tasks.register<Sync>("unpackKdt") {
    from(kdtNative.map { zipTree(it) }) { include("**/libdesktop_linux_x64.so") }
    eachFile { path = name }
    includeEmptyDirs = false
    into(layout.buildDirectory.dir("kdt"))
}

application {
    mainClass.set("app.winters.octo.wayland.MainKt")
    // The graphics card cache's cap, the same key the desktop app reads.
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED", "-Djava.awt.headless=true",
        "-Dskiko.gpu.resourceCacheLimit=${providers.gradleProperty("octo.gpuCacheLimit").get()}")
}

tasks.named<JavaExec>("run") {
    dependsOn(unpackKdt)
    environment.remove("DISPLAY")
    systemProperty("kdt.library.folder.path", unpackKdt.get().destinationDir.absolutePath)
    systemProperty("kdt.native.log.path", layout.buildDirectory.file("kdt.log").get().asFile.absolutePath)
}

// The launcher beside the native library makes strace/perf runs independent
// of Gradle. Linux x86_64 only; this is not one of the release packages.
distributions.main {
    contents { from(unpackKdt) { into("lib/kdt") } }
}
