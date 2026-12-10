package chat.estuary

import chat.estuary.core.Mention
import chat.estuary.ui.timeline.CodeBlockIndent
import chat.estuary.ui.timeline.CommandSpec
import chat.estuary.ui.timeline.MonoCode
import chat.estuary.ui.timeline.Person
import chat.estuary.ui.timeline.QuoteIndent
import chat.estuary.ui.timeline.Slash
import chat.estuary.ui.timeline.SlashAction
import chat.estuary.ui.timeline.htmlToDocument
import chat.estuary.ui.timeline.isFormatted
import chat.estuary.ui.timeline.parseSlash
import chat.estuary.ui.timeline.toMatrixHtml
import chat.estuary.ui.timeline.toPlainBody
import chat.estuary.ui.timeline.toWhatsAppMarkup
import com.mohamedrejeb.richeditor.annotation.ExperimentalRichTextApi
import com.mohamedrejeb.richeditor.document.RichTextBlock
import com.mohamedrejeb.richeditor.document.RichTextBlockType
import com.mohamedrejeb.richeditor.document.RichTextDocument
import com.mohamedrejeb.richeditor.document.RichTextSpanMark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalRichTextApi::class)
class RichComposerTest {

    private fun document(vararg blocks: RichTextBlock) = RichTextDocument(blocks.toList())

    private val sample = document(
        RichTextBlock(
            "bold and code",
            spans = listOf(RichTextSpanMark.Bold(0..3), RichTextSpanMark.Custom(9..12, MonoCode)),
        ),
        RichTextBlock("a", type = RichTextBlockType.ListItem(ordered = false)),
        RichTextBlock("b", type = RichTextBlockType.ListItem(ordered = false, indent = 1)),
        RichTextBlock("said", textIndent = QuoteIndent),
        RichTextBlock("x < y", textIndent = CodeBlockIndent, spans = listOf(RichTextSpanMark.Custom(0..4, MonoCode))),
        RichTextBlock("see it", spans = listOf(RichTextSpanMark.Link(4..5, "https://e.org"))),
    )

    @Test
    fun writesMatrixHtml() {
        assertEquals(
            "<strong>bold</strong> and <code>code</code><ul><li>a<ul><li>b</li></ul></li></ul>" +
                "<blockquote>said</blockquote><pre><code>x &lt; y</code></pre>see <a href=\"https://e.org\">it</a>",
            sample.toMatrixHtml(),
        )
        assertEquals(
            "one<br><em>two</em>",
            document(RichTextBlock("one"), RichTextBlock("two", spans = listOf(RichTextSpanMark.Italic(0..2)))).toMatrixHtml(),
        )
    }

    @Test
    fun writesWhatsAppMarkersAndPlainText() {
        assertEquals(
            "*bold* and `code`\n- a\n  - b\n> said\n```x < y```\nsee it (https://e.org)",
            sample.toWhatsAppMarkup(),
        )
        assertEquals("bold and code\n- a\n  - b\n> said\nx < y\nsee it (https://e.org)", sample.toPlainBody())
        // Spaces stay outside the markers, which WhatsApp needs.
        val spaced = document(RichTextBlock("hello world", spans = listOf(RichTextSpanMark.Bold(0..5))))
        assertEquals("*hello* world", spaced.toWhatsAppMarkup())
        val numbered = document(
            RichTextBlock("one", type = RichTextBlockType.ListItem(ordered = true)),
            RichTextBlock("two", type = RichTextBlockType.ListItem(ordered = true)),
        )
        assertEquals("1. one\n2. two", numbered.toWhatsAppMarkup())
    }

    @Test
    fun readsItsOwnHtmlBack() {
        val html = sample.toMatrixHtml()
        assertEquals(html, htmlToDocument(html).toMatrixHtml())
        assertFalse(document(RichTextBlock("plain"), RichTextBlock("")).isFormatted())
        assertTrue(sample.isFormatted())
    }

