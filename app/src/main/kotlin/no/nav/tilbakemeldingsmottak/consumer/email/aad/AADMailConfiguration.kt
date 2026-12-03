package no.nav.tilbakemeldingsmottak.consumer.email.aad

import com.azure.identity.ClientSecretCredentialBuilder
import com.microsoft.graph.core.authentication.AzureIdentityAuthenticationProvider
import com.microsoft.graph.core.requests.GraphClientFactory
import com.microsoft.graph.serviceclient.GraphServiceClient
import okhttp3.OkHttpClient
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Profile

@Configuration
@Profile("nais")
@ConditionalOnProperty(prefix = "email", name = ["enabled"], havingValue = "true")
class AADMailConfiguration(private val aadProperties: AADProperties) {

    private val MICROSOFT_GRAPH_SCOPE_V2: String = "https://graph.microsoft.com/"

    private val MICROSOFT_GRAPH_SCOPES: Set<String> = java.util.Set.of(
        MICROSOFT_GRAPH_SCOPE_V2 + ".default",
        MICROSOFT_GRAPH_SCOPE_V2 + "Mail.Send"
    )

    @Bean
    fun getGraphClient(): GraphServiceClient {
        return createGraphClient(aadProperties)
    }

    companion object {
        /**
         * Bygger Graph-klienten på samme måte som `GraphServiceClient(credential)`:
         * standard Azure HTTP-klient for token, og Graph-middleware i OkHttp-klienten.
         * Testene bruker parameterne til å peke mot en lokal server og stole på et testsertifikat.
         */
        fun createGraphClient(
            aadProperties: AADProperties,
            customizeCredential: (ClientSecretCredentialBuilder) -> ClientSecretCredentialBuilder = { it },
            customizeHttpClient: (OkHttpClient.Builder) -> OkHttpClient.Builder = { it },
        ): GraphServiceClient {
            val credential = customizeCredential(
                ClientSecretCredentialBuilder()
                    .tenantId(aadProperties.tenant)
                    .clientId(aadProperties.clientId)
                    .clientSecret(aadProperties.clientSecret)
            ).build()
            val authProvider = AzureIdentityAuthenticationProvider(credential, emptyArray())
            val httpClient = customizeHttpClient(
                GraphClientFactory.create(GraphServiceClient.getGraphClientOptions())
            ).build()
            return GraphServiceClient(authProvider, httpClient)
        }
    }
}
