package chat.estuary

import chat.estuary.core.EventContent
import chat.estuary.core.MessageBody
import chat.estuary.core.SendState
import chat.estuary.core.TimelineDiff
import chat.estuary.core.TimelineEvent
import chat.estuary.core.TimelineItem
import chat.estuary.core.TimelineItemContent
import chat.estuary.core.applyDiff
import chat.estuary.ui.timeline.TimelineRow
import chat.estuary.ui.timeline.toRows
import org.junit.Assert.assertEquals
import org.junit.Test

class TimelineLogicTest {

    private fun message(id: String, sender: String, atMs: Long) = TimelineItem(
        id = id,
        content = TimelineItemContent.Event(
            TimelineEvent(
                eventId = "\$$id",
                senderId = sender,
                senderName = sender.removePrefix("@"),
                senderLabel = null,
                isOwn = sender == "@me",
                timestampMs = atMs.toULong(),
                content = EventContent.Message(MessageBody.Text("hi $id", html = null)),
                isEdited = false,
                sendState = SendState.Sent,
                inReplyTo = null,
                canReply = true,
                readBy = emptyList(),
                reactions = emptyList(),
                canEdit = false,
                canDelete = false,
                senderAvatar = null,
                thread = null,
                threadRoot = null,
                localId = null,
                linkPreview = null,
                isForwarded = false,
                mentionsYou = false,
            ),
        ),
    )

    @Test
    fun appliesEveryDiffKindInOrder() {
        val a = message("a", "@x", 1)
        val b = message("b", "@x", 2)
        val c = message("c", "@x", 3)
        val d = message("d", "@x", 4)
        val items = mutableListOf<TimelineItem>()

        listOf(
            TimelineDiff.Reset(listOf(b)),
            TimelineDiff.PushFront(a),
            TimelineDiff.PushBack(d),
            TimelineDiff.Insert(2u, c),
        ).forEach(items::applyDiff)
        assertEquals(listOf("a", "b", "c", "d"), items.map { it.id })

        items.applyDiff(TimelineDiff.Set(1u, message("b2", "@x", 2)))
        items.applyDiff(TimelineDiff.Remove(0u))
        items.applyDiff(TimelineDiff.PopBack)
        assertEquals(listOf("b2", "c"), items.map { it.id })

        items.applyDiff(TimelineDiff.Append(listOf(d)))
        items.applyDiff(TimelineDiff.Truncate(1u))
        assertEquals(listOf("b2"), items.map { it.id })

        items.applyDiff(TimelineDiff.PopFront)
        items.applyDiff(TimelineDiff.PopFront) // on empty: ignored
        assertEquals(emptyList<String>(), items.map { it.id })
    }

    @Test
    fun groupsConsecutiveMessagesFromSameSenderWithinFiveMinutes() {
        val minute = 60_000L
        val rows = toRows(
            listOf(
                message("1", "@alice", 0),
                message("2", "@alice", 1 * minute),
                message("3", "@bob", 2 * minute),
                message("4", "@bob", 20 * minute), // too late: new group
            ),
            isDirect = false,
        ).map { it as TimelineRow.Bubble }

        assertEquals(listOf(true, false, true, true), rows.map { it.groupStart })
        assertEquals(listOf(false, true, true, true), rows.map { it.groupEnd })
        assertEquals(listOf(true, false, true, true), rows.map { it.showSender })
    }

    @Test
    fun hidesSenderNamesInDirectChats() {
        val rows = toRows(listOf(message("1", "@alice", 0)), isDirect = true)
        assertEquals(false, (rows.single() as TimelineRow.Bubble).showSender)
    }
}
