package com.tenaza

import com.tenaza.data.remote.ChatStreamParser
import com.tenaza.data.remote.ws.GatewayFrame
import com.tenaza.data.remote.ws.GatewayUrlValidator
import com.tenaza.data.remote.ws.ReconnectPolicy
import com.tenaza.data.remote.ws.parseGatewayFrame
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Suite de contratos funcionales de todas las features de Tenaza v0.2.0:
 * Pairing/URLs, Chat/Arena streaming, Aprobaciones v4, Crons y Reconexión.
 */
class FeatureContractsTest {

    private val json = Json { ignoreUnknownKeys = true }

    // --- 1. Pairing & URL Validation ---

    @Test
    fun urlValidator_handlesLocalhostLanTailscaleAndPublicUpgrade() {
        val local = GatewayUrlValidator.validateAndNormalize("127.0.0.1:18789")
        assertTrue(local is GatewayUrlValidator.ValidationResult.Valid)
        assertEquals("ws://127.0.0.1:18789", (local as GatewayUrlValidator.ValidationResult.Valid).normalizedWsUrl)

        val lan = GatewayUrlValidator.validateAndNormalize("http://192.168.1.50:18789")
        assertTrue(lan is GatewayUrlValidator.ValidationResult.Valid)
        assertEquals("ws://192.168.1.50:18789", (lan as GatewayUrlValidator.ValidationResult.Valid).normalizedWsUrl)

        val tailscale = GatewayUrlValidator.validateAndNormalize("ws://100.101.102.103:18789")
        assertTrue(tailscale is GatewayUrlValidator.ValidationResult.Valid)
        assertEquals("ws://100.101.102.103:18789", (tailscale as GatewayUrlValidator.ValidationResult.Valid).normalizedWsUrl)

        val publicHost = GatewayUrlValidator.validateAndNormalize("ws://gw.example.com:18789")
        assertTrue(publicHost is GatewayUrlValidator.ValidationResult.Valid)
        assertEquals("wss://gw.example.com:18789", (publicHost as GatewayUrlValidator.ValidationResult.Valid).normalizedWsUrl)
    }

    @Test
    fun urlValidator_rejectsEmptySpacesAndBadSchemes() {
        assertTrue(GatewayUrlValidator.validateAndNormalize("") is GatewayUrlValidator.ValidationResult.Invalid)
        assertTrue(GatewayUrlValidator.validateAndNormalize("ws://127.0.0.1:18789 /bad") is GatewayUrlValidator.ValidationResult.Invalid)
        assertTrue(GatewayUrlValidator.validateAndNormalize("ftp://127.0.0.1:21") is GatewayUrlValidator.ValidationResult.Invalid)
    }

    // --- 2. Chat & Arena Streaming ---

    @Test
    fun chatStreamParser_extractsMultiBlockTextAndIgnoresThinkingAndToolCalls() {
        val payload = json.parseToJsonElement(
            """{
                "state": "final",
                "message": {
                    "role": "assistant",
                    "content": [
                        {"type": "thinking", "thinking": "internal thought"},
                        {"type": "toolCall", "name": "exec"},
                        {"type": "text", "text": "Line 1"},
                        {"type": "output_text", "text": "Line 2"}
                    ]
                }
            }"""
        ).jsonObject

        val update = ChatStreamParser.resolveChatEvent(payload, "") as ChatStreamParser.StreamUpdate.Final
        assertEquals("Line 1\nLine 2", update.fullText)
    }

    @Test
    fun chatStreamParser_handlesReplaceTrueAndProviderErrorPreview() {
        val replacePayload = json.parseToJsonElement(
            """{"state":"delta","replace":true,"deltaText":"Fresh text"}"""
        ).jsonObject
        val delta = ChatStreamParser.resolveChatEvent(replacePayload, "Old text") as ChatStreamParser.StreamUpdate.Delta
        assertEquals("Fresh text", delta.fullText)

        val errPayload = json.parseToJsonElement(
            """{"state":"error","errorDetail":{"provider":"openai","httpStatus":429,"providerErrorMessagePreview":"Rate limit exceeded"}}"""
        ).jsonObject
        val err = ChatStreamParser.resolveChatEvent(errPayload, "") as ChatStreamParser.StreamUpdate.Error
        assertTrue(err.errorMessage.contains("openai"))
        assertTrue(err.errorMessage.contains("429"))
        assertTrue(err.errorMessage.contains("Rate limit exceeded"))
    }

    @Test
    fun chatStreamParser_handlesAbortedAndStatusEvents() {
        val aborted = ChatStreamParser.resolveChatEvent(
            json.parseToJsonElement("""{"state":"aborted"}""").jsonObject,
            "partial"
        )
        assertTrue(aborted is ChatStreamParser.StreamUpdate.Aborted)

        val status = ChatStreamParser.resolveChatEvent(
            json.parseToJsonElement("""{"state":"status","phase":"tools"}""").jsonObject,
            ""
        ) as ChatStreamParser.StreamUpdate.Status
        assertEquals("tools", status.phase)
    }

    // --- 3. Approvals v4 Contract ---

    @Test
    fun approvalEvents_parseRequestedAndResolvedFrames() {
        val reqRaw = """{"type":"event","event":"exec.approval.requested","payload":{"id":"ap-99","request":{"agentId":"main","command":"git status"}}}"""
        val reqFrame = parseGatewayFrame(reqRaw) as? GatewayFrame.Event
        assertNotNull(reqFrame)
        assertEquals("exec.approval.requested", reqFrame!!.event)
        val reqObj = reqFrame.payload!!.jsonObject["request"]!!.jsonObject
        assertEquals("main", reqObj["agentId"]!!.jsonPrimitive.content)
        assertEquals("git status", reqObj["command"]!!.jsonPrimitive.content)

        val resRaw = """{"type":"event","event":"exec.approval.resolved","payload":{"id":"ap-99","decision":"allow-once"}}"""
        val resFrame = parseGatewayFrame(resRaw) as? GatewayFrame.Event
        assertNotNull(resFrame)
        assertEquals("exec.approval.resolved", resFrame!!.event)
        assertEquals("allow-once", resFrame.payload!!.jsonObject["decision"]!!.jsonPrimitive.content)
    }

    // --- 4. Crons List Parsing Contract ---

    @Test
    fun cronListResponse_parsesJobsWithScheduleAndState() {
        val raw = """{"type":"res","id":"cron-1","ok":true,"payload":{"jobs":[{"id":"j1","agentId":"main","name":"Morning Digest","enabled":false,"schedule":{"kind":"cron","expr":"0 8 * * *"},"state":{"lastRunAtMs":1737264000000,"lastStatus":"ok"}}]}}"""
        val frame = parseGatewayFrame(raw) as? GatewayFrame.Response
        assertNotNull(frame)
        assertTrue(frame!!.ok)
        val jobs = frame.payload!!.jsonObject["jobs"]!!.jsonArray
        assertEquals(1, jobs.size)
        val job = jobs[0].jsonObject
        assertEquals("j1", job["id"]!!.jsonPrimitive.content)
        assertEquals("false", job["enabled"]!!.jsonPrimitive.content)
    }

    // --- 5. Reconnect Policy ---

    @Test
    fun reconnectPolicy_staysWithinSafeBoundsAcross30Attempts() {
        for (attempt in 1..30) {
            val delayMs = ReconnectPolicy.delayFor(attempt)
            assertTrue("Attempt $attempt delay must be > 0", delayMs > 0L)
            assertFalse("Attempt $attempt delay must not exceed 2 minutes", delayMs > 120_000L)
        }
    }
}
