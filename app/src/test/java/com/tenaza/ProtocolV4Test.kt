package com.tenaza

import com.tenaza.data.remote.ChatStreamParser
import com.tenaza.data.remote.ws.GatewayConnectParams
import com.tenaza.data.remote.ws.GatewayFrame
import com.tenaza.data.remote.ws.GatewayUrlValidator
import com.tenaza.data.remote.ws.ReconnectPolicy
import com.tenaza.data.remote.ws.parseGatewayFrame
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.bouncycastle.crypto.generators.Ed25519KeyPairGenerator
import org.bouncycastle.crypto.params.Ed25519KeyGenerationParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

class ProtocolV4Test {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun buildSignaturePayload_usesExpectedV3FormatAndTrimsMetadata() {
        val params = GatewayConnectParams(
            url = "ws://127.0.0.1:19877",
            token = "test-token",
            deviceId = "dev-123",
            publicKeyBase64 = "pubkey",
            platform = "  Android  ",
            deviceFamily = "  Huawei AGS2-W09  "
        )
        val payload = params.buildSignaturePayload(nonce = "nonce-abc", signedAtMs = 1737264000000L)
        val parts = payload.split("|")
        assertEquals(11, parts.size)
        assertEquals("v3", parts[0])
        assertEquals("dev-123", parts[1])
        assertEquals("openclaw-android", parts[2])
        assertEquals("ui", parts[3])
        assertEquals("operator", parts[4])
        assertTrue(parts[5].contains("operator.admin"))
        assertTrue(parts[5].contains("operator.cron"))
        assertEquals("1737264000000", parts[6])
        assertEquals("test-token", parts[7])
        assertEquals("nonce-abc", parts[8])
        assertEquals("android", parts[9])
        assertEquals("huawei ags2-w09", parts[10])
    }

    @Test
    fun ed25519Signature_verifiesAgainstV3PayloadAndDeviceIdFingerprint() {
        val gen = Ed25519KeyPairGenerator()
        gen.init(Ed25519KeyGenerationParameters(SecureRandom()))
        val kp = gen.generateKeyPair()
        val priv = kp.private as Ed25519PrivateKeyParameters
        val pub = kp.public as Ed25519PublicKeyParameters

        val pubB64Url = Base64.getUrlEncoder().withoutPadding().encodeToString(pub.encoded)
        val deviceId = MessageDigest.getInstance("SHA-256").digest(pub.encoded)
            .joinToString("") { "%02x".format(it) }
        assertEquals(64, deviceId.length)

        val params = GatewayConnectParams(
            url = "ws://127.0.0.1:19877",
            token = "",
            deviceToken = "dev-tok-999",
            deviceId = deviceId,
            publicKeyBase64 = pubB64Url,
            deviceFamily = "HUAWEI AGS2_W09"
        )
        assertEquals("dev-tok-999", params.effectiveAuthToken)

        val payloadBytes = params.buildSignaturePayload("challenge-nonce-1", 1798429000000L)
            .toByteArray(Charsets.UTF_8)
        val signer = Ed25519Signer().apply {
            init(true, priv)
            update(payloadBytes, 0, payloadBytes.size)
        }
        val sigB64Url = Base64.getUrlEncoder().withoutPadding().encodeToString(signer.generateSignature())

        val decodedSig = Base64.getUrlDecoder().decode(sigB64Url)
        val verifier = Ed25519Signer().apply {
            init(false, pub)
            update(payloadBytes, 0, payloadBytes.size)
        }
        assertTrue(verifier.verifySignature(decodedSig))
    }

    @Test
    fun parseGatewayFrame_parsesConnectChallengeAndHelloOkV4() {
        val rawChallenge = """{"type":"event","event":"connect.challenge","payload":{"nonce":"n1","ts":1737264000000}}"""
        val challenge = parseGatewayFrame(rawChallenge) as? GatewayFrame.Event
        assertNotNull(challenge)
        assertEquals("connect.challenge", challenge!!.event)
        assertEquals("n1", challenge.payload?.jsonObject?.get("nonce")?.jsonPrimitive?.content)
        assertEquals(1737264000000L, challenge.payload?.jsonObject?.get("ts")?.jsonPrimitive?.longOrNull)

        val rawHello = """{"type":"res","id":"1","ok":true,"payload":{"type":"hello-ok","protocol":4,"server":{"version":"2026.12.18"},"snapshot":{"uptimeMs":45000},"policy":{"tickIntervalMs":15000}}}"""
        val hello = parseGatewayFrame(rawHello) as? GatewayFrame.Response
        assertNotNull(hello)
        assertTrue(hello!!.ok)
        assertEquals(4, hello.payload?.jsonObject?.get("protocol")?.jsonPrimitive?.intOrNull)
        assertEquals("2026.12.18", hello.payload?.jsonObject?.get("server")?.jsonObject?.get("version")?.jsonPrimitive?.content)
        assertNull(parseGatewayFrame("not-json"))
    }