    @Test
    fun readsMessageHtml() {
        // People linked become the "@Name" typed (sent as mentions again), rooms their text.
        val people = htmlToDocument(
            "<a href=\"https://matrix.to/#/@alice:x.org\">Alice</a> see " +
                "<a href=\"https://matrix.to/#/#room:x.org\">#room:x.org</a> &amp; <strong>this</strong>",
        )
        assertEquals("@Alice see #room:x.org & this", people.toPlainBody())
        assertEquals("@Alice see #room:x.org &amp; <strong>this</strong>", people.toMatrixHtml())
        // Markdown's HTML: paragraphs, a fenced block with its language, a numbered list.
        val markdown = htmlToDocument(
            "<p>one</p>\n<p>two</p>\n<pre><code class=\"language-rust\">a\nb\n</code></pre>\n<ol start=\"3\">\n<li>c</li>\n</ol>\n",
        )
        assertEquals("one\ntwo\na\nb\n3. c", markdown.toPlainBody())
        assertEquals("one<br>two<pre><code>a\nb</code></pre><ol start=\"3\"><li>c</li></ol>", markdown.toMatrixHtml())
        // WhatsApp's markers as the core shows them.
        val whatsApp = htmlToDocument("<em>hi</em><br><blockquote>q</blockquote><del>x</del>")
        assertEquals("_hi_\n> q\n~x~", whatsApp.toWhatsAppMarkup())
    }

    @Test
    fun parsesCommands() {
        assertEquals(Slash.Send(CommandSpec.Me, 4, null), parseSlash("/me waves", whatsApp = false, mentions = emptyList()))
        assertEquals(Slash.Send(CommandSpec.Shrug, 6, "¯\\_(ツ)_/¯"), parseSlash("/shrug", false, emptyList()))
        assertEquals(Slash.None, parseSlash("/unknown thing", false, emptyList()))
        assertEquals(Slash.None, parseSlash("/me hi", whatsApp = true, mentions = emptyList()))
        assertEquals(Slash.Usage(CommandSpec.Invite), parseSlash("/invite", false, emptyList()))
        assertEquals(
            Slash.Run(SlashAction.Kick(Person("@a:b.c"), "being rude")),
            parseSlash("/kick @a:b.c being rude", false, emptyList()),
        )
        // Someone picked from the suggestions, by the name shown.
        assertEquals(
            Slash.Run(SlashAction.Ban(Person("@alice:x.org"), "spam")),
            parseSlash("/ban @Alice Smith spam", false, listOf(Mention("@alice:x.org", "@Alice Smith"))),
        )
        assertEquals(Slash.Run(SlashAction.Op(Person("@a:b.c"), 50)), parseSlash("/op @a:b.c", false, emptyList()))
        assertEquals(Slash.Run(SlashAction.Op(Person("@a:b.c"), 100)), parseSlash("/op @a:b.c 100", false, emptyList()))
        assertEquals(
            Slash.Run(SlashAction.Direct(Person("@a:b.c"), null, encrypted = false)),
            parseSlash("/dm @a:b.c --no-encryption", false, emptyList()),
        )
        assertEquals(
            Slash.Run(SlashAction.Create("Team chat", encrypted = false)),
            parseSlash("/create Team chat --no-encryption", false, emptyList()),
        )
        // WhatsApp: numbers typed out.
        val kick = parseSlash("/remove +91 98765 43210", whatsApp = true, mentions = emptyList())
        assertEquals(Slash.Run(SlashAction.Kick(Person("+919876543210"), null)), kick)
        assertEquals("919876543210@s.whatsapp.net", Person("+919876543210").jid)
        assertEquals(
            Slash.Run(SlashAction.Direct(Person("+919876543210"), "hello there", encrypted = true)),
            parseSlash("/msg +91 98765 43210 hello there", whatsApp = true, mentions = emptyList()),
        )
    }
}
