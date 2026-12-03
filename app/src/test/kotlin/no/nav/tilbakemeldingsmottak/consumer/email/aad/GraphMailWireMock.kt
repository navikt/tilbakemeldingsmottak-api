package no.nav.tilbakemeldingsmottak.consumer.email.aad

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig
import com.github.tomakehurst.wiremock.matching.RequestPatternBuilder

/**
 * WireMock over TLS som spiller både Entra (token) og Microsoft Graph (sendMail).
 */
class GraphMailWireMock(certificate: TestCertificate) {

    companion object {
        const val TENANT_ID = "00000000-0000-0000-0000-000000000001"
        const val CLIENT_ID = "00000000-0000-0000-0000-000000000002"
        const val SENDER_EMAIL = "sender@example.test"
        const val GRAPH_HOST = "graph.microsoft.com"
        const val ACCESS_TOKEN = "wiremock-graph-access-token"

        private const val TOKEN_PATH = "/$TENANT_ID/oauth2/v2.0/token"
        private const val SEND_MAIL_PATH = "/v1.0/users/sender%40example.test/sendMail"
    }

    private val server = WireMockServer(
        wireMockConfig()
            .dynamicPort()
            .dynamicHttpsPort()
            .keystorePath(certificate.keyStorePath.toAbsolutePath().toString())
            .keystoreType("PKCS12")
            .keystorePassword(TestCertificate.KEYSTORE_PASSWORD)
            .keyManagerPassword(TestCertificate.KEYSTORE_PASSWORD),
    )

    val httpsPort: Int get() = server.httpsPort()

    fun start() = server.start()

    fun stop() = server.stop()

    fun reset() = server.resetAll()

    fun stubTokenOk() = stubToken(
        jsonResponse(
            200,
            """{"token_type": "Bearer", "expires_in": 3600, "access_token": "$ACCESS_TOKEN"}""",
        ),
    )

    fun stubTokenRejected(description: String) = stubToken(
        jsonResponse(400, """{"error": "invalid_client", "error_description": "$description"}"""),
    )

    fun stubSendMailAccepted() = stubSendMail(aResponse().withStatus(202))

    fun stubSendMailFails(message: String) = stubSendMail(
        jsonResponse(500, """{"error": {"code": "generalException", "message": "$message"}}"""),
    )

    fun tokenRequest(): RequestPatternBuilder = postRequestedFor(urlPathEqualTo(TOKEN_PATH))

    fun sendMailRequest(): RequestPatternBuilder = postRequestedFor(urlPathEqualTo(SEND_MAIL_PATH))

    fun verify(count: Int, request: RequestPatternBuilder) = server.verify(count, request)

    private fun stubToken(response: ResponseDefinitionBuilder) {
        server.stubFor(post(urlPathEqualTo(TOKEN_PATH)).willReturn(response))
    }

    private fun stubSendMail(response: ResponseDefinitionBuilder) {
        server.stubFor(post(urlPathEqualTo(SEND_MAIL_PATH)).willReturn(response))
    }

    private fun jsonResponse(status: Int, body: String): ResponseDefinitionBuilder =
        aResponse()
            .withStatus(status)
            .withHeader("Content-Type", "application/json")
            .withBody(body)
}
