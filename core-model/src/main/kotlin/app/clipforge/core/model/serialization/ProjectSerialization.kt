package app.clipforge.core.model.serialization

import app.clipforge.core.model.project.Canvas
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.ProjectSchemaVersion
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.project.VideoTrack
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Versioned JSON serialization for projects. `ignoreUnknownKeys` so newer files open (unknown
 * fields go to `extras` where possible). `ProjectMigrator` upgrades older schemas step by
 * step.
 */
object ProjectSerialization {

    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
        isLenient = true
    }

    fun serialize(project: EditorProject): String {
        val tree = json.encodeToJsonElement(EditorProject.serializer(), project)
        val flattened = ExtrasRoundTrip.flattenExtras(tree, EditorProject.serializer().descriptor)
        return json.encodeToString(JsonElement.serializer(), flattened)
    }

    /** Deepest object / array nesting a project file may contain; a real project stays far below it. */
    const val MAX_NESTING_DEPTH = 64

    /**
     * Refuses an element nested deeper than [MAX_NESTING_DEPTH]. The walk is iterative, so the
     * check cannot overflow on the input it refuses; the tree encoders downstream are recursive:
     * a 100 000-deep unknown key deserializes and then overflows the stack on the next save.
     */
    internal fun requireShallow(element: JsonElement): Unit {
        val pending = ArrayDeque<Pair<JsonElement, Int>>()
        pending.addLast(element to 1)
        while (pending.isNotEmpty()) {
            val (current, depth) = pending.removeLast()
            if (depth > MAX_NESTING_DEPTH) {
                throw ProjectFormatException("Project file is nested deeper than $MAX_NESTING_DEPTH levels.")
            }
            when (current) {
                is JsonObject -> current.values.forEach { pending.addLast(it to depth + 1) }
                is JsonArray -> current.forEach { pending.addLast(it to depth + 1) }
                else -> Unit
            }
        }
    }

    fun deserialize(raw: String): EditorProject {
        val element = json.parseToJsonElement(raw).jsonObject
        requireShallow(element)
        val version = versionOf(element["metadata"]?.jsonObject?.get("schemaVersion"))
            ?: throw ProjectFormatException("Missing metadata.schemaVersion")
        if (version > ProjectSchemaVersion.CURRENT) {
            throw ProjectVersionException(version, ProjectSchemaVersion.CURRENT)
        }
        val migrated = ProjectMigrator.migrate(element, version)
        // Unknown keys survive the load (into `extras`) instead of being dropped by ignoreUnknownKeys.
        val normalized = ExtrasRoundTrip.collectUnknownKeys(migrated, EditorProject.serializer().descriptor)
        return json.decodeFromJsonElement(EditorProject.serializer(), normalized)
    }

    // Envelope for on-disk files: payload + recovery info

    @Serializable
    data class ProjectFile(
        val formatVersion: Int = ProjectSchemaVersion.CURRENT,
        val project: EditorProject,
    )

    fun serializeFile(project: EditorProject): String {
        val tree = json.encodeToJsonElement(ProjectFile.serializer(), ProjectFile(project = project))
        val flattened = ExtrasRoundTrip.flattenExtras(tree, ProjectFile.serializer().descriptor)
        return json.encodeToString(JsonElement.serializer(), flattened)
    }

    fun deserializeFile(raw: String): EditorProject {
        val element = json.parseToJsonElement(raw).jsonObject
        requireShallow(element)
        val envelopeVersion = versionOf(element["formatVersion"])
            ?: versionOf(element["metadata"]?.jsonObject?.get("schemaVersion"))
            ?: throw ProjectFormatException("Missing formatVersion")
        requireSupportedVersion(envelopeVersion)
        val payload = element["project"]?.jsonObject ?: element
        // M8: the payload's OWN metadata.schemaVersion describes the payload shape. A wrapped
        // file can carry formatVersion=CURRENT while the inner project is still older; the old
        // code migrated by the ENVELOPE version only and skipped the migration (the loaded
        // project then still reported the old schemaVersion). A newer inner version is rejected
        // the same way a newer envelope is.
        val innerVersion = versionOf(payload["metadata"]?.jsonObject?.get("schemaVersion"))
        val version = innerVersion ?: envelopeVersion
        requireSupportedVersion(version)
        val migrated = ProjectMigrator.migrate(payload, version)
        // Unknown keys survive the load (into `extras`) instead of being dropped by ignoreUnknownKeys.
        val normalized = ExtrasRoundTrip.collectUnknownKeys(migrated, EditorProject.serializer().descriptor)
        return json.decodeFromJsonElement(EditorProject.serializer(), normalized)
    }

    /**
     * Schema version of a JSON primitive: an integer, or an integral number a foreign writer
     * serialized as `3.0`. Null for anything else (missing, fractional, textual).
     */
    private fun versionOf(element: JsonElement?): Int? {
        val content = (element as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return null
        content.toIntOrNull()?.let { return it }
        val asDouble = content.toDoubleOrNull() ?: return null
        val integral = asDouble == kotlin.math.floor(asDouble)
        val inRange = asDouble in Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble()
        return if (asDouble.isFinite() && integral && inRange) asDouble.toInt() else null
    }

    private fun requireSupportedVersion(version: Int) {
        if (version > ProjectSchemaVersion.CURRENT) {
            throw ProjectVersionException(version, ProjectSchemaVersion.CURRENT)
        }
    }
}

