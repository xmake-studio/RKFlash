pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "RKFlash"
include(":core", ":desktop")
// Android-часть подключается только там, где есть Android SDK (в Linux-сборке он не нужен).
val hasSdk = file("local.properties").let { it.isFile && "sdk.dir" in it.readText() } || System.getenv("ANDROID_HOME") != null
if (hasSdk) include(":app")
