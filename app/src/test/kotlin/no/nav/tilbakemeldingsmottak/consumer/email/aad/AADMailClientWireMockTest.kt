package no.nav.tilbakemeldingsmottak.consumer.email.aad

import com.azure.core.http.netty.NettyAsyncHttpClientBuilder
import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.containing
import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig
import io.netty.handler.ssl.SslContextBuilder
import no.nav.tilbakemeldingsmottak.consumer.email.SendEmailException
import okhttp3.Dns
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.springframework.test.util.ReflectionTestUtils
import reactor.netty.http.client.HttpClient as ReactorNettyHttpClient
import java.net.InetAddress
import java.net.Proxy
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

class AADMailClientWireMockTest {

    companion object {
        private const val TENANT_ID = "00000000-0000-0000-0000-000000000001"
        private const val CLIENT_ID = "00000000-0000-0000-0000-000000000002"
        private const val SENDER_EMAIL = "sender@example.test"
        private const val GRAPH_HOST = "graph.microsoft.com"
        private const val SEND_MAIL_PATH = "/v1.0/users/sender%40example.test/sendMail"
        private const val ACCESS_TOKEN = "wiremock-graph-access-token"
        private const val KEYSTORE_PASSWORD = "changeit"

        private lateinit var wireMock: WireMockServer
        private lateinit var trustManagerFactory: TrustManagerFactory

        @JvmStatic
        @BeforeAll
        fun startWireMock(@TempDir tempDir: Path) {
            val keyStorePath = tempDir.resolve("wiremock-localhost.p12")
            generateLocalhostKeyStore(keyStorePath)

            val trustStore = KeyStore.getInstance("PKCS12").apply {
                Files.newInputStream(keyStorePath).use { input ->
                    load(input, KEYSTORE_PASSWORD.toCharArray())
                }
            }
            trustManagerFactory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
                init(trustStore)
            }

            wireMock = WireMockServer(
                wireMockConfig()
                    .dynamicPort()
                    .dynamicHttpsPort()
                    .keystorePath(keyStorePath.toAbsolutePath().toString())
                    .keystoreType("PKCS12")
                    .keystorePassword(KEYSTORE_PASSWORD)
                    .keyManagerPassword(KEYSTORE_PASSWORD),
            )
            wireMock.start()
        }

        @JvmStatic
        @AfterAll
        fun stopWireMock() {
            if (::wireMock.isInitialized) {
                wireMock.stop()
            }
        }

