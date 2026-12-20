package io.github.werlang.whistl.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** The `whistl` document (SPEC §5): decode, modify and encode keep every field, and bad versions are typed errors. */
class SpacesDocumentTest {

    private val raw: JsonObject = Json.parseToJsonElement(
        """
        {
          "future_top": {"flag": true, "list": [1, 2]},
          "spaces": [
            {"id": "sp_0123456789abcdef", "name": "web-app", "folder": "~/code/web-app",
             "pinned": true, "order": 0, "future_field": "keep-me"}
          ],
          "v": 1
        }
        """.trimIndent(),
    ).let { it as JsonObject }

    /** Decode then encode gives back exactly what was read, unknown fields at both levels included. */
    @Test
    fun roundTripKeepsUnknownFieldsAtTopLevelAndInsideSpaces() {
        val document = SpacesDocument.fromJson(raw)

        assertEquals(raw, document.toJson())
        assertEquals("web-app", document.spaces.single().name)
        assertEquals(true, document.spaces.single().pinned)
    }

    /** A modification keeps the unknown fields of the document and of the spaces it did not touch. */
    @Test
    fun modifyingADocumentKeepsItsUnknownFields() {
        val document = SpacesDocument.fromJson(raw)
        val renamed = document.copy(
            spaces = document.spaces.map { it.copy(name = "web-app-2") },
        )

        val written = renamed.toJson()

        assertEquals("web-app-2", SpacesDocument.fromJson(written).spaces.single().name)
        assertEquals(raw.getValue("future_top"), written.getValue("future_top"))
        val rawSpace = raw.getValue("spaces").jsonArray.single().jsonObject
        val writtenSpace = written.getValue("spaces").jsonArray.single().jsonObject
        assertEquals(rawSpace.getValue("future_field"), writtenSpace.getValue("future_field"))
    }

    /**
     * A document written before adopted names were tracked has no `herdrName`; it reads with `null` and round-trips unchanged,
     * so opening the new version does not rewrite the user's spaces.
     */
    @Test
    fun aDocumentWithoutTheAdoptedNameMarkerRoundTripsUnchanged() {
        val legacy = Json.parseToJsonElement(
            """{"v":1,"spaces":[{"id":"sp1","name":"mine","folder":"/p","pinned":false,"order":0}]}""",
        )

        val document = SpacesDocument.fromJson(legacy)

        assertEquals(null, document.spaces.single().herdrName)
        assertEquals(legacy, document.toJson())
    }

    /** The adopted-name and override markers round-trip when present, and are not left among the unknown fields. */
    @Test
    fun theAdoptedNameAndOverrideMarkersRoundTrip() {
        val raw = Json.parseToJsonElement(
            """{"v":1,"spaces":[{"id":"sp1","name":"desktop","folder":"/p","pinned":false,"order":0,"herdrName":"desktop","nameOverride":true}]}""",
        )

        val document = SpacesDocument.fromJson(raw)

        assertEquals("desktop", document.spaces.single().herdrName)
        assertEquals(true, document.spaces.single().nameOverride)
        assertEquals(raw, document.toJson())
    }

    /** The folder-locked marker round-trips when present, reads missing as false, and is written only when true. */
    @Test
    fun theFolderLockedMarkerRoundTripsAndIsWrittenOnlyWhenTrue() {
        val locked = Json.parseToJsonElement(
            """{"v":1,"spaces":[{"id":"sp1","name":"web-app","folder":"/Users/me/workspaces/team/web-app","pinned":true,"order":0,"folderLocked":true}]}""",
        )

        val document = SpacesDocument.fromJson(locked)

        assertEquals(true, document.spaces.single().folderLocked)
        assertEquals(JsonObject(emptyMap()), document.spaces.single().unknownFields)
        assertEquals(locked, document.toJson())

        val unlocked = Json.parseToJsonElement(
            """{"v":1,"spaces":[{"id":"sp1","name":"web-app","folder":"/Users/me","pinned":true,"order":0}]}""",
        )
        val read = SpacesDocument.fromJson(unlocked)

        assertEquals(false, read.spaces.single().folderLocked)
        assertEquals(JsonObject(emptyMap()), read.spaces.single().unknownFields)
        assertEquals(unlocked, read.toJson())
        val written = read.spaces.single().copy(folderLocked = true).toJson()
        assertEquals(Json.parseToJsonElement("true"), written.getValue("folderLocked"))
    }

    /** A `null` value (never written) reads as the empty version-1 document. */
    @Test
    fun nullValueIsTheEmptyVersionOneDocument() {
        assertEquals(SpacesDocument.empty(), SpacesDocument.fromJson(null))
        assertEquals(Json.parseToJsonElement("""{"spaces":[],"v":1}"""), SpacesDocument.empty().toJson())
    }

    /** A version other than 1 is a typed error, not a crash. */
    @Test
    fun versionTwoIsATypedError() {
        val future = Json.parseToJsonElement("""{"v":2,"spaces":[]}""")

        val error = assertThrows(UnsupportedDocumentVersion::class.java) {
            SpacesDocument.fromJson(future)
        }

        assertEquals(2L, error.version)
    }

    /** A space whose `pinned` is not a boolean is a typed error that names the field. */
    @Test
    fun malformedSpaceIsATypedErrorNamingTheField() {
        val bad = Json.parseToJsonElement(
            """{"v":1,"spaces":[{"id":"sp_0123456789abcdef","name":"x","folder":"/tmp","pinned":"yes","order":0}]}""",
        )

        val error = assertThrows(MalformedDocument::class.java) { SpacesDocument.fromJson(bad) }

        assertEquals(true, error.message.orEmpty().contains("pinned"))
    }

    /**
     * A `spaces` that is an object or a string, not an array, is a [MalformedDocument] (phase 6 P0-14). Reading it through
     * `jsonArray` threw IllegalArgumentException, which the document reader does not catch.
     */
    @Test
    fun spacesOfTheWrongJsonTypeIsAMalformedDocument() {
        for (wrong in listOf("""{"v":1,"spaces":{}}""", """{"v":1,"spaces":"x"}""")) {
            val error = assertThrows(MalformedDocument::class.java) {
                SpacesDocument.fromJson(Json.parseToJsonElement(wrong))
            }

            assertEquals(true, error.message.orEmpty().contains("spaces array"))
        }
    }
}
