package io.github.mithun50.hermes.gateway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatReducerTest {
    private fun ev(text: String) = GatewayEvent.parse(parseObject(text))!!

    private fun run(vararg frames: String): ChatState =
        frames.fold(ChatState(sessionId = "s1")) { st, f -> ChatReducer.reduce(st, ev(f)) }

    @Test
    fun streamsAndCompletesATurn() {
        val st = ChatReducer.localUserMessage(ChatState(sessionId = "s1"), "in1", "hi")
        val out = listOf(
            """{"type":"message.start","session_id":"s1","seq":1,"execution_generation":7,"payload":{"turn_id":"t1"}}""",
            """{"type":"reasoning.delta","session_id":"s1","seq":2,"payload":{"text":"thinking"}}""",
            """{"type":"message.delta","session_id":"s1","seq":3,"payload":{"text":"Hel"}}""",
            """{"type":"message.delta","session_id":"s1","seq":4,"payload":{"text":"lo"}}""",
            """{"type":"message.complete","session_id":"s1","seq":5,"payload":{"text":"Hello!","status":"complete","usage":{"model":"m","input":10,"output":2}}}""",
        ).fold(st) { s, f -> ChatReducer.reduce(s, ev(f)) }
        val user = out.items[0] as ChatItem.User
        assertFalse(user.pending)
        val a = out.items[1] as ChatItem.Assistant
        assertEquals("Hello!", a.text) // complete text is authoritative over deltas
        assertEquals("thinking", a.reasoning)
        assertFalse(a.streaming)
        assertFalse(out.running)
        assertEquals(7L, out.executionGeneration)
        assertEquals(5L, out.lastSeq)
        assertEquals(10L, out.usage?.inputTokens)
    }

    @Test
    fun replayedEventsAreIgnored() {
        val a = run(
            """{"type":"message.start","session_id":"s1","seq":1,"payload":{}}""",
            """{"type":"message.delta","session_id":"s1","seq":2,"payload":{"text":"x"}}""",
            """{"type":"message.delta","session_id":"s1","seq":2,"payload":{"text":"x"}}""",
        )
        assertEquals("x", (a.items.single() as ChatItem.Assistant).text)
    }

    @Test
    fun toolsInterimAndApprovalFlow() {
        val st = run(
            """{"type":"message.start","session_id":"s1","seq":1,"payload":{}}""",
            """{"type":"message.delta","session_id":"s1","seq":2,"payload":{"text":"Let me check."}}""",
            """{"type":"message.interim","session_id":"s1","seq":3,"payload":{"text":"Let me check.","already_streamed":true}}""",
            """{"type":"tool.start","session_id":"s1","seq":4,"payload":{"tool_id":"c1","name":"terminal","context":"rm -rf build"}}""",
            """{"type":"approval.request","session_id":"s1","seq":5,"execution_generation":9,"payload":{"kind":"approval","prompt_id":"ap1","execution_generation":9,"command":"rm -rf build","choices":["once","deny","always"]}}""",
            """{"type":"approval.settled","session_id":"s1","seq":6,"payload":{"prompt_id":"ap1","execution_generation":9}}""",
            """{"type":"tool.complete","session_id":"s1","seq":7,"payload":{"tool_id":"c1","name":"terminal","summary":"done","duration_s":0.5}}""",
            """{"type":"message.delta","session_id":"s1","seq":8,"payload":{"text":"Removed."}}""",
            """{"type":"message.complete","session_id":"s1","seq":9,"payload":{"text":"Removed.","status":"complete"}}""",
        )
        val kinds = st.items.map { it::class.simpleName }
        assertEquals(listOf("Assistant", "Tool", "Approval", "Assistant"), kinds)
        assertEquals("Let me check.", (st.items[0] as ChatItem.Assistant).text)
        val tool = st.items[1] as ChatItem.Tool
        assertFalse(tool.running)
        assertEquals("done", tool.summary)
        val ap = st.items[2] as ChatItem.Approval
        assertEquals(9L, ap.generation)
        assertEquals("answered", ap.resolved)
        assertEquals("Removed.", (st.items[3] as ChatItem.Assistant).text)
    }

    @Test
    fun errorCompletionAddsNotice() {
        val st = run(
            """{"type":"message.start","session_id":"s1","seq":1,"payload":{}}""",
            """{"type":"message.complete","session_id":"s1","seq":2,"payload":{"text":"","status":"error","error":"Provider returned 401"}}""",
        )
        assertTrue(st.items.last() is ChatItem.Notice)
        assertEquals("Provider returned 401", (st.items.last() as ChatItem.Notice).text)
    }

    @Test
    fun otherSessionsEventsAreIgnored() {
        val st = run("""{"type":"message.start","session_id":"other","seq":1,"payload":{}}""")
        assertTrue(st.items.isEmpty())
    }

    @Test
    fun snapshotParsesStringAndPartContent() {
        val snap = SessionSnapshot.parse(
            parseObject(
                """{"session_id":"s1","running":false,"last_sequence":42,"execution_generation":3,
                   "messages":[{"role":"user","content":"hi"},{"role":"assistant","content":[{"type":"text","text":"yo"}]}],
                   "prompts":[{"kind":"clarify","prompt_id":"c1","question":"Which?","choices":["a","b"],"multi_select":false}]}""",
            ),
        )
        val st = ChatReducer.fromSnapshot(snap)
        assertEquals(42L, st.lastSeq)
        assertEquals("yo", (st.items[1] as ChatItem.Assistant).text)
        assertEquals("Which?", (st.items[2] as ChatItem.Clarify).question)
    }

    @Test
    fun completeWithContentFieldFromLiveGateway() {
        // Captured shape from hermes-agent v1.0.3 running on a phone.
        val st = run(
            """{"type":"message.start","session_id":"s1","seq":2,"payload":{"turn_id":"99e2"}}""",
            """{"type":"message.complete","session_id":"s1","seq":4,"payload":{"admission_id":"409f","content":"Hermes is not connected to any AI provider yet."}}""",
        )
        assertEquals("Hermes is not connected to any AI provider yet.", (st.items.single() as ChatItem.Assistant).text)
        assertFalse(st.running)
    }

    @Test
    fun attachmentReferencesAreHiddenInHistory() {
        val raw = "What text is in this image?\n@image:/root/.hermes/cache/documents/native-inputs/86f6/upload_8h.jpg"
        assertEquals("What text is in this image?\n📎 1 attachment", ChatReducer.displayUserText(raw))
        assertEquals("plain", ChatReducer.displayUserText("plain"))
    }
}
