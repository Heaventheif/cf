package app.clipforge.core.model.serialization

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** `extras` actually preserves unknown JSON fields. */
class ExtrasRoundTripTest {

    private val json = ProjectSerialization.json

    /** Envelope string for [project] with [mutateProjectObj] applied to the
     *  serialized "project" JSON object (add/remove keys at will). */
    private fun envelope(
        project: app.clipforge.core.model.project.EditorProject = TestProjects.sampleProject("E"),
        mutateProjectObj: (MutableMap<String, JsonElement>) -> Unit,
    ): String {
        val tree = json.encodeToJsonElement(
            ProjectSerialization.ProjectFile.serializer(),
            ProjectSerialization.ProjectFile(project = project),
        ).jsonObject
        val projectObj = tree["project"]!!.jsonObject.toMutableMap()
        mutateProjectObj(projectObj)
        val envelope = tree.toMutableMap()
        envelope["project"] = JsonObject(projectObj)
        return json.encodeToString(JsonElement.serializer(), JsonObject(envelope))
    }

    @Test
    fun `unknown root keys survive the round trip`() {
        val raw = envelope { it["futureRootKey"] = JsonObject(mapOf("level" to JsonPrimitive(2))) }
        val restored = ProjectSerialization.deserializeFile(raw)

        // Unknown root key was captured into extras…
        assertEquals(
            JsonObject(mapOf("level" to JsonPrimitive(2))),
            restored.extras["futureRootKey"],
        )
        // …and re-serialization writes it back out (byte-level present).
        val saved = ProjectSerialization.serializeFile(restored)
        assertTrue("futureRootKey must survive re-save", saved.contains("\"futureRootKey\""))
    }

    @Test
    fun `unknown keys on a nested clip survive`() {
        // Hand-written envelope: the sample project's clip gains an unknown key.
        val clipMutation = """
            {
              "formatVersion": 3,
              "project": {
                "metadata": {
                  "projectId": "project-1", "name": "E",
                  "createdAt": 1700000000000, "updatedAt": 1700000000000, "schemaVersion": 3
                },
                "mediaSources": {},
                "timeline": {
                  "videoTracks": [
                    {
                      "id": "track-1", "name": "Video",
                      "clips": [
                        {
                          "id": "clip-1", "trackId": "track-1", "sourceRef": "src-1",
                          "sourceInUs": 0, "sourceOutUs": 10000000, "timelineStartUs": 0,
                          "speed": 1.0,
                          "transform": {"positionX": 0.5, "positionY": 0.5, "scale": 1.0, "rotationDegrees": 0.0, "opacity": 1.0, "fitMode": "FIT", "cornerRadius": 0.0},
                          "futureClipField": "x"
                        }
                      ],
                      "locked": false, "hidden": false
                    }
                  ]
                },
                "effects": [], "transitions": [],
                "canvas": {"aspectRatio": "R16_9", "width": 1920, "height": 1080, "backgroundHex": "#000000"},
                "canvasChosen": false
              }
            }
        """.trimIndent()
        val restored = ProjectSerialization.deserializeFile(clipMutation)
        val clip = restored.timeline.videoTracks[0].clips[0]
        assertEquals(JsonPrimitive("x"), clip.extras["futureClipField"])

        // …and it lands back at clip level on re-save.
        val saved = ProjectSerialization.serializeFile(restored)
        assertTrue("futureClipField must survive re-save", saved.contains("\"futureClipField\""))
    }

    @Test
    fun `nested objects arrays and null values survive verbatim`() {
        val payload: JsonElement = json.parseToJsonElement(
            """{"obj":{"a":[1,2,{"b":null}]},"arr":[null,"s"],"nul":null}""",
        )
        val raw = envelope { it["futurePayload"] = payload }
        val restored = ProjectSerialization.deserializeFile(raw)
        assertEquals(payload, restored.extras["futurePayload"])
    }

    @Test
    fun `second round trip is byte-stable`() {
        val raw = envelope {
            it["futureRootKey"] = JsonObject(mapOf("level" to JsonPrimitive(2)))
            it["another"] = JsonPrimitive(true)
        }
        val first = ProjectSerialization.serializeFile(ProjectSerialization.deserializeFile(raw))
        val second = ProjectSerialization.serializeFile(ProjectSerialization.deserializeFile(first))
        assertEquals(first, second)
    }

    @Test
    fun `colliding key - the real field always wins on encode`() {
        // extras maliciously carries a key that collides with a REAL field.
        val p = TestProjects.sampleProject("C").copy(
            extras = mapOf("metadata" to JsonObject(mapOf("evil" to JsonPrimitive(true)))),
        )
        val raw = ProjectSerialization.serializeFile(p)
        val restored = ProjectSerialization.deserializeFile(raw)

        // The REAL metadata won — not the extras payload, and not a crash.
        assertEquals(p.metadata, restored.metadata)
        // The colliding extras payload is forfeit by definition (known wins).
        assertFalse(restored.extras.containsKey("metadata"))
    }

    @Test
    fun `file without any unknown keys decodes exactly as before`() {
        val original = TestProjects.sampleProject("Plain")
        val restored = ProjectSerialization.deserializeFile(ProjectSerialization.serializeFile(original))
        assertEquals(original, restored)
    }
}
