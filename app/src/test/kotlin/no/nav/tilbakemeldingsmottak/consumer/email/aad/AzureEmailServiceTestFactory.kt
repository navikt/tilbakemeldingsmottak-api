package no.nav.tilbakemeldingsmottak.consumer.email.aad

import no.nav.tilbakemeldingsmottak.consumer.email.aad.GraphMailWireMock.Companion.CLIENT_ID
import no.nav.tilbakemeldingsmottak.consumer.email.aad.GraphMailWireMock.Companion.GRAPH_HOST
import no.nav.tilbakemeldingsmottak.consumer.email.aad.GraphMailWireMock.Companion.SENDER_EMAIL
import no.nav.tilbakemeldingsmottak.consumer.email.aad.GraphMailWireMock.Companion.TENANT_ID
import okhttp3.Dns
import org.springframework.test.util.ReflectionTestUtils
import java.net.InetAddress
import java.net.Proxy

/**
 * Bygger AzureEmailService med samme fabrikkmetode som prod, men mot [wireMock].
 *
 * Testen overstyrer bare adresser og TLS-tillit. Graph-kallet går til graph.microsoft.com,
 * og DNS-oppslaget sender det til WireMock. Da kjører også prod-sperren som bare sender
 * token til Graph-verter.
 */
fun createAzureEmailService(wireMock: GraphMailWireMock, certificate: TestCertificate): AzureEmailService {
    val aadProperties = AADProperties().apply {
        tenant = TENANT_ID
        clientId = CLIENT_ID
        clientSecret = "test-client-secret"
        email = SENDER_EMAIL
    }

    val graphClient = AADMailConfiguration.createGraphClient(
        aadProperties,
        customizeCredential = {
            it.authorityHost("https://localhost:${wireMock.httpsPort}")
                .disableInstanceDiscovery()
                .httpClient(certificate.azureHttpClient())
        },
        customizeHttpClient = {
            it.sslSocketFactory(certificate.sslSocketFactory, certificate.trustManager)
                .proxy(Proxy.NO_PROXY)
                .dns(graphHostToLoopback())
        },
    ).apply {
        requestAdapter.baseUrl = "https://$GRAPH_HOST:${wireMock.httpsPort}/v1.0"
    }

    return AzureEmailService(AADMailClientImpl(aadProperties, graphClient)).also {
        ReflectionTestUtils.setField(it, "emailFromAddress", SENDER_EMAIL)
    }
}

private fun graphHostToLoopback() = Dns { host ->
    if (host == GRAPH_HOST) listOf(InetAddress.getLoopbackAddress()) else Dns.SYSTEM.lookup(host)
}
