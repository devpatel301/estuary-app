package chat.estuary

import chat.estuary.ui.timeline.MatrixLink
import chat.estuary.ui.timeline.matrixToLink
import chat.estuary.ui.timeline.messagePermalink
import chat.estuary.ui.timeline.parseMatrixLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MatrixLinksTest {

    @Test
    fun readsMatrixToLinks() {
        assertEquals(
            MatrixLink.Event("!abc:matrix.org", "\$ev1", listOf("matrix.org")),
            parseMatrixLink("https://matrix.to/#/!abc:matrix.org/\$ev1?via=matrix.org"),
        )
        assertEquals(
            MatrixLink.Event("!abc:matrix.org", "\$ev1", listOf("matrix.org", "example.com")),
            parseMatrixLink("https://matrix.to/#/%21abc%3Amatrix.org/%24ev1?via=matrix.org&via=example.com"),
        )
        assertEquals(MatrixLink.Room("#rust:matrix.org"), parseMatrixLink("https://matrix.to/#/%23rust%3Amatrix.org"))
        assertEquals(MatrixLink.Room("#rust:matrix.org"), parseMatrixLink("https://matrix.to/#/#rust:matrix.org"))
        assertEquals(MatrixLink.User("@alice:example.org"), parseMatrixLink("https://matrix.to/#/%40alice%3Aexample.org"))
        // Room version 12 IDs have no server; other query arguments are ignored.
        assertEquals(
            MatrixLink.Room("!31hneApxJ_1o-63DmFrpeqnkFfWppnzWso1JvH3ogLM", listOf("a.org")),
            parseMatrixLink("https://matrix.to/#/!31hneApxJ_1o-63DmFrpeqnkFfWppnzWso1JvH3ogLM?via=a.org&action=join"),
        )
        // Event IDs of old room versions may hold `/` and `+`.
        assertEquals(MatrixLink.Event("!abc:x.org", "\$a/b+c"), parseMatrixLink("https://matrix.to/#/!abc:x.org/%24a%2Fb+c"))
    }

    @Test
    fun readsMatrixUrisAndWebClientLinks() {
        assertEquals(MatrixLink.User("@alice:example.org"), parseMatrixLink("matrix:u/alice:example.org?action=chat"))
        assertEquals(MatrixLink.Room("#rust:matrix.org"), parseMatrixLink("matrix:r/rust:matrix.org"))
        assertEquals(
            MatrixLink.Event("!abc:x.org", "\$ev1", listOf("x.org")),
            parseMatrixLink("matrix:roomid/abc:x.org/e/ev1?via=x.org"),
        )
        assertEquals(MatrixLink.Room("#rust:matrix.org"), parseMatrixLink("https://app.element.io/#/room/#rust:matrix.org"))
        assertEquals(MatrixLink.User("@bob:x.org"), parseMatrixLink("https://app.element.io/#/user/@bob:x.org"))
    }

    @Test
    fun ignoresOtherLinks() {
        assertNull(parseMatrixLink("https://example.org/#/room/foo"))
        assertNull(parseMatrixLink("https://example.org/page"))
        assertNull(parseMatrixLink("https://matrix.to/#/"))
        assertNull(parseMatrixLink("https://matrix.to/#/#no-server"))
    }

    @Test
    fun buildsReadableLinksThatReadBack() {
        val link = messagePermalink("!abc:x.org", "\$ev/1", "x.org")
        assertEquals("https://matrix.to/#/!abc:x.org/\$ev%2F1?via=x.org", link)
        assertEquals(MatrixLink.Event("!abc:x.org", "\$ev/1", listOf("x.org")), parseMatrixLink(link))
        assertEquals("https://matrix.to/#/%23rust:matrix.org", matrixToLink("#rust:matrix.org"))
        assertEquals("https://matrix.to/#/!abc?via=x.org", MatrixLink.Room("!abc", listOf("x.org")).address())
        assertEquals("#r:x.org", MatrixLink.Event("#r:x.org", "\$e").address())
    }
}
