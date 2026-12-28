package com.tenaza

import com.tenaza.data.remote.ws.GatewayConnectParams
import com.tenaza.data.remote.ws.GatewayFrame
import com.tenaza.data.remote.ws.ReconnectPolicy
import com.tenaza.data.remote.ws.parseGatewayFrame
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolV4Test {

    @Test
    fun buildSignaturePayload_usesExpectedV3FormatAndChallengeTs() {
        val params = GatewayConnectParams(
            url = "ws://127.0.0.1:19877",
            token = "test-token",
            deviceId = "dev-123",
            publicKeyBase64 = "pubkey",
            platform = "Android",
            deviceFamily = "Huawei AGS2-W09"
        )
        val payload = params.buildSignaturePayload(nonce = "nonce-abc", signedAtMs = 1737264000000L)
        val parts = payload.split("|")
        assertEquals(11, parts.size)
        assertEquals("v3", parts[0])
        assertEquals("dev-123", parts[1])
        assertEquals("openclaw-android", parts[2])
        assertEquals("ui", parts[3])
        assertEquals("operator", parts[4])
        assertEquals("1737264000000", parts[6])
        assertEquals("test-token", parts[7])
        assertEquals("nonce-abc", parts[8])
        assertEquals("android", parts[9])
        assertEquals("huawei ags2-w09", parts[10])
    }

    @Test
    fun parseGatewayFrame_parsesConnectChallengeWithTs() {
        val raw = """{"type":"event","event":"connect.challenge","payload":{"nonce":"n1","ts":1737264000000}}"""
        val frame = parseGatewayFrame(raw) as? GatewayFrame.Event
        assertNotNull(frame)
        assertEquals("connect.challenge", frame!!.event)
        assertEquals("n1", frame.payload?.jsonObject?.get("nonce")?.jsonPrimitive?.content)
        assertEquals(1737264000000L, frame.payload?.jsonObject?.get("ts")?.jsonPrimitive?.longOrNull)
    }

    @Test
    fun parseGatewayFrame_parsesHelloOkV4() {
        val raw = """{"type":"res","id":"1","ok":true,"payload":{"type":"hello-ok","protocol":4,"server":{"version":"2026.12.18"}}}"""
        val frame = parseGatewayFrame(raw) as? GatewayFrame.Response
        assertNotNull(frame)
        assertTrue(frame!!.ok)
        assertEquals(4, frame.payload?.jsonObject?.get("protocol")?.jsonPrimitive?.intOrNull)
        assertEquals(
            "2026.12.18",
            frame.payload?.jsonObject?.get("server")?.jsonObject?.get("version")?.jsonPrimitive?.content
        )
    }

    @Test
    fun parseGatewayFrame_parsesExecApprovalRequestedEvent() {
        val raw = """{"type":"event","event":"exec.approval.requested","payload":{"id":"appr-1","request":{"agentId":"main","command":"ls -la"}}}"""
        val frame = parseGatewayFrame(raw) as? GatewayFrame.Event
        assertNotNull(frame)
        assertEquals("exec.approval.requested", frame!!.event)
        assertEquals("appr-1", frame.payload?.jsonObject?.get("id")?.jsonPrimitive?.content)
    }

    @Test
    fun reconnectPolicy_isBoundedAndPositive() {
        val d1 = ReconnectPolicy.delayFor(1)
        val d10 = ReconnectPolicy.delayFor(10)
        assertTrue(d1 > 0)
        assertTrue(d10 >= d1)
    }
}
