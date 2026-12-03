package no.nav.tilbakemeldingsmottak.consumer.email.aad

import com.azure.core.http.HttpClient
import com.azure.core.http.netty.NettyAsyncHttpClientBuilder
import io.netty.handler.ssl.SslContextBuilder
import reactor.netty.http.client.HttpClient as ReactorNettyHttpClient
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Selvsignert sertifikat for TLS mot WireMock i tester.
 * WireMock bruker keystoren, og klientene stoler bare på dette sertifikatet.
 */
class TestCertificate private constructor(val keyStorePath: Path) {

    companion object {
        const val KEYSTORE_PASSWORD = "changeit"

        /** Lager et sertifikat som gjelder for [hosts]. Krever `keytool` fra JDK-en. */
        fun generate(directory: Path, vararg hosts: String): TestCertificate {
            val keyStorePath = directory.resolve("wiremock.p12")
            val keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString()
            val process = ProcessBuilder(
                keytool,
                "-genkeypair",
                "-alias", "wiremock",
                "-keyalg", "RSA",
                "-keysize", "2048",
                "-validity", "1",
                "-storetype", "PKCS12",
                "-keystore", keyStorePath.toAbsolutePath().toString(),
                "-storepass", KEYSTORE_PASSWORD,
                "-dname", "CN=${hosts.first()}",
                "-ext", "SAN=" + hosts.joinToString(",") { "dns:$it" },
            ).redirectErrorStream(true).start()

            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { "Failed to generate keystore with keytool: $output" }
            return TestCertificate(keyStorePath)
        }
    }

    private val trustManagerFactory: TrustManagerFactory =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            val trustStore = KeyStore.getInstance("PKCS12").apply {
                Files.newInputStream(keyStorePath).use { load(it, KEYSTORE_PASSWORD.toCharArray()) }
            }
            init(trustStore)
        }

    val trustManager: X509TrustManager =
        trustManagerFactory.trustManagers.filterIsInstance<X509TrustManager>().first()

    /** For OkHttp-klienten til Graph SDK. */
    val sslSocketFactory: SSLSocketFactory =
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustManager), null) }.socketFactory

    /** Netty-klient for azure-identity, bygget med samme builder som standardklienten i prod. */
    fun azureHttpClient(): HttpClient {
        val sslContext = SslContextBuilder.forClient().trustManager(trustManagerFactory).build()
        return NettyAsyncHttpClientBuilder(
            ReactorNettyHttpClient.create().secure { it.sslContext(sslContext) },
        ).build()
    }
}