        private fun generateLocalhostKeyStore(keyStorePath: Path) {
            val keytoolExecutable = Path.of(System.getProperty("java.home"), "bin", "keytool").toString()
            val process = ProcessBuilder(
                keytoolExecutable,
                "-genkeypair",
                "-alias",
                "wiremock",
                "-keyalg",
                "RSA",
                "-keysize",
                "2048",
                "-validity",
                "1",
                "-storetype",
                "PKCS12",
                "-keystore",
                keyStorePath.toAbsolutePath().toString(),
                "-storepass",
                KEYSTORE_PASSWORD,
                "-dname",
                "CN=localhost",
                "-ext",
                "SAN=dns:localhost,dns:$GRAPH_HOST",
            ).redirectErrorStream(true).start()

            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { "Failed to generate localhost keystore with keytool: $output" }
        }
    }

    @BeforeEach
    fun resetWireMock() {
        wireMock.resetAll()
    }

    @Test
    fun `sends simple email through Azure identity Netty client and Graph SDK`() {
        stubEntraTokenEndpoint()
        stubGraphSendMailEndpoint()

        val emailService = createAzureEmailService()

        emailService.sendSimpleMessage(
            mottaker = "recipient@example.test",
            subject = "Test fra WireMock",
            content = "<p>Hei fra test</p>",
        )

        wireMock.verify(
            1,
            postRequestedFor(urlPathEqualTo("/$TENANT_ID/oauth2/v2.0/token"))
                .withRequestBody(containing("client_id=$CLIENT_ID"))
                .withRequestBody(containing("grant_type=client_credentials"))
                .withRequestBody(containing("scope=https%3A%2F%2F$GRAPH_HOST%2F.default")),
        )
        wireMock.verify(
            1,
            postRequestedFor(urlPathEqualTo(SEND_MAIL_PATH))
                .withHeader("Authorization", equalTo("Bearer $ACCESS_TOKEN"))
                .withHeader("SdkVersion", containing("graph-java"))
                .withRequestBody(matchingJsonPath("$.SaveToSentItems", equalTo("false")))
                .withRequestBody(matchingJsonPath("$.Message.subject", equalTo("Test fra WireMock")))
                .withRequestBody(matchingJsonPath("$.Message.body.content", equalTo("<p>Hei fra test</p>")))
                .withRequestBody(matchingJsonPath("$.Message.from.emailAddress.address", equalTo(SENDER_EMAIL)))
                .withRequestBody(
                    matchingJsonPath("$.Message.toRecipients[0].emailAddress.address", equalTo("recipient@example.test")),
                ),
        )
    }

    @Test
    fun `sends email with pdf attachment through Azure identity Netty client and Graph SDK`() {
        stubEntraTokenEndpoint()
        stubGraphSendMailEndpoint()

        val emailService = createAzureEmailService()
        val pdfBytes = "%PDF-1.4 test".toByteArray()

        emailService.sendMessageWithAttachments(
            mottaker = "recipient@example.test",
            subject = "Vedleggstest",
            content = "<p>Se vedlegg</p>",
            attachment = pdfBytes,
            attachmentName = "klage.pdf",
        )

        wireMock.verify(
            1,
            postRequestedFor(urlPathEqualTo("/$TENANT_ID/oauth2/v2.0/token")),
        )
        wireMock.verify(
            1,
            postRequestedFor(urlPathEqualTo(SEND_MAIL_PATH))
                .withHeader("Authorization", equalTo("Bearer $ACCESS_TOKEN"))
                .withRequestBody(matchingJsonPath("$.Message.attachments[0].name", equalTo("klage.pdf")))
                .withRequestBody(matchingJsonPath("$.Message.attachments[0].contentType", equalTo("application/pdf")))
                .withRequestBody(
                    matchingJsonPath(
                        "$.Message.attachments[0].contentBytes",
                        equalTo(Base64.getEncoder().encodeToString(pdfBytes)),
                    ),
                ),
        )
    }

    @Test
    fun `throws SendEmailException when Graph rejects sendMail`() {
        stubEntraTokenEndpoint()
        wireMock.stubFor(
            post(urlPathEqualTo(SEND_MAIL_PATH))
                .willReturn(
                    aResponse()
                        .withStatus(500)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""{"error":{"code":"generalException","message":"Avvist av Graph i test"}}"""),
                ),
        )

        val emailService = createAzureEmailService()

        val exception = assertThrows<SendEmailException> {
            emailService.sendSimpleMessage("recipient@example.test", "Feiltest", "<p>Feiler</p>")
        }
        assertTrue(exception.message.orEmpty().contains("Avvist av Graph i test"), "Uventet feilmelding: ${exception.message}")
        wireMock.verify(1, postRequestedFor(urlPathEqualTo(SEND_MAIL_PATH)))
    }

    @Test
    fun `throws SendEmailException without calling Graph when token request fails`() {
        wireMock.stubFor(
            post(urlPathEqualTo("/$TENANT_ID/oauth2/v2.0/token"))
                .willReturn(
                    aResponse()
                        .withStatus(400)
                        .withHeader("Content-Type", "application/json")
                        .withBody(
                            """
                            {
                              "error": "invalid_client",
                              "error_description": "Avvist av Entra i test"
                            }
                            """.trimIndent(),
                        ),
                ),
        )
        stubGraphSendMailEndpoint()

        val emailService = createAzureEmailService()

        val exception = assertThrows<SendEmailException> {
            emailService.sendSimpleMessage("recipient@example.test", "Feiltest", "<p>Feiler</p>")
        }
        assertTrue(exception.message.orEmpty().contains("Avvist av Entra i test"), "Uventet feilmelding: ${exception.message}")
        wireMock.verify(1, postRequestedFor(urlPathEqualTo("/$TENANT_ID/oauth2/v2.0/token")))
        wireMock.verify(0, postRequestedFor(urlPathEqualTo(SEND_MAIL_PATH)))
    }

    private fun stubEntraTokenEndpoint() {
        wireMock.stubFor(
            post(urlPathEqualTo("/$TENANT_ID/oauth2/v2.0/token"))
                .willReturn(
                    aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(
                            """
                            {
                              "token_type": "Bearer",
                              "expires_in": 3600,
                              "access_token": "$ACCESS_TOKEN"
                            }
                            """.trimIndent(),
                        ),
                ),
        )
    }

    private fun stubGraphSendMailEndpoint() {
        wireMock.stubFor(
            post(urlPathEqualTo(SEND_MAIL_PATH))
                .willReturn(aResponse().withStatus(202)),
        )
    }

    private fun createAzureEmailService(): AzureEmailService {
        val httpsBaseUrl = "https://localhost:${wireMock.httpsPort()}"
        val x509TrustManager = trustManagerFactory.trustManagers.filterIsInstance<X509TrustManager>().first()

        val nettySslContext = SslContextBuilder.forClient()
            .trustManager(trustManagerFactory)
            .build()
        val azureHttpClient = NettyAsyncHttpClientBuilder(
            ReactorNettyHttpClient.create().secure { it.sslContext(nettySslContext) },
        ).build()

        val okHttpSslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(x509TrustManager), null)
        }

        val aadProperties = AADProperties().apply {
            tenant = TENANT_ID
            clientId = CLIENT_ID
            clientSecret = "test-client-secret"
            email = SENDER_EMAIL
        }

        // Bruker samme fabrikkmetode som prod. Testen overstyrer bare adresser og TLS-tillit.
        // Graph-kallet går til graph.microsoft.com, som DNS-oppslaget under sender til WireMock.
        // Da kjører også prod-sperren som bare sender token til Graph-verter.
        val graphClient = AADMailConfiguration.createGraphClient(
            aadProperties,
            customizeCredential = {
                it.authorityHost(httpsBaseUrl)
                    .disableInstanceDiscovery()
                    .httpClient(azureHttpClient)
            },
            customizeHttpClient = {
                it.sslSocketFactory(okHttpSslContext.socketFactory, x509TrustManager)
                    .proxy(Proxy.NO_PROXY)
                    .dns { host ->
                        if (host == GRAPH_HOST) listOf(InetAddress.getLoopbackAddress()) else Dns.SYSTEM.lookup(host)
                    }
            },
        ).apply {
            requestAdapter.baseUrl = "https://$GRAPH_HOST:${wireMock.httpsPort()}/v1.0"
        }

        val mailClient = AADMailClientImpl(aadProperties, graphClient)
        return AzureEmailService(mailClient).also {
            ReflectionTestUtils.setField(it, "emailFromAddress", SENDER_EMAIL)
        }
    }
}
