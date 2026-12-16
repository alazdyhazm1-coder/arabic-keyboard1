import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.result.UnresolvedDependencyResult
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.tasks.ClasspathNormalizer
import java.util.jar.JarFile

gradle.projectsEvaluated {
    val phase = System.getenv("UTP_DIAGNOSTICS_PHASE") ?: "missing"
    if (phase != "online" && phase != "offline") {
        error("UTP_DIAGNOSTICS: expected UTP_DIAGNOSTICS_PHASE=online or offline, got '$phase'")
    }
    println("UTP_DIAGNOSTICS_PHASE=$phase")

    val app = gradle.rootProject.findProject(":app")
        ?: error("UTP_DIAGNOSTICS: project :app was not found")
    val connectedTaskProvider = app.tasks.named("connectedDebugAndroidTest")
    val connectedTask = connectedTaskProvider.get()
    val taskType = connectedTask.javaClass.name
    println("UTP_DIAGNOSTICS: connected task = ${connectedTask.path}")
    println("UTP_DIAGNOSTICS: connected task type = $taskType")
    if (!taskType.contains("DeviceProviderInstrumentTestTask")) {
        error("UTP_DIAGNOSTICS: expected AGP DeviceProviderInstrumentTestTask, got $taskType")
    }

    // AGP's DeviceProviderInstrumentTestTask creation action configures its nested
    // TestRunnerFactory.utpDependencies via UtpTestUtils.resolveDependencies(...,
    // project.configurations). Confirm the task actually exposes that UTP holder.
    val runnerFactory = connectedTask.javaClass.methods
        .firstOrNull { it.name == "getTestRunnerFactory" && it.parameterCount == 0 }
        ?.invoke(connectedTask)
        ?: error("UTP_DIAGNOSTICS: DeviceProviderInstrumentTestTask has no TestRunnerFactory")
    val utpDependencies = runnerFactory.javaClass.methods
        .firstOrNull { it.name == "getUtpDependencies" && it.parameterCount == 0 }
        ?.invoke(runnerFactory)
        ?: error("UTP_DIAGNOSTICS: task TestRunnerFactory has no configured UtpDependencies")
    println("UTP_DIAGNOSTICS: task UTP holder = ${utpDependencies.javaClass.name}")

    // This is the configuration created by AGP's maybeCreateUtpConfigurations and
    // consumed by resolveDependencies for the task's UtpDependencies holder.
    // The module coordinate below is a dependency, not the configuration name.
    val configurationName = "unified-test-platform-gradle-work-action"
    val matches = app.configurations.filter { it.name == configurationName }
    if (matches.size != 1 || !matches.single().isCanBeResolved) {
        error(
            "UTP_DIAGNOSTICS: expected exactly one resolvable configuration " +
                "${app.path}:$configurationName; found ${matches.map { "${it.name}(resolvable=${it.isCanBeResolved})" }}"
        )
    }
    val configuration: Configuration = matches.single()
    val directCoordinates = configuration.dependencies
        .filter { it.group != null }
        .map { "${it.group}:${it.name}:${it.version}" }
        .sorted()
    val expectedDirect = "com.android.tools.utp:gradle-work-action:32.4.1"
    if (expectedDirect !in directCoordinates) {
        error(
            "UTP_DIAGNOSTICS: $configurationName does not declare $expectedDirect; " +
                "actual direct dependencies: ${directCoordinates.joinToString()}"
        )
    }
    println("UTP_DIAGNOSTICS: task-to-UTP configuration association verified through AGP task holder and AGP UTP dependency configuration")
    println("UTP_DIAGNOSTICS: configuration = ${app.path}:${configuration.name}")
    println("UTP_DIAGNOSTICS: direct dependencies = ${directCoordinates.joinToString()}")

    // Register a real task with a declared, lazily-resolved classpath input. Gradle
    // resolves this file collection as part of task input snapshotting, under its
    // normal dependency-resolution locking, before the task action executes.
    val utpClasspath = app.objects.fileCollection().from(configuration)
    app.tasks.register("verifyUtpDependencies") {
        group = "verification"
        description = "Resolves and verifies the AGP UTP runtime classpath without starting an emulator."
        inputs.files(utpClasspath)
            .withPropertyName("utpClasspath")
            .withNormalizer(ClasspathNormalizer::class.java)

        doLast {
            // Accessing .files here reads the already-resolved task input; it does
            // not call Configuration.resolve() or initiate a separate resolution.
            val files = utpClasspath.files
            if (files.isEmpty()) {
                error("UTP_DIAGNOSTICS: Gradle supplied an empty UTP task input classpath")
            }

            // The classpath input resolution above has completed before this action.
            // Read the already-resolved graph and artifact view only now.
            val resolution = configuration.incoming.resolutionResult
            val unresolved = resolution.allDependencies.filterIsInstance<UnresolvedDependencyResult>()
            if (unresolved.isNotEmpty()) {
                error(
                    "UTP_DIAGNOSTICS: unresolved transitive dependencies: " +
                        unresolved.joinToString { "${it.requested.displayName}: ${it.failure.message}" }
                )
            }

            val components = resolution.allComponents
                .map { it.id }
                .filterIsInstance<ModuleComponentIdentifier>()
                .map { "${it.group}:${it.module}:${it.version}" }
                .distinct()
                .sorted()
            val artifacts = configuration.incoming.artifacts.artifacts
            if (artifacts.isEmpty()) {
                error("UTP_DIAGNOSTICS: resolved UTP classpath has no artifact metadata")
            }

            val required = listOf(
                "com.android.tools.utp:gradle-work-action:32.4.1",
                "org.junit.platform:junit-platform-launcher:1.13.3",
                "org.junit.platform:junit-platform-engine:1.13.3",
                "org.jetbrains.kotlin:kotlin-stdlib:2.2.10"
            )
            val missingComponents = required.filterNot { it in components }
            if (missingComponents.isNotEmpty()) {
                error("UTP_DIAGNOSTICS: required components missing: ${missingComponents.joinToString()}")
            }

            val cacheRoot = gradle.gradleUserHomeDir.resolve("caches").canonicalFile.toPath()
            val artifactLines = artifacts.map { artifact ->
                val file = artifact.file.canonicalFile
                val path = file.toPath()
                if (!file.isFile || file.length() <= 0L) {
                    error("UTP_DIAGNOSTICS: missing or empty artifact: $file")
                }
                if (!path.startsWith(cacheRoot)) {
                    error("UTP_DIAGNOSTICS: artifact is outside Gradle Cache: $file")
                }
                if (!file.name.endsWith(".jar", ignoreCase = true)) {
                    error("UTP_DIAGNOSTICS: non-JAR artifact in UTP classpath: $file")
                }
                JarFile(file).use { jar ->
                    if (!jar.entries().hasMoreElements()) error("UTP_DIAGNOSTICS: empty JAR: $file")
                }
                "${artifact.id.componentIdentifier.displayName}\t${file.absolutePath}\t${file.length()}"
            }.sorted()

            required.forEach { coordinate ->
                val artifact = artifacts.singleOrNull {
                    it.id.componentIdentifier.displayName == coordinate &&
                        it.file.name.endsWith(".jar", ignoreCase = true)
                } ?: error("UTP_DIAGNOSTICS: required JAR artifact missing: $coordinate")
                println(
                    "UTP_REQUIRED_JAR\t$coordinate\t${artifact.file.canonicalPath}\t${artifact.file.length()}"
                )
            }

            components.forEach { println("UTP_COMPONENT\t$it") }
            artifactLines.forEach { println("UTP_ARTIFACT\t$it") }
            println("UTP_DIAGNOSTICS: resolved component count = ${components.size}")
            println("UTP_DIAGNOSTICS: resolved artifact count = ${artifactLines.size}")
            println("UTP_DIAGNOSTICS: Gradle cache root = ${cacheRoot.toAbsolutePath()}")
            println("UTP_DIAGNOSTICS: all required artifacts verified")
        }
    }
}
