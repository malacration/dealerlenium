package br.andrew.dealerlenium.infrastructure

import br.andrew.dealerlenium.anyArg
import br.andrew.dealerlenium.repositorys.TransactionRepository
import br.andrew.dealerlenium.service.OpenTransactionSettlementProcessor
import br.andrew.dealerlenium.service.PixPagamentoService
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.verify
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.mongodb.autoconfigure.MongoConnectionDetails
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.test.context.bean.override.mockito.MockitoBean
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.Optional
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Com `security.auth-enabled=false` a cadeia libera tudo (uso local/homologacao) e nao cria o JwtDecoder.
 * O contexto tambem usa a chave antiga do Mongo, para garantir que ela continua valendo no Boot 4.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "security.auth-enabled=false",
        "keycloak.issuer-uri=https://keycloak.test/realms/rovema",
        "dealer.login-url=http://127.0.0.1:9/login",
        "dealer.index-url=http://127.0.0.1:9/index",
        "dealer.tipo-titulo=TESTE",
        "dealer.startup-login-enabled=false",
        "dealer.session-expiry-job-enabled=false",
        "dealer.transaction-monitoring.enabled=false",
        "uzzipix.base-url=http://127.0.0.1:9/uzzipix",
        // Chave do Boot 3, como na configuracao externa de hmg/prd: o properties-migrator a remapeia.
        "spring.data.mongodb.uri=mongodb://127.0.0.1:9/dealerlenium-legado",
    ],
)
class SecurityAuthDisabledIntegrationTest {

    @Autowired
    private lateinit var environment: Environment

    @Autowired
    private lateinit var jwtDecoders: org.springframework.beans.factory.ObjectProvider<JwtDecoder>

    @Autowired
    private lateinit var mongoConnectionDetails: MongoConnectionDetails

    @MockitoBean
    private lateinit var transactionRepository: TransactionRepository

    @MockitoBean
    private lateinit var pixPagamentoService: PixPagamentoService

    @MockitoBean
    private lateinit var openTransactionSettlementProcessor: OpenTransactionSettlementProcessor

    @Test
    fun `sem autenticacao todas as rotas ficam liberadas`() {
        given(transactionRepository.findById(anyArg())).willReturn(Optional.empty())

        assertEquals(200, get("/api/debug/artifacts").statusCode())
        // Chega no controller (404 da transacao inexistente), em vez de 401.
        assertEquals(404, get("/pix/transaction/abc").statusCode())
        verify(transactionRepository).findById("abc")
        // Token invalido e ignorado: nao ha resource server configurado.
        assertEquals(200, send("GET", "/api/debug/artifacts", "Bearer lixo").statusCode())
        assertTrue(jwtDecoders.ifAvailable == null, "JwtDecoder nao deveria existir com auth desabilitada")
    }

    @Test
    fun `chave spring_data_mongodb_uri do Boot 3 continua valendo`() {
        val connectionString = mongoConnectionDetails.connectionString
        assertEquals(listOf("127.0.0.1:9"), connectionString.hosts)
        assertEquals("dealerlenium-legado", connectionString.database)
    }

    private fun get(path: String) = send("GET", path)

    private fun send(method: String, path: String, authorization: String? = null): HttpResponse<String> {
        val port = environment.getRequiredProperty("local.server.port")
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path"))
            .method(method, HttpRequest.BodyPublishers.noBody())
            .apply { authorization?.let { header("Authorization", it) } }
            .build()
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString())
    }
}
