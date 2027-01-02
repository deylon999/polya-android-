plugins {
    id("com.android.application") version "8.13.2" apply false
    id("org.jetbrains.kotlin.android") version "2.2.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.21" apply false
}

// Keep formatting independent of the application and its runtime dependencies.
val kotlinFormatter by
    configurations.creating {
        isCanBeConsumed = false
        isTransitive = false
    }

dependencies { add(kotlinFormatter.name, "com.facebook:ktfmt:0.54:jar-with-dependencies") }

val kotlinSources =
    fileTree(rootDir) {
        include("*.gradle.kts", "app/**/*.gradle.kts", "app/src/**/*.kt")
        exclude("**/build/**", "**/.gradle/**")
    }

fun JavaExec.configureKotlinFormatter() {
    group = "verification"
    classpath = kotlinFormatter
    mainClass.set("com.facebook.ktfmt.cli.Main")
    args("--kotlinlang-style", "--do-not-remove-unused-imports")
    args(kotlinSources.files.sortedBy { it.path }.map { it.absolutePath })
}

tasks.register<JavaExec>("formatKotlin") {
    description = "Format Kotlin sources and Gradle scripts in place."
    configureKotlinFormatter()
}

tasks.register<JavaExec>("checkKotlinFormat") {
    description = "Fail if Kotlin sources or Gradle scripts need formatting."
    configureKotlinFormatter()
    args("--dry-run", "--set-exit-if-changed")
}
