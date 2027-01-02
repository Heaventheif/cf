package app.clipforge.feature.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The editor's tool table: every clip kind is offered ONLY the tools that apply to it, the strip
 * fills with the most used ones first, and the overflow ("More") replaces whatever does not fit —
 * the row never hides tools on a scrolling strip.
 */
class EditorToolCatalogTest {

    private val kinds = listOf("video", "image", "overlay", "audio", "text", "subtitle")

    private fun ids(kind: String) = EditorToolCatalog.toolsForKind(kind).map { it.id }

    @Test
    fun `an audio clip has volume and speed but no visual tools`() {
        val audio = ids("audio")
        assertTrue(Tools.AUDIO in audio)
        assertTrue(Tools.SPEED in audio)
        assertTrue(EditorToolCatalog.SPLIT in audio)
        listOf(
                Tools.CROP,
                Tools.ROTATE,
                Tools.TRANSFORM,
                Tools.EFFECTS,
                Tools.TRANSITIONS,
                Tools.LAYERS,
            )
            .forEach { assertFalse("audio must not offer $it", it in audio) }
    }

    @Test
    fun `a text clip edits its text and placement but has no volume speed or crop`() {
        val text = ids("text")
        assertTrue(Tools.TEXT in text)
        assertTrue(Tools.TRANSFORM in text)
        listOf(Tools.AUDIO, Tools.SPEED, Tools.CROP, Tools.ROTATE, Tools.EFFECTS, Tools.TRANSITIONS)
            .forEach { assertFalse("text must not offer $it", it in text) }
    }

    @Test
    fun `a subtitle clip edits its cues, splits and is placed but has no visual styling`() {
        assertEquals(
            listOf(
                Tools.SUBTITLES,
                EditorToolCatalog.SPLIT,
                Tools.TRANSFORM,
                EditorToolCatalog.DELETE,
            ),
            ids("subtitle"),
        )
    }

    @Test
    fun `every clip kind can be deleted and split, every visual kind can be placed`() {
        kinds.forEach { kind ->
            assertTrue("$kind must be deletable", EditorToolCatalog.DELETE in ids(kind))
            assertTrue("$kind must be splittable", EditorToolCatalog.SPLIT in ids(kind))
        }
        kinds
            .filter { it != "audio" }
            .forEach { kind ->
                assertTrue("$kind must be placeable", Tools.TRANSFORM in ids(kind))
            }
        // Text duration is edited in the Text panel; subtitle cues in the Subtitles panel.
        kinds
            .filter { it != "subtitle" && it != "text" }
            .forEach { kind ->
                assertTrue("$kind must be trimmable", Tools.TRIM in ids(kind))
            }
    }

    @Test
    fun `a video clip offers the full set including the video-only freeze frame`() {
        val video = ids("video")
        listOf(
                Tools.TRIM,
                Tools.AUDIO,
                Tools.SPEED,
                Tools.CROP,
                Tools.ROTATE,
                Tools.TRANSFORM,
                Tools.EFFECTS,
                Tools.TRANSITIONS,
                Tools.KEYFRAMES,
                Tools.LAYERS,
                EditorToolCatalog.DUPLICATE,
                EditorToolCatalog.RIPPLE_DELETE,
            )
            .forEach { assertTrue("video must offer $it", it in video) }
        kinds
            .filter { it != "video" }
            .forEach {
                assertFalse(
                    "$it must not offer freeze frame",
                    EditorToolCatalog.FREEZE_FRAME in ids(it),
                )
            }
    }

    @Test
    fun `ids and labels are unique inside every list`() {
        val lists: List<List<ToolSpec>> =
            kinds.map { EditorToolCatalog.toolsForKind(it) } +
                listOf(EditorToolCatalog.globalTools())
        lists.forEach { tools ->
            assertEquals(tools.size, tools.map { spec -> spec.id }.toSet().size)
            assertEquals(tools.size, tools.map { spec -> spec.label }.toSet().size)
        }
    }

    @Test
    fun `with nothing selected the strip leads with the add button and ends with more`() {
        assertEquals(
            listOf(
                EditorToolCatalog.ADD,
                EditorToolCatalog.SPLIT,
                Tools.CANVAS,
                Tools.STICKER,
                EditorToolCatalog.MORE,
            ),
            EditorToolCatalog.stripTools(null, 5),
        )
        assertEquals(
            listOf(
                EditorToolCatalog.ADD,
                EditorToolCatalog.SPLIT,
                Tools.CANVAS,
                Tools.STICKER,
                Tools.SUBTITLES,
                EditorToolCatalog.MORE,
            ),
            EditorToolCatalog.stripTools(null, 6),
        )
    }

