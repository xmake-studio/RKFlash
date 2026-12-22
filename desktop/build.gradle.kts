import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

/** Программа для Windows и Linux. */
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
}

java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    // Экраны общие с Android-приложением.
    sourceSets.main { kotlin.srcDir(rootProject.file("ui/src")) }
}

dependencies {
    implementation(project(":core"))
    implementation(compose.desktop.currentOs)
    implementation(libs.compose.material3)
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.jna)
    testImplementation(libs.junit)
    testImplementation(testFixtures(project(":core")))
}

// 1.2.3-beta -> 1.2.3: установщики понимают только числа.
val appVersion = (providers.gradleProperty("versionName").orNull ?: "1.0.0").substringBefore('-')

compose.desktop {
    application {
        mainClass = "ru.rkflash.desktop.MainKt"
        jvmArgs("-Xmx512m", "-Dsun.java2d.uiScale.enabled=true")
        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Deb)
            packageName = "RKFlash"
            packageVersion = appVersion
            description = "RKFlash - Rockchip USB flashing tool"
            vendor = "RKFlash"
            modules("java.desktop", "java.logging", "jdk.unsupported", "jdk.localedata", "java.prefs")
            appResourcesRootDir.set(layout.projectDirectory.dir("bundle"))
            windows {
                iconFile.set(file("icons/rkflash.ico"))
                menuGroup = "RKFlash"; menu = true; shortcut = true; perUserInstall = true
                upgradeUuid = "8c0c1c0e-5a0f-4f0b-9f0d-6b1a35762207"
            }
            linux { iconFile.set(file("icons/rkflash.png")); packageName = "rkflash"; menuGroup = "Utility" }
        }
    }
}

tasks.test {
    systemProperty("rkflash.shots", layout.buildDirectory.dir("shots").get().asFile.path)
    outputs.upToDateWhen { false }
    testLogging { events("passed", "failed", "skipped"); showStandardStreams = true; exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}

/*
 * Файлы для Linux-пакета можно собрать и под Windows: задача складывает jar-файлы с библиотеками
 * для Linux x64, а tools/package-linux.sh превращает их в готовую программу внутри Linux или WSL.
 */
val linuxRuntime by configurations.creating {
    isCanBeConsumed = false
    extendsFrom(configurations.implementation.get())
    attributes { attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME)); attribute(org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType.attribute, org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType.jvm) }
    exclude(group = "org.jetbrains.skiko", module = "skiko-awt-runtime-windows-x64")
}
dependencies { linuxRuntime(compose.desktop.linux_x64) }
tasks.register<Sync>("linuxJars") {
    from(tasks.jar); from(linuxRuntime)
    into(layout.buildDirectory.dir("linux/jars"))
}
