import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

/** Приложение для Android-планшетов и телефонов с USB OTG. */
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

/**
 * Ключ подписи, первое подходящее: переменные SIGNING_* (GitHub Actions), затем
 * ~/.rkflash-signing/signing.properties. Без ключа APK подписывается отладочным.
 */
val signing: Map<String, String>? = run {
    val env = System.getenv()
    if (env["SIGNING_STORE_FILE"] != null) return@run mapOf(
        "storeFile" to env.getValue("SIGNING_STORE_FILE"), "storePassword" to env.getValue("SIGNING_STORE_PASSWORD"),
        "keyAlias" to env.getValue("SIGNING_KEY_ALIAS"), "keyPassword" to env.getValue("SIGNING_KEY_PASSWORD"),
    )
    val file = File(System.getProperty("user.home"), ".rkflash-signing/signing.properties")
    if (!file.isFile) return@run null
    val p = Properties().apply { file.inputStream().use(::load) }
    p.stringPropertyNames().associateWith { p.getProperty(it) } + ("storeFile" to File(file.parentFile, p.getProperty("storeFile")).path)
}

android {
    namespace = "ru.rkflash.android"
    compileSdk = 36
    defaultConfig { applicationId = "ru.rkflash"; minSdk = 26; targetSdk = 36
        // При сборке релиза приходят из тега: v1.2.3 -> 1.2.3 и 10203.
        versionCode = providers.gradleProperty("versionCode").orNull?.toInt() ?: 1
        versionName = providers.gradleProperty("versionName").orNull ?: "1.0.0"
    }
    signingConfigs {
        if (signing != null) create("release") {
            storeFile = file(signing.getValue("storeFile")); storePassword = signing.getValue("storePassword")
            keyAlias = signing.getValue("keyAlias"); keyPassword = signing.getValue("keyPassword")
        }
    }
    // Экраны общие с программой для ПК.
    sourceSets["main"].kotlin.directories.add(rootProject.file("ui/src").path)
    buildFeatures { compose = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    buildTypes {
        release {
            // Сжатие R8 выключено, пока приложение не проверено на живом планшете: его ошибки видны только при запуске.
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (signing != null) "release" else "debug")
        }
    }
}
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":core"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.kotlinx.coroutines.android)
}
