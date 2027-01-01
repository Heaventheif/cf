// Root build: plugin versions come ONLY from gradle/libs.versions.toml.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.detekt) apply false
}

// Detekt: shared config + per-module baselines (Phase 4.4 — restored build integrity).
subprojects {
    apply(plugin = "io.gitlab.arturbosch.detekt")

    configure<io.gitlab.arturbosch.detekt.extensions.DetektExtension> {
        buildUponDefaultConfig = true
        config.setFrom(rootProject.files("$rootDir/quality/detekt.yml"))
        // The committed baseline holds the PRE-EXISTING findings; the config's
        // build.maxIssues=0 means no NEW issues pass.
        baseline = file("$projectDir/detekt-baseline.xml")
        source.setFrom("src/main/kotlin")
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Quality gates documented in quality/README.md (restored here so the documented
// `./gradlew depCheck` / `archCheck` / `qualityCheck` entry points actually exist).
// ─────────────────────────────────────────────────────────────────────────────

/**
 * The ALLOWED module dependency graph (quality/README.md § "Module dependency rules").
 * Changing an edge requires updating this table, quality/README.md and
 * documents/ARCHITECTURE.md together — `./gradlew depCheck` fails any edge not listed.
 */
val allowedDeps = mapOf(
    ":core-model" to emptyList<String>(),                 // pure Kotlin, no Android
    ":core-ui" to listOf(":core-model"),
    ":media" to listOf(":core-model"),                    // no Compose/View (archCheck)
    ":data" to listOf(":core-model"),
    ":feature" to listOf(":core-model", ":core-ui", ":media"),   // NOT :data (Phase 2 WP1)
    ":app" to listOf(":core-model", ":core-ui", ":data", ":feature", ":media"),   // composition root
)

/**
 * Every `project(...)` edge in a module build script: the plain, named-argument and legacy map
 * forms, across line breaks. `//` comments are stripped before matching. This is a tripwire,
 * not a proof — an edge hidden behind a convention plugin or a helper function is invisible here.
 */
val projectDepRegex = Regex("""project\(\s*(?:path\s*=\s*|mapOf\(\s*["]path["]\s*to\s*)?["](:[^"]+)["]""")

/** Every module path named in a `project(...)` call inside [buildScript] (`//` comments stripped). */
fun projectDependencies(buildScript: String): Set<String> {
    val withoutComments = buildScript.lines().joinToString("\n") { it.substringBefore("//") }
    return projectDepRegex.findAll(withoutComments).map { it.groupValues[1] }.toSet()
}

/** Fails on any project() edge outside [allowedDeps] (scans each module's build.gradle.kts). */
tasks.register("depCheck") {
    group = "verification"
    description = "Module dependency graph conformance (quality/README.md)."
    doLast {
        val violations = mutableListOf<String>()
        subprojects.forEach { sub ->
            val allowed = allowedDeps[sub.path].orEmpty()
            val buildFile = sub.file("build.gradle.kts")
            if (buildFile.exists()) {
                projectDependencies(buildFile.readText()).forEach { dep ->
                    if (dep !in allowed) {
                        violations += "${sub.path} -> $dep (allowed: ${allowed.joinToString().ifEmpty { "none" }})"
                    }
                }
            }
        }
        if (violations.isNotEmpty()) {
            throw GradleException(
                "depCheck: illegal module dependencies (update allowedDeps + quality/README.md together):\n  " +
                    violations.joinToString("\n  "),
            )
        }
        logger.lifecycle("depCheck: module graph conforms to quality/README.md.")
    }
}

/**
 * :media purity: the engine module must never import UI toolkits (Compose, widget,
 * recycler). The `android.view` package is banned EXCEPT the graphics/vsync surface
 * primitives the GL/MediaCodec engine needs (quality/README.md § "media purity").
 */
val allowedAndroidViewImports = setOf(
    // Surface family: the GL engine renders into a Surface obtained from a
    // SurfaceView/SurfaceHolder supplied by :feature/:app.
    "android.view.Surface",
    "android.view.SurfaceHolder",
    "android.view.SurfaceView",
    // Vsync/refresh pacing for the preview loop.
    "android.view.Choreographer",
    // Display refresh-rate queries (PreviewTuning).
    "android.view.Display",
)

/** True when the trimmed import line is a banned UI-toolkit import in :media. */
fun isBannedMediaImport(trimmed: String): Boolean = isBannedMediaLine(trimmed)

private val stringLiteral = Regex("\"(?:\\\\.|[^\"\\\\])*\"")

private val androidViewReference = Regex("android\\.view\\.[A-Za-z0-9_]+")

/**
 * True when a trimmed source line imports OR fully qualifies a banned UI-toolkit class in
 * :media. An import is judged by its name; any other line by its code with comments and string
 * literals removed, so `android.widget.Toast.makeText(...)` cannot slip past as a non-import.
 */
fun isBannedMediaLine(trimmed: String): Boolean {
    // Real imports start with "import "; the old prefixes never matched a Kotlin import
    // (the gate was blind to every Compose/widget/RecyclerView import in :media).
    if (trimmed.startsWith("import ")) return bannedUiToolkitFqn(trimmed.removePrefix("import ").trim())
    val code = trimmed.substringBefore("//").replace(stringLiteral, "\"\"")
    val uiToolkitPrefixes = listOf("androidx.compose.", "android.widget.", "android.recyclerview.")
    if (uiToolkitPrefixes.any { code.contains(it) }) return true
    // android.view.* is banned unless explicitly allow-listed above.
    return androidViewReference.findAll(code).any { it.value !in allowedAndroidViewImports }
}

private fun bannedUiToolkitFqn(fqn: String): Boolean {
    val uiToolkitPrefixes = listOf("androidx.compose.", "android.widget.", "android.recyclerview.")
    if (uiToolkitPrefixes.any { fqn.startsWith(it) }) return true
    if (!fqn.startsWith("android.view.")) return false
    return fqn !in allowedAndroidViewImports
}

tasks.register("archCheck") {
    group = "verification"
    description = ":media must not import UI toolkits (quality/README.md)."
    doLast {
        val bad = mutableListOf<String>()
        File(rootDir, "media/src").walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { f ->
                f.useLines { lines ->
                    lines.forEach { line ->
                        val t = line.trim()
                        if (isBannedMediaLine(t)) {
                            bad += "${f.relativeTo(rootDir)}: $t"
                        }
                    }
                }
            }
        if (bad.isNotEmpty()) {
            throw GradleException(
                "archCheck: :media must not import or fully qualify UI toolkits " +
                    "(android.view allow-list: ${allowedAndroidViewImports.joinToString()}):\n  " +
                    bad.joinToString("\n  "),
            )
        }
        logger.lifecycle("archCheck: :media is free of UI-toolkit imports.")
    }
}

/**
 * Forbidden cross-layer imports (Phase 0 baseline safeguards + Phase 1 feature boundary;
 * documents/ARCHITECTURE.md). :feature may use :media only through the stable
 * app.clipforge.media.api contracts — implementation packages are banned.
 */
val forbiddenLayerImports = mapOf(
    ":core-model" to listOf("android.", "androidx."),
    ":core-ui" to listOf("app.clipforge.data.", "app.clipforge.feature.", "app.clipforge.media."),
    ":data" to listOf("app.clipforge.feature.", "app.clipforge.media."),
    ":media" to listOf("app.clipforge.feature.", "app.clipforge.data."),
    ":feature" to listOf("app.clipforge.data.", "app.clipforge.media."),
)

/** Prefixes that stay allowed although a broader banned prefix matches them. */
val allowedLayerImportExceptions = mapOf(
    ":feature" to listOf("app.clipforge.media.api."),
)

/**
 * Scans a Kotlin file line by line for banned layer references, carrying comment and
 * raw-string state ACROSS lines. The previous per-line `startsWith("*")` heuristic scanned
 * prose inside `/* … */` as code (false positives) and treated every string containing a
 * banned prefix — e.g. the URL host `schemas.android.com` — as a reference.
 *
 *  - import: the imported FQN is checked against the banned / exception prefixes;
 *  - code:   a banned prefix at an identifier boundary is a reference
 *            (`android.util.Log` yes, `com.example.android.util` no);
 *  - string: a literal is a reference only when it STARTS with a banned prefix, so
 *            `Class.forName("app.clipforge.data.X")` stays visible while URLs do not match.
 *
 * Raw strings (`"""…"""`, multi-line prose) are not scanned. Every predicate is exercised by
 * `./gradlew gateSelfCheck`; extend that task whenever a rule here changes.
 */
class LayerReferenceScanner(
    private val banned: List<String>,
    private val exceptions: List<String>,
) {
    private var blockDepth = 0
    private var inRawString = false

    /** The violations on this line, de-duplicated, in source order. */
    fun scan(line: String): List<String> {
        val found = linkedSetOf<String>()
        val code = StringBuilder()
        var i = 0
        while (i < line.length) {
            if (blockDepth > 0) {                               // inside /* … */ (nestable in Kotlin)
                val open = line.indexOf("/*", i)
                val close = line.indexOf("*/", i)
                when {
                    close < 0 -> return finish(found, code)     // the comment runs past the line end
                    open in 0 until close -> { blockDepth++; i = open + 2 }
                    else -> { blockDepth--; i = close + 2 }
                }
                continue
            }
            if (inRawString) {                                  // inside a """ … """ raw string
                val end = line.indexOf("\"\"\"", i)
                if (end < 0) return finish(found, code)
                inRawString = false
                i = end + 3
                continue
            }
            when {
                line.startsWith("/*", i) -> { blockDepth = 1; i += 2 }
                line.startsWith("//", i) -> i = line.length    // line comment
                line.startsWith("\"\"\"", i) -> { inRawString = true; i += 3 }
                line[i] == '"' -> {                             // line string literal
                    var j = i + 1
                    while (j < line.length && line[j] != '"') {
                        if (line[j] == '\\') j++
                        j++
                    }
                    literal(line.substring(i + 1, minOf(j, line.length)), found)
                    i = j + 1
                }
                line[i] == '\'' -> {                            // char literal ('"', '\\', …)
                    var j = i + 1
                    while (j < line.length && line[j] != '\'') {
                        if (line[j] == '\\') j++
                        j++
                    }
                    i = j + 1
                }
                else -> { code.append(line[i]); i++ }
            }
        }
        return finish(found, code)
    }

    private fun finish(found: MutableSet<String>, code: StringBuilder): List<String> {
        val text = code.toString().trim()
        if (text.startsWith("import ")) {
            val fqn = text.removePrefix("import ").trim()
            if (isBanned(fqn)) found += "import $fqn"
        } else {
            banned.forEach { prefix ->
                var idx = text.indexOf(prefix)
                while (idx >= 0) {
                    if (isReference(text, idx, prefix)) found += "fully-qualified $prefix reference"
                    idx = text.indexOf(prefix, idx + 1)
                }
            }
        }
        return found.toList()
    }

    private fun isBanned(name: String): Boolean =
        banned.any { name.startsWith(it) } && exceptions.none { name.startsWith(it) }

    /** A banned prefix sitting at an identifier boundary, i.e. not inside a longer dotted name. */
    private fun isReference(text: String, idx: Int, prefix: String): Boolean {
        val before = if (idx == 0) ' ' else text[idx - 1]
        val after = text.getOrNull(idx + prefix.length) ?: return false
        val startsToken = !(before.isLetterOrDigit() || before == '.' || before == '_' || before == '$')
        val continuesToken = after.isLetter() || after == '_'
        return startsToken && continuesToken && exceptions.none { text.startsWith(it, idx) }
    }

    /** String literal: only a literal that BEGINS with a banned prefix counts as a reference. */
    private fun literal(content: String, found: MutableSet<String>) {
        val value = content.trim()
        if (isBanned(value)) found += "string reference $value"
    }
}

tasks.register("boundaryCheck") {
    group = "verification"
    description = "Forbidden cross-layer imports (quality/README.md)."
    doLast {
        val violations = linkedSetOf<String>()
        forbiddenLayerImports.forEach { (module, banned) ->
            val src = File(rootDir, "${module.removePrefix(":")}/src/main")
            if (!src.exists()) return@forEach
            val scanner = LayerReferenceScanner(banned, allowedLayerImportExceptions[module].orEmpty())
            src.walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .forEach { f ->
                    f.useLines { lines ->
                        lines.forEachIndexed { index, line ->
                            scanner.scan(line).forEach { kind ->
                                violations += "${f.relativeTo(rootDir)}:${index + 1}: $kind"
                            }
                        }
                    }
                }
        }
        if (violations.isNotEmpty()) {
            throw GradleException(
                "boundaryCheck: forbidden cross-layer imports:\n  " + violations.joinToString("\n  "),
            )
        }
        logger.lifecycle("boundaryCheck: layer boundaries conform to quality/README.md.")
    }
}

/** Advisory ktfmt wrapper (fails only with CLIPFORGE_KTFMT_STRICT=1; self-skips offline). */
val ktfmtCheckTask = tasks.register<Exec>("ktfmtCheck") {
    group = "verification"
    description = "ktfmt_check.sh wrapper (advisory unless CLIPFORGE_KTFMT_STRICT=1)."
    workingDir(rootDir)
    commandLine("bash", "quality/ktfmt_check.sh", rootDir.absolutePath)
    // Never fail the gate just because the wrapper script is absent from a checkout.
    onlyIf { File(rootDir, "quality/ktfmt_check.sh").isFile }
}

/**
 * The gates are regex / state-machine code that once went blind without anyone noticing
 * (see isBannedMediaImport). This task runs their predicates against synthetic inputs so a
 * regression in the gate LOGIC fails the build instead of silently letting violations through.
 * Extend it whenever a gate rule changes.
 */
tasks.register("gateSelfCheck") {
    group = "verification"
    description = "Exercises the quality-gate predicates against synthetic inputs."
    doLast {
        fun expect(condition: Boolean, what: String) = check(condition) { "gateSelfCheck: $what" }
        // The SAME function depCheck uses — the self-check exercises the real code path.
        fun edges(buildScript: String): Set<String> = projectDependencies(buildScript)

        // :media purity (archCheck)
        expect(isBannedMediaImport("import androidx.compose.runtime.Composable"), "a Compose import is banned in :media")
        expect(isBannedMediaImport("import android.widget.Button"), "a widget import is banned in :media")
        expect(isBannedMediaImport("import android.view.View"), "android.view.View is not on the allow-list")
        expect(!isBannedMediaImport("import android.view.Surface"), "Surface is on the allow-list")
        expect(!isBannedMediaImport("import android.graphics.Bitmap"), "android.graphics is engine domain")
        expect(!isBannedMediaImport("val x = 1 // import android.widget.Button"), "non-import lines are ignored")
        expect(isBannedMediaImport("android.widget.Toast.makeText(ctx, \"x\", 0).show()"), "a fully-qualified widget reference is banned in :media")
        expect(isBannedMediaImport("val view = android.view.View(ctx)"), "a fully-qualified android.view.View reference is banned in :media")
        expect(!isBannedMediaImport("val name = \"android.widget.Button\""), "string literals are not references")
        expect(!isBannedMediaImport("val s = android.view.Surface::class.java"), "an allow-listed android.view reference passes")

        // Layer boundaries (boundaryCheck) — the :feature rules
        fun featureScanner() = LayerReferenceScanner(
            listOf("app.clipforge.data.", "app.clipforge.media."),
            listOf("app.clipforge.media.api."),
        )
        expect(featureScanner().scan("import app.clipforge.data.ProjectRepository").isNotEmpty(), "a :data import in :feature is banned")
        expect(featureScanner().scan("import app.clipforge.media.api.MediaProbing").isEmpty(), "the media.api exception holds for imports")
        expect(featureScanner().scan("val repo = app.clipforge.data.ProjectRepository()").size == 1, "a code reference is flagged exactly once")
        expect(featureScanner().scan("val port = app.clipforge.media.api.MediaProbing").isEmpty(), "the media.api exception holds for code references")
        val commented = featureScanner()
        expect(
            commented.scan("/*").isEmpty() &&
                commented.scan("historically imported app.clipforge.data.ProjectRepository here").isEmpty() &&
                commented.scan("*/").isEmpty(),
            "prose inside a block comment is not a reference",
        )
        val inline = featureScanner()
        expect(
            inline.scan("val x = 1 /* app.clipforge.data.X */ val y = app.clipforge.media.api.P").isEmpty(),
            "an inline block comment is skipped and the exception still holds after it",
        )
        expect(featureScanner().scan("import app.clipforge.data.ProjectRepository // keep").size == 1, "an import with a trailing comment is still an import")

        // Layer boundaries — the :core-model rules (platform ban)
        fun coreModelScanner() = LayerReferenceScanner(listOf("android.", "androidx."), emptyList())
        expect(coreModelScanner().scan("val url = \"https://schemas.android.com/apk/res/android\"").isEmpty(), "a URL literal is not a reference")
        expect(coreModelScanner().scan("Class.forName(\"android.content.Context\")").isNotEmpty(), "a reflection literal IS a reference")
        expect(coreModelScanner().scan("val x = com.example.android.util.Foo").isEmpty(), "a longer dotted name is not the platform package")
        expect(coreModelScanner().scan("android.util.Log.d(\"t\", \"m\")").size == 1, "a platform reference is flagged exactly once")
        expect(coreModelScanner().scan("val s = \"// not a comment: android.util.Log\" + android.util.Log.d").size == 1, "a // inside a string does not hide the rest of the line")

        // Module dependency rules (depCheck)
        expect(edges("implementation(project(\":core-model\"))") == setOf(":core-model"), "plain project() edge")
        expect(edges("implementation(project(\n    \":core-model\",\n))") == setOf(":core-model"), "multi-line project() edge")
        expect(edges("implementation(project(path = \":data\"))") == setOf(":data"), "named-argument project() edge")
        expect(edges("implementation(project(mapOf(\"path\" to \":media\")))") == setOf(":media"), "legacy map project() edge")
        expect(edges("// implementation(project(\":data\"))").isEmpty(), "a commented-out edge is ignored")

        logger.lifecycle("gateSelfCheck: every gate predicate behaves as documented in quality/README.md.")
    }
}

/** The documented one-shot gate: detekt (all modules) + depCheck + archCheck + boundaryCheck + gateSelfCheck + ktfmt. */
tasks.register("qualityCheck") {
    group = "verification"
    description = "detekt + depCheck + archCheck + boundaryCheck + gateSelfCheck + ktfmt wrapper (advisory unless CLIPFORGE_KTFMT_STRICT=1)."
    dependsOn("depCheck", "archCheck", "boundaryCheck", "gateSelfCheck")
    subprojects.forEach { sub -> dependsOn("${sub.path}:detekt") }
    dependsOn(ktfmtCheckTask)
}
