package keel.git

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TagsTest {
    @Test
    fun createsAndListsLightweightAndAnnotatedTags() =
        repoTest {
            val first = commit("First release", "a.txt" to "1\n")
            val second = commit("Second release", "a.txt" to "2\n")

            repository.createTag(TagRequest("v1.0", target = first, annotated = false))
            repository.createTag(TagRequest("v2.0", message = "Version two\n\nWith notes."))

            val tags = repository.tags().associateBy { it.name }
            assertEquals(setOf("v1.0", "v2.0"), tags.keys)

            val light = tags.getValue("v1.0")
            assertFalse(light.annotated)
            assertFalse(light.signed)
            assertEquals(first, light.target)
            assertEquals("First release", light.targetSubject)
            assertNull(light.taggerName)
            assertEquals("", light.message)
            assertEquals("Lightweight", light.typeLabel)
            assertEquals("Commit date", light.dateLabel)
            assertNotNull(light.date)

            val annotated = tags.getValue("v2.0")
            assertTrue(annotated.annotated)
            assertEquals(second, annotated.target)
            assertEquals("Second release", annotated.targetSubject)
            assertEquals(keel.git.testing.TempRepo.USER_NAME, annotated.taggerName)
            assertEquals(keel.git.testing.TempRepo.USER_EMAIL, annotated.taggerEmail)
            assertEquals("Version two\n\nWith notes.", annotated.message)
            assertEquals("Annotated", annotated.typeLabel)
            assertEquals("Tag date", annotated.dateLabel)
        }

    @Test
    fun listsNewestFirst() =
        repoTest {
            commit("first", "a.txt" to "1\n")
            git("tag", "--annotate", "--message", "old", "old")
            git("tag", "--annotate", "--message", "new", "new")

            assertEquals(listOf("new", "old"), repository.tags().map { it.name })
        }

    @Test
    fun deletesAndRefusesDuplicates() =
        repoTest {
            commit("first", "a.txt" to "1\n")
            repository.createTag(TagRequest("v1", annotated = false))

            assertEquals(
                GitErrorKind.AlreadyExists,
                failureKind { repository.createTag(TagRequest("v1", annotated = false)) },
            )

            repository.deleteTag("v1")
            assertTrue(repository.tags().isEmpty())
        }

    @Test
    fun validatesTagNames() =
        repoTest {
            assertNull(repository.tagNameError("v1.2.3"))
            assertNull(repository.tagNameError("release/2024"))
            assertEquals("Enter a tag name.", repository.tagNameError(" "))
            for (bad in listOf("has space", "-dash", "a..b", "x.lock", "a^b")) {
                assertNotNull(repository.tagNameError(bad), bad)
            }
        }

    @Test
    fun pushesAndDeletesTagsOnARemote() =
        repoTest {
            commit("first", "a.txt" to "1\n")
            addBareRemote()
            repository.createTag(TagRequest("v1", annotated = false))
            repository.createTag(TagRequest("v2", message = "two"))
            repository.createTag(TagRequest("v3", annotated = false))

            assertFalse(repository.remoteHasTag("origin", "v1"))
            repository.pushTag("origin", "v1")
            assertTrue(repository.remoteHasTag("origin", "v1"))
            assertFalse(repository.remoteHasTag("origin", "v2"))

            repository.pushAllTags("origin")
            assertTrue(repository.remoteHasTag("origin", "v2"))
            assertTrue(repository.remoteHasTag("origin", "v3"))

            repository.deleteRemoteTag("origin", "v1")
            assertFalse(repository.remoteHasTag("origin", "v1"))
            assertTrue(repository.tags().any { it.name == "v1" })
        }
}