    @Test
    fun gatewayError_classifiesTerminalAuthPairingAndRetryableStartupErrors() {
        val pairingRaw = """{"type":"res","id":"c1","ok":false,"error":{"code":"NOT_PAIRED","message":"device pairing required","details":{"code":"PAIRING_REQUIRED","requestId":"req-42","waitForResolution":true}}}"""
        val pairingFrame = parseGatewayFrame(pairingRaw) as GatewayFrame.Response
        val pairingErr = pairingFrame.error!!
        assertEquals("PAIRING_REQUIRED", pairingErr.detailCode)
        assertEquals("req-42", pairingErr.pairingRequestId)
        assertTrue(pairingErr.waitForResolution)
        assertTrue(pairingErr.shouldPauseAutoReconnect())
        assertTrue(pairingErr.toUserFriendlyMessage().contains("req-42"))

        val tokenRaw = """{"type":"res","id":"c2","ok":false,"error":{"code":"UNAUTHORIZED","message":"gateway token mismatch","details":{"code":"AUTH_TOKEN_MISMATCH"}}}"""
        val tokenErr = (parseGatewayFrame(tokenRaw) as GatewayFrame.Response).error!!
        assertTrue(tokenErr.shouldPauseAutoReconnect())

        val startupRaw = """{"type":"res","id":"c3","ok":false,"error":{"code":"UNAVAILABLE","message":"starting","retryable":true,"retryAfterMs":1500,"details":{"reason":"startup-sidecars"}}}"""
        val startupErr = (parseGatewayFrame(startupRaw) as GatewayFrame.Response).error!!
        assertFalse(startupErr.shouldPauseAutoReconnect())
        assertEquals(1500L, startupErr.detailRetryAfterMs)
    }

    @Test
    fun chatStreamParser_handlesProtocolV4SnapshotPlusIncrementalDeltaAppendsAndReplace() {
        // Frame 1: v4 envía message snapshot que YA incluye deltaText ("Hola")
        val frame1 = json.parseToJsonElement(
            """{"state":"delta","deltaText":"Hola","message":{"role":"assistant","content":[{"type":"thinking","thinking":"..."},{"type":"text","text":"Hola"}]}}"""
        ).jsonObject
        val u1 = ChatStreamParser.resolveChatEvent(frame1, "") as ChatStreamParser.StreamUpdate.Delta
        assertEquals("Hola", u1.fullText)

        // Frame 2: v4 omite message y envía solo deltaText (" mundo")
        val frame2 = json.parseToJsonElement(
            """{"state":"delta","deltaText":" mundo"}"""
        ).jsonObject
        val u2 = ChatStreamParser.resolveChatEvent(frame2, u1.fullText) as ChatStreamParser.StreamUpdate.Delta
        assertEquals("Hola mundo", u2.fullText)

        // Frame 3: replace=true sin message reemplaza el texto completo
        val frame3 = json.parseToJsonElement(
            """{"state":"delta","deltaText":"Respuesta reemplazada","replace":true}"""
        ).jsonObject
        val u3 = ChatStreamParser.resolveChatEvent(frame3, u2.fullText) as ChatStreamParser.StreamUpdate.Delta
        assertEquals("Respuesta reemplazada", u3.fullText)

        // Frame 4: error con errorDetail v4
        val errFrame = json.parseToJsonElement(
            """{"state":"error","errorDetail":{"provider":"openai","httpStatus":429,"providerErrorMessagePreview":"Quota exceeded"}}"""
        ).jsonObject
        val uErr = ChatStreamParser.resolveChatEvent(errFrame, "") as ChatStreamParser.StreamUpdate.Error
        assertEquals("openai HTTP 429: Quota exceeded", uErr.errorMessage)
    }

    @Test
    fun gatewayUrlValidator_normalizesPrivateTailscaleAndUpgradesPublicTls() {
        val loopback = GatewayUrlValidator.validateAndNormalize("http://127.0.0.1:19877")
        assertEquals("ws://127.0.0.1:19877", (loopback as GatewayUrlValidator.ValidationResult.Valid).normalizedWsUrl)

        val tailscaleNoScheme = GatewayUrlValidator.validateAndNormalize("100.88.12.4:18789")
        assertEquals("ws://100.88.12.4:18789", (tailscaleNoScheme as GatewayUrlValidator.ValidationResult.Valid).normalizedWsUrl)

        val publicWs = GatewayUrlValidator.validateAndNormalize("ws://gateway.example.com:443")
        assertEquals("wss://gateway.example.com:443", (publicWs as GatewayUrlValidator.ValidationResult.Valid).normalizedWsUrl)

        val invalidSpace = GatewayUrlValidator.validateAndNormalize("ws://bad host:18789")
        assertTrue(invalidSpace is GatewayUrlValidator.ValidationResult.Invalid)

        val invalidOctet = GatewayUrlValidator.validateAndNormalize("ws://999.1.1.1:18789")
        assertTrue(invalidOctet is GatewayUrlValidator.ValidationResult.Invalid)
    }

    @Test
    fun reconnectPolicy_isBoundedAndExponential() {
        val d1 = ReconnectPolicy.delayFor(1)
        val d3 = ReconnectPolicy.delayFor(3)
        val d20 = ReconnectPolicy.delayFor(20)
        assertTrue(d1 in 2000L..2500L)
        assertTrue(d3 >= d1)
        assertTrue(d20 <= 30_500L)
    }
}
