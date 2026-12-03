// Gradle init script for the CI image (ci/Dockerfile): `prefetchDependencies` downloads every
// library the build's configurations resolve (plugins come with configuring the build), without
// compiling anything. Configurations that can't be resolved on their own (variant-aware ones
// without attributes) are skipped. Run with --no-configuration-cache.

allprojects {
    val configurations = configurations
    tasks.register("prefetchDependencies") {
        notCompatibleWithConfigurationCache("resolves configurations while it runs")
        doLast {
            var resolved = 0
            configurations.filter { it.isCanBeResolved }.forEach { configuration ->
                if (runCatching { configuration.resolve() }.isSuccess) resolved++
            }
            println("${path}: $resolved configurations resolved")
        }
    }
}