class ProjectFormatException(message: String, cause: Throwable? = null) : Exception(message, cause)
class ProjectVersionException(val fileVersion: Int, val appVersion: Int) :
    Exception("Project file schema v$fileVersion is newer than supported v$appVersion")

/**
 * Step-by-step schema migration. Each step transforms the raw JSON tree. v1 (dummy legacy) →
 * v2: adds canvas.aspectRatio when missing.
 */
object ProjectMigrator {

    private val steps: Map<Int, (JsonElement) -> JsonElement> = mapOf(
        1 to { element -> step1To2(element) },
        2 to { element -> step2To3(element) },
    )

    fun migrate(element: JsonElement, fromVersion: Int): JsonElement {
        var current = element
        var version = fromVersion
        while (version < ProjectSchemaVersion.CURRENT) {
            val step = steps[version]
                ?: throw ProjectFormatException("No migration path from schema v$version")
            current = step(current)
            version++
        }
        return current
    }

    private fun step1To2(element: JsonElement): JsonElement {
        val obj = element.jsonObject.toMutableMap()
        // v1 had no canvas field; give it the default.
        if (!obj.containsKey("canvas")) {
            obj["canvas"] = Json.encodeToJsonElement(Canvas.serializer(), Canvas())
        }
        // Stamp the new schema version into metadata so the loaded project reports v2.
        obj["metadata"]?.jsonObject?.let { meta ->
            val metaObj = meta.toMutableMap()
            metaObj["schemaVersion"] = kotlinx.serialization.json.JsonPrimitive(2)
            obj["metadata"] = kotlinx.serialization.json.JsonObject(metaObj)
        }
        return kotlinx.serialization.json.JsonObject(obj)
    }

    // v2 → v3: keyframes/transitions gained optional fields; nothing to inject — just stamp the
    // version so opened projects report v3.
    private fun step2To3(element: JsonElement): JsonElement {
        val obj = element.jsonObject.toMutableMap()
        obj["metadata"]?.jsonObject?.let { meta ->
            val metaObj = meta.toMutableMap()
            metaObj["schemaVersion"] = kotlinx.serialization.json.JsonPrimitive(3)
            obj["metadata"] = kotlinx.serialization.json.JsonObject(metaObj)
        }
        return kotlinx.serialization.json.JsonObject(obj)
    }
}

// Test data factory

object TestProjects {
    fun sampleProject(name: String = "Test Project"): EditorProject {
        val source = VideoSource(
            id = "src-1", uri = "content://media/external/video/1",
            displayName = "sample.mp4", durationUs = 10_000_000L,
            width = 1920, height = 1080, fps = 30.0, hasAudio = true,
        )
        val clip = VideoClip(
            id = "clip-1", trackId = "track-1", sourceRef = "src-1",
            sourceInUs = 0L, sourceOutUs = 10_000_000L, timelineStartUs = 0L,
        )
        val track = VideoTrack(id = "track-1", clips = listOf(clip))
        return EditorProject(
            metadata = ProjectMetadata(
                projectId = "project-1", name = name,
                createdAt = 1_700_000_000_000L, updatedAt = 1_700_000_000_000L,
            ),
            mediaSources = app.clipforge.core.model.project.MediaSources(videos = listOf(source)),
            timeline = Timeline(videoTracks = listOf(track)),
            canvas = Canvas.from(Canvas.AspectRatio.R16_9),
        )
    }
}
