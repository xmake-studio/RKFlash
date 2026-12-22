import org.jetbrains.kotlin.gradle.dsl.JvmTarget

/** Приложение для Android-планшетов и телефонов с USB OTG. */
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "ru.rkflash.android"
    compileSdk = 36
    defaultConfig { applicationId = "ru.rkflash"; minSdk = 26; targetSdk = 36; 
        // При сборке релиза приходят из тега: v1.2.3 -> 1.2.3 и 10203.
        versionCode = providers.gradleProperty("versionCode").orNull?.toInt() ?: 1
        versionName = providers.gradleProperty("versionName").orNull ?: "1.0.0"
    }
    val key = System.getenv("SIGNING_STORE_FILE")
    signingConfigs {
        if (key != null) create("release") {
            storeFile = file(key); storePassword = System.getenv("SIGNING_STORE_PASSWORD")
            keyAlias = System.getenv("SIGNING_KEY_ALIAS"); keyPassword = System.getenv("SIGNING_KEY_PASSWORD")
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
            // Без своего ключа (переменные SIGNING_*) APK подписывается отладочным.
            signingConfig = signingConfigs.getByName(if (key != null) "release" else "debug")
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
