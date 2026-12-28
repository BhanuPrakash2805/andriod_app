pluginManagement {
    repositories {
        google()
        // Public mirror of Maven Central. GitHub Actions runners often get HTTP 429 from repo.maven.apache.org.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        // sherpa-onnx on-device speech engine.
        maven("https://jitpack.io")
    }
}
rootProject.name = "Aura AI"
include(":app")