    @Test
    fun `a wide strip shows every project tool and no more entry`() {
        val expected = listOf(EditorToolCatalog.ADD) + EditorToolCatalog.globalTools().map { it.id }
        assertEquals(expected, EditorToolCatalog.stripTools(null, 20))
    }

    @Test
    fun `the strip shows the most used tools of the kind first`() {
        assertEquals(
            listOf(
                EditorToolCatalog.SPLIT,
                Tools.TRIM,
                Tools.AUDIO,
                Tools.SPEED,
                EditorToolCatalog.MORE,
            ),
            EditorToolCatalog.stripTools("video", 5),
        )
        assertEquals(
            listOf(EditorToolCatalog.SPLIT, Tools.TRIM, Tools.AUDIO, EditorToolCatalog.MORE),
            EditorToolCatalog.stripTools("audio", 4),
        )
        // The whole list fits: no overflow cell.
        assertEquals(ids("text"), EditorToolCatalog.stripTools("text", 6))
    }

    @Test
    fun `the strip never shows a tool outside the kind's list`() {
        kinds.forEach { kind ->
            val allowed = ids(kind).toSet()
            (1..8).forEach { slots ->
                EditorToolCatalog.stripTools(kind, slots).forEach { id ->
                    assertTrue(
                        "$kind strip offered $id",
                        id == EditorToolCatalog.MORE || id in allowed,
                    )
                }
            }
        }
    }

    @Test
    fun `degenerate slot counts never crash or overflow`() {
        assertEquals(emptyList<String>(), EditorToolCatalog.stripTools("video", 0))
        assertEquals(listOf(EditorToolCatalog.MORE), EditorToolCatalog.stripTools("video", 1))
        assertEquals(emptyList<String>(), EditorToolCatalog.stripTools(null, 1).drop(1))
    }

    @Test
    fun `an unknown kind has no clip tools and no overflow`() {
        assertTrue(EditorToolCatalog.toolsForKind("hologram").isEmpty())
        assertEquals(emptyList<String>(), EditorToolCatalog.stripTools("hologram", 4))
    }

    @Test
    fun `grouped tools cover every tool exactly once in group order`() {
        kinds.forEach { kind ->
            val grouped = EditorToolCatalog.groupedTools(kind)
            // Grouping reorders by section; the SET of tools is unchanged.
            assertEquals(ids(kind).sorted(), grouped.flatMap { it.second }.map { it.id }.sorted())
            assertEquals(grouped.map { it.first }, grouped.map { it.first }.distinct())
            assertEquals(
                ToolGroup.entries.filter { g -> grouped.any { it.first == g } },
                grouped.map { it.first },
            )
            grouped.forEach { (group, tools) -> assertTrue(tools.all { it.group == group }) }
        }
        val global = EditorToolCatalog.groupedTools(null)
        assertEquals(
            EditorToolCatalog.globalTools().map { it.id },
            global.flatMap { it.second }.map { it.id },
        )
    }

    @Test
    fun `spec finds every catalogued tool`() {
        kinds
            .flatMap { ids(it) }
            .plus(EditorToolCatalog.globalTools().map { it.id })
            .forEach { id ->
                assertEquals(id, EditorToolCatalog.spec(id)?.id)
            }
        assertEquals(null, EditorToolCatalog.spec("nope"))
    }

    @Test
    fun `clip-only panels are the ones that cannot work without a selection`() {
        listOf(Tools.TRIM, Tools.CROP, Tools.TRANSFORM, Tools.EFFECTS, Tools.KEYFRAMES).forEach {
            assertTrue("$it edits the selection", EditorToolCatalog.isClipOnly(it))
        }
        listOf(
                Tools.TEXT,
                Tools.AUDIO,
                Tools.SUBTITLES,
                Tools.CANVAS,
                Tools.STICKER,
                Tools.DRAW,
                Tools.MEDIA,
                Tools.TRACKS,
            )
            .forEach {
                assertFalse(
                    "$it also works as an add or project tool",
                    EditorToolCatalog.isClipOnly(it),
                )
            }
        assertFalse(EditorToolCatalog.isClipOnly(EditorToolCatalog.SPLIT))
    }
}
