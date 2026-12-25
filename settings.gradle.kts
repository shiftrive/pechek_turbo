pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io") { content { includeGroup("com.github.DantSu"); includeGroup("com.github.mik3y") } }
    }
}
rootProject.name = "pechek_turbo"
include(":app")

// The private checkout lives outside Turbo. Gradle never needs a GitHub token.
val stylesRevision = file("gradle/pechek-core.rev").readText().trim()
require(stylesRevision.matches(Regex("[0-9a-f]{40}")))
val coreDir = file(providers.gradleProperty("pechekCoreDir").orElse("../pechek-core").get()).canonicalFile
check(coreDir.resolve(".git").exists()) {
    "Missing private pechek-core checkout. See docs/CORE.md (expected $stylesRevision)."
}
fun coreGit(vararg args: String) = providers.exec {
    commandLine("git", "-C", coreDir.absolutePath, *args)
}.standardOutput.asText.get().trim()
check(coreGit("rev-parse", "HEAD") == stylesRevision &&
    coreGit("status", "--porcelain", "--untracked-files=normal", "--", ".", ":!.kotlin").isBlank()) {
    "Expected a clean pechek-core checkout at $stylesRevision. See docs/CORE.md."
}
includeBuild(coreDir) {
    dependencySubstitution {
        substitute(module("pechek.core:styles")).using(project(":styles"))
    }
}
