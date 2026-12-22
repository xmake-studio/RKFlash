import org.jetbrains.kotlin.gradle.dsl.JvmTarget

/** Форматы образов, протокол Rockusb и сценарии прошивки. Чистая JVM: работает и на ПК, и на Android. */
plugins { alias(libs.plugins.kotlin.jvm); `java-test-fixtures` }

java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies { testImplementation(libs.junit) }


tasks.test {
    // Путь к настоящему update.img; без него тесты на реальном образе пропускаются.
    systemProperty("rk.image", providers.gradleProperty("rkImage").orNull ?: "")
    systemProperty("rk.full", providers.gradleProperty("rkFull").orNull ?: "")
    outputs.upToDateWhen { false }
    testLogging { events("passed", "failed", "skipped"); showStandardStreams = true; exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
