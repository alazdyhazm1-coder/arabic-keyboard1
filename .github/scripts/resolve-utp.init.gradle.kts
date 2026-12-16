import org.gradle.api.artifacts.ExternalModuleDependency
import org.gradle.api.artifacts.result.UnresolvedDependencyResult
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import java.util.jar.JarFile

gradle.projectsEvaluated {
    val phase = System.getenv("UTP_DIAGNOSTICS_PHASE") ?: "missing"
    if (phase != "online" && phase != "offline") {
        error("UTP_DIAGNOSTICS: expected UTP_DIAGNOSTICS_PHASE=online or offline, got '$phase'")
    }
    println("UTP_DIAGNOSTICS_PHASE=$phase")

    val app = gradle.rootProject.findProject(":app")
        ?: error("UTP_DIAGNOSTICS: project :app was not found")
    val taskName = "connectedDebugAndroidTest"
    if (taskName !in app.tasks.names) {
        error("UTP_DIAGNOSTICS: AGP did not register :app:$taskName")
    }
    val connectedTask = app.tasks.named(taskName).get()

    val taskType = connectedTask.javaClass.name
    println("UTP_DIAGNOSTICS: task = ${connectedTask.path}")
    println("UTP_DIAGNOSTICS: task type = $taskType")
    if (!taskType.contains("DeviceProviderInstrumentTestTask")) {
        error(
            "UTP_DIAGNOSTICS: :app:$taskName is not the AGP " +
                "DeviceProviderInstrumentTestTask that creates and uses UTP configurations; " +
                "actual task type = $taskType"
        )
    }
    connectedTask.actions.forEachIndexed { index, action ->
        println("UTP_TASK_ACTION[$index] ${action.javaClass.name}")
    }

    // AGP's DeviceProviderInstrumentTestTask creation path calls
    // UtpDependencyUtils.maybeCreateUtpConfigurations(project), then resolves
    // UtpDependencies for the task. The configuration name is not a module name.
    // Configuration: unified-test-platform-gradle-work-action
    // Module: com.android.tools.utp:gradle-work-action:32.4.1
    val configurationName = "unified-test-platform-gradle-work-action"
    val candidates = app.configurations.filter { it.name == configurationName }
    if (candidates.size != 1 || !candidates.single().isCanBeResolved) {
        error(
            "UTP_DIAGNOSTICS: expected exactly one resolvable :app configuration " +
                "named '$configurationName'; found ${candidates.map { "${it.name}(resolvable=${it.isCanBeResolved})" }}"
        )
    }
    val configuration = candidates.single()
    println("UTP_DIAGNOSTICS: configuration path = ${app.path}:${configuration.name}")

    val directModules = configuration.dependencies
        .filterIsInstance<ExternalModuleDependency>()
        .map { "${it.group}:${it.name}:${it.version}" }
        .sorted()
    println("UTP_DIAGNOSTICS: direct module dependencies = ${directModules.joinToString()}")

    // Force actual artifact resolution; task planning or metadata inspection is insufficient.
    val resolvedFiles = configuration.resolve()
    if (resolvedFiles.isEmpty()) {
        error("UTP_DIAGNOSTICS: Configuration.resolve() returned no files")
    }

    val resolutionResult = configuration.incoming.resolutionResult
    val unresolved = resolutionResult.allDependencies.filterIsInstance<UnresolvedDependencyResult>()
    if (unresolved.isNotEmpty()) {
        error(
            "UTP_DIAGNOSTICS: unresolved transitive dependencies: " +
                unresolved.joinToString { "${it.requested.displayName}: ${it.failure.message}" }
        )
    }

    val components = resolutionResult.allComponents
        .map { it.id }
        .filterIsInstance<ModuleComponentIdentifier>()
        .sortedBy { "${it.group}:${it.module}:${it.version}" }

    fun hasModule(group: String, module: String, version: String): Boolean =
        components.any { it.group == group && it.module == module && it.version == version }

    val required = listOf(
        Triple("com.android.tools.utp", "gradle-work-action", "32.4.1"),
        Triple("org.junit.platform", "junit-platform-launcher", "1.13.3"),
        Triple("org.junit.platform", "junit-platform-engine", "1.13.3"),
        Triple("org.jetbrains.kotlin", "kotlin-stdlib", "2.2.10")
    )
    val missing = required.filterNot { (group, module, version) -> hasModule(group, module, version) }
    if (missing.isNotEmpty()) {
        error(
            "UTP_DIAGNOSTICS: required modules missing from the resolved graph: " +
                missing.joinToString { "${it.first}:${it.second}:${it.third}" }
        )
    }

    val artifactResults = configuration.incoming.artifacts.artifacts
    if (artifactResults.isEmpty()) {
        error("UTP_DIAGNOSTICS: the resolved configuration contains no artifact files")
    }

    val cacheRoot = gradle.gradleUserHomeDir.resolve("caches").canonicalFile.toPath()
    val resolvedPaths = resolvedFiles.map { it.canonicalFile.toPath() }.toSet()
    val artifactPaths = artifactResults.map { it.file.canonicalFile.toPath() }.toSet()
    if (resolvedPaths != artifactPaths) {
        error(
            "UTP_DIAGNOSTICS: Configuration.resolve() files do not match incoming.artifacts files; " +
                "resolve=${resolvedPaths.size}, artifacts=${artifactPaths.size}"
        )
    }

    components.forEach { println("UTP_COMPONENT	${it.group}:${it.module}:${it.version}") }

    val artifactLines = artifactResults.map { artifact ->
        val file = artifact.file.canonicalFile
        val path = file.toPath()
        if (!file.isFile || file.length() <= 0L) {
            error("UTP_DIAGNOSTICS: missing or empty artifact file: $file")
        }
        if (!path.startsWith(cacheRoot)) {
            error("UTP_DIAGNOSTICS: artifact is outside Gradle Cache: $file")
        }
        if (!file.name.endsWith(".jar", ignoreCase = true)) {
            error("UTP_DIAGNOSTICS: unexpected non-JAR artifact in UTP classpath: $file")
        }
        JarFile(file).use { jar ->
            if (!jar.entries().hasMoreElements()) {
                error("UTP_DIAGNOSTICS: empty JAR archive: $file")
            }
        }
        "${artifact.id.componentIdentifier.displayName}	${file.absolutePath}	${file.length()}"
    }.sorted()
    artifactLines.forEach { println("UTP_ARTIFACT	$it") }

    required.forEach { (group, module, version) ->
        val artifact = artifactResults.singleOrNull {
            val id = it.id.componentIdentifier as? ModuleComponentIdentifier
            id != null && id.group == group && id.module == module && id.version == version &&
                it.file.name.endsWith(".jar", ignoreCase = true)
        } ?: error("UTP_DIAGNOSTICS: required JAR not found for $group:$module:$version")
        println("UTP_REQUIRED_JAR	$group:$module:$version	${artifact.file.canonicalPath}	${artifact.file.length()}")
    }

    println("UTP_DIAGNOSTICS: resolved component count = ${components.size}")
    println("UTP_DIAGNOSTICS: resolved artifact count = ${artifactLines.size}")
    println("UTP_DIAGNOSTICS: Gradle cache root = ${cacheRoot.toAbsolutePath()}")
    println("UTP_DIAGNOSTICS: all required artifacts verified")
}
