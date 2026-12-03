package no.nav.tilbakemeldingsmottak.consumer.email.aad

import com.github.tomakehurst.wiremock.client.WireMock.containing
import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath
import no.nav.tilbakemeldingsmottak.consumer.email.SendEmailException
import no.nav.tilbakemeldingsmottak.consumer.email.aad.GraphMailWireMock.Companion.ACCESS_TOKEN
import no.nav.tilbakemeldingsmottak.consumer.email.aad.GraphMailWireMock.Companion.CLIENT_ID
import no.nav.tilbakemeldingsmottak.consumer.email.aad.GraphMailWireMock.Companion.GRAPH_HOST
import no.nav.tilbakemeldingsmottak.consumer.email.aad.GraphMailWireMock.Companion.SENDER_EMAIL
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.Base64

/**
 * Sender e-post gjennom ekte azure-identity, Netty og Graph SDK mot WireMock over TLS.
 * Fanger oppgraderinger som ødelegger mailutsending, se #397.
 */
class AADMailClientWireMockTest {

    companion object {
        private const val RECIPIENT = "recipient@example.test"

        private lateinit var certificate: TestCertificate
        private lateinit var wireMock: GraphMailWireMock

        @JvmStatic
        @BeforeAll
        fun start(@TempDir tempDir: Path) {
            certificate = TestCertificate.generate(tempDir, "localhost", GRAPH_HOST)
            wireMock = GraphMailWireMock(certificate).apply { start() }
        }

        @JvmStatic
        @AfterAll
        fun stop() {
            if (::wireMock.isInitialized) wireMock.stop()
        }
    }

    @BeforeEach
    fun reset() {
        wireMock.reset()
    }

    @Test
    fun `sends simple email through Azure identity Netty client and Graph SDK`() {
        wireMock.stubTokenOk()
        wireMock.stubSendMailAccepted()

        emailService().sendSimpleMessage(RECIPIENT, "Test fra WireMock", "<p>Hei fra test</p>")

        wireMock.verify(
            1,
            wireMock.tokenRequest()
                .withRequestBody(containing("client_id=$CLIENT_ID"))
                .withRequestBody(containing("grant_type=client_credentials"))
                .withRequestBody(containing("scope=https%3A%2F%2F$GRAPH_HOST%2F.default")),
        )
        wireMock.verify(
            1,
            wireMock.sendMailRequest()
                .withHeader("Authorization", equalTo("Bearer $ACCESS_TOKEN"))
                .withHeader("SdkVersion", containing("graph-java"))
                .withRequestBody(matchingJsonPath("$.SaveToSentItems", equalTo("false")))
                .withRequestBody(matchingJsonPath("$.Message.subject", equalTo("Test fra WireMock")))
                .withRequestBody(matchingJsonPath("$.Message.body.content", equalTo("<p>Hei fra test</p>")))
                .withRequestBody(matchingJsonPath("$.Message.from.emailAddress.address", equalTo(SENDER_EMAIL)))
                .withRequestBody(matchingJsonPath("$.Message.toRecipients[0].emailAddress.address", equalTo(RECIPIENT))),
        )
    }

    @Test
    fun `sends email with pdf attachment through Azure identity Netty client and Graph SDK`() {
        wireMock.stubTokenOk()
        wireMock.stubSendMailAccepted()
        val pdfBytes = "%PDF-1.4 test".toByteArray()

        emailService().sendMessageWithAttachments(RECIPIENT, "Vedleggstest", "<p>Se vedlegg</p>", pdfBytes, "klage.pdf")

        wireMock.verify(1, wireMock.tokenRequest())
        wireMock.verify(
            1,
            wireMock.sendMailRequest()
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
        wireMock.stubTokenOk()
        wireMock.stubSendMailFails("Avvist av Graph i test")

        val exception = assertThrows<SendEmailException> {
            emailService().sendSimpleMessage(RECIPIENT, "Feiltest", "<p>Feiler</p>")
        }

        assertMessageContains(exception, "Avvist av Graph i test")
        wireMock.verify(1, wireMock.sendMailRequest())
    }

    @Test
    fun `throws SendEmailException without calling Graph when token request fails`() {
        wireMock.stubTokenRejected("Avvist av Entra i test")
        wireMock.stubSendMailAccepted()

        val exception = assertThrows<SendEmailException> {
            emailService().sendSimpleMessage(RECIPIENT, "Feiltest", "<p>Feiler</p>")
        }

        assertMessageContains(exception, "Avvist av Entra i test")
        wireMock.verify(1, wireMock.tokenRequest())
        wireMock.verify(0, wireMock.sendMailRequest())
    }

    private fun emailService() = createAzureEmailService(wireMock, certificate)

    private fun assertMessageContains(exception: Exception, expected: String) {
        assertTrue(exception.message.orEmpty().contains(expected), "Uventet feilmelding: ${exception.message}")
    }
}
