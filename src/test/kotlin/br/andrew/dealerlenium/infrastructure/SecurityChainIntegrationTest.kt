package br.andrew.dealerlenium.infrastructure

import br.andrew.dealerlenium.anyArg
import br.andrew.dealerlenium.model.PixTransactionConsultationResponse
import br.andrew.dealerlenium.repositorys.TransactionRepository
import br.andrew.dealerlenium.service.OpenTransactionSettlementProcessor
import br.andrew.dealerlenium.service.PixPagamentoService
import com.nimbusds.jose.JOSEObjectType
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.clearInvocations
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
import java.util.Date
import java.util.Optional
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val ISSUER = "https://keycloak.test/realms/rovema"

/**
 * Exercita a cadeia real do Spring Security por HTTP (Tomcat em porta aleatoria): SecurityConfig,
 * CorsConfig, o JwtDecoder de producao (JWKS + validacao de issuer e sub) e o
 * KeycloakJwtRolesConverter. Nada de seguranca e mockado; o JWKS e servido localmente.
 * So os servicos de negocio (Mongo, PSP) sao mocks, para o teste nao depender de sistemas externos.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "security.auth-enabled=true",
        "keycloak.issuer-uri=$ISSUER",
        "dealer.login-url=http://127.0.0.1:9/login",
        "dealer.index-url=http://127.0.0.1:9/index",
        "dealer.tipo-titulo=TESTE",
        "dealer.startup-login-enabled=false",
        "dealer.session-expiry-job-enabled=false",
        "dealer.transaction-monitoring.enabled=false",
        "uzzipix.base-url=http://127.0.0.1:9/uzzipix",
        "spring.mongodb.uri=mongodb://127.0.0.1:9/dealerlenium-test",
        "spring.data.mongodb.uri=mongodb://127.0.0.1:9/dealerlenium-test",
        "empresa.configuracoes.FILIAL_A.cnpj=00000000000191",
        "empresa.configuracoes.FILIAL_A.marca=TESTE",
        "empresa.configuracoes.FILIAL_A.descricao=Filial A",
        "empresa.configuracoes.FILIAL_A.adiantamento.conta-gerencial-identificador=1",
        "empresa.configuracoes.FILIAL_A.adiantamento.tipo-codigo=2",
        "empresa.configuracoes.FILIAL_A.adiantamento.tipo-documento-codigo=3",
        "empresa.configuracoes.FILIAL_A.adiantamento.departamento=TESTE",
        "empresa.configuracoes.FILIAL_A.adiantamento.tipo-ficha-razao=TESTE",
    ],
)
class SecurityChainIntegrationTest {

    @Autowired
    private lateinit var environment: Environment

    @MockitoBean
    private lateinit var transactionRepository: TransactionRepository

    @MockitoBean
    private lateinit var pixPagamentoService: PixPagamentoService

    @MockitoBean
    private lateinit var openTransactionSettlementProcessor: OpenTransactionSettlementProcessor

    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()

    @BeforeEach
    fun resetMocks() {
        clearInvocations(transactionRepository, pixPagamentoService, openTransactionSettlementProcessor)
        given(transactionRepository.findById(anyArg())).willReturn(Optional.empty())
    }

    @Test
    fun `rotas publicas respondem sem token`() {
        given(pixPagamentoService.verificarPixCompartilhado(anyArg()))
            .willReturn(PixTransactionConsultationResponse(txId = "TX1", status = "Pago"))

        assertStatus(200, call("GET", "/")).also { assertTrue("dealerlenium" in it.body()) }
        assertStatus(200, call("GET", "/health"))
        assertStatus(200, call("POST", "/pix/share/verify", body = """{"txId":"TX1"}"""))
            .also { assertTrue("\"txId\":\"TX1\"" in it.body(), it.body()) }
        verify(pixPagamentoService).verificarPixCompartilhado(anyArg())
    }

    @Test
    fun `rotas protegidas exigem token`() {
        listOf(
            "GET" to "/usuario/empresas",
            "GET" to "/branch",
            "GET" to "/api/contas-receber",
            "GET" to "/api/transactions",
            "GET" to "/api/transactions/abc",
            "GET" to "/pix/transaction/abc",
            "GET" to "/pix/contas-receber/1",
            "GET" to "/api/debug/artifacts",
            "GET" to "/api/debug/pessoa/1",
            "POST" to "/pix/adiantamento",
            "POST" to "/api/transactions/abc/retry-settlement",
            "POST" to "/pix/share/verify/",
            "GET" to "/pix/share/verify",
            "GET" to "/rota-inexistente",
        ).forEach { (method, path) ->
            val response = call(method, path, body = if (method == "POST") "{}" else null)
            assertStatus(401, response)
            assertTrue(
                response.headers().firstValue("WWW-Authenticate").orElse("").startsWith("Bearer"),
                "$method $path sem WWW-Authenticate Bearer",
            )
        }
        verifyNoInteractions(transactionRepository, openTransactionSettlementProcessor)
    }

    @Test
    fun `papeis do token viram authorities em maiusculas`() {
        val realm = token(realmRoles = listOf("filial_a"))
        assertStatus(200, call("GET", "/usuario/empresas", realm))
            .also { assertEquals("""[{"id":"FILIAL_A","label":"Filial A"}]""", it.body()) }

        val client = token(clientRoles = mapOf("front-pix" to listOf(" Filial_A ")))
        assertStatus(200, call("GET", "/usuario/empresas", client))
            .also { assertEquals("""[{"id":"FILIAL_A","label":"Filial A"}]""", it.body()) }

        assertStatus(200, call("GET", "/usuario/empresas", token(realmRoles = emptyList())))
            .also { assertEquals("[]", it.body()) }
    }

    @Test
    fun `debug exige DEBUG ou ADMIN`() {
        assertStatus(403, call("GET", "/api/debug/artifacts", token(realmRoles = listOf("filial_a"))))
        assertStatus(403, call("GET", "/api/debug/pessoa/1", token(realmRoles = listOf("filial_a"))))
        assertStatus(200, call("GET", "/api/debug/artifacts", token(realmRoles = listOf("debug"))))
            .also { assertTrue("\"directory\"" in it.body()) }
        assertStatus(200, call("GET", "/api/debug/artifacts", token(clientRoles = mapOf("x" to listOf("admin")))))
    }

    @Test
    fun `retry de baixa exige ADMIN`() {
        assertStatus(403, call("POST", "/api/transactions/abc/retry-settlement", token(realmRoles = listOf("filial_a", "debug"))))
        verifyNoInteractions(transactionRepository, openTransactionSettlementProcessor)

        // ADMIN passa pela seguranca e chega no controller (transacao inexistente -> 404 do proprio controller).
        assertStatus(404, call("POST", "/api/transactions/abc/retry-settlement", token(realmRoles = listOf("admin"))))
        verify(transactionRepository).findById("abc")
        verify(openTransactionSettlementProcessor, never()).retrySettlement(anyArg())

        // A regra e so para POST: GET na mesma rota passa pela seguranca (apenas autenticado) e cai no MVC,
        // que nao tem handler GET (o ApiExceptionHandler generico responde isso como 500).
        call("GET", "/api/transactions/abc/retry-settlement", token(realmRoles = listOf("filial_a"))).also {
            assertFalse(it.statusCode() in setOf(401, 403), "GET retry-settlement bloqueado pela seguranca: ${it.statusCode()}")
            assertTrue("not supported" in it.body(), it.body())
        }
    }

    @Test
    fun `tokens invalidos sao rejeitados`() {
        val agora = Instant.now()
        val outraChave = RSAKeyGenerator(2048).keyID(KEY.keyID).generate()
        val invalidos = mapOf(
            "expirado" to token(realmRoles = listOf("admin"), expiresAt = agora.minusSeconds(600), issuedAt = agora.minusSeconds(1200)),
            "issuer errado" to token(realmRoles = listOf("admin"), issuer = "https://outro.example/realms/rovema"),
            "sem issuer" to token(realmRoles = listOf("admin"), issuer = null),
            "assinatura de outra chave" to token(realmRoles = listOf("admin"), signingKey = outraChave),
            "sem sub" to token(realmRoles = listOf("admin"), subject = null),
            "sub em branco" to token(realmRoles = listOf("admin"), subject = " "),
            "nbf no futuro" to token(realmRoles = listOf("admin"), notBefore = agora.plusSeconds(600)),
            "alg none" to unsignedToken(),
            "malformado" to "abc.def.ghi",
            "lixo" to "nao-e-um-jwt",
        )
        invalidos.forEach { (caso, jwt) ->
            val response = call("GET", "/api/debug/artifacts", jwt)
            assertEquals(401, response.statusCode(), "token $caso: ${response.body()}")
        }
        assertStatus(401, call("GET", "/api/debug/artifacts", headers = mapOf("Authorization" to "Bearer ")))
        assertStatus(401, call("GET", "/api/debug/artifacts", headers = mapOf("Authorization" to "Basic YWRtaW46YWRtaW4=")))
    }

    @Test
    fun `variacoes de caminho nao contornam as regras`() {
        val semPapel = token(realmRoles = listOf("filial_a"))
        val debugPaths = listOf(
            "/api/debug/artifacts/",
            "//api/debug/artifacts",
            "/api//debug/artifacts",
            "/api/debug//artifacts",
            "/api/debug/./artifacts",
            "/api/x/../debug/artifacts",
            "/api/debug/files/../artifacts",
            "/api/%64ebug/artifacts",
            "/api/debug/%61rtifacts",
            "/api/debug%2Fartifacts",
            "/api/debug/artifacts%2F",
            "/api/debug/artifacts;x=1",
            "/api;x=1/debug/artifacts",
            "/API/DEBUG/ARTIFACTS",
            "/Api/debug/artifacts",
            "/api/debug/artifacts.json",
            "/api/debug/artifacts%20",
            "/api/debug/artifacts?x=/health",
            "/health/../api/debug/artifacts",
            "/health%2F..%2Fapi%2Fdebug%2Fartifacts",
        )
        for (path in debugPaths) {
            for ((quem, jwt) in listOf("anonimo" to null, "sem papel" to semPapel)) {
                val response = call("GET", path, jwt)
                println("PROBE GET $path [$quem] -> ${response.statusCode()}")
                // 500 = rota sem handler no MVC, convertida pelo ApiExceptionHandler generico (nao chegou no controller).
                assertTrue(response.statusCode() in setOf(400, 401, 403, 404, 500), "GET $path [$quem] -> ${response.statusCode()}")
                assertFalse("\"directory\"" in response.body(), "GET $path [$quem] chegou no controller de debug")
            }
        }

        val retryPaths = listOf(
            "/api/transactions/abc/retry-settlement/",
            "/api/transactions//abc/retry-settlement",
            "/api/transactions/abc//retry-settlement",
            "/api/transactions/abc/./retry-settlement",
            "/api/transactions/x/../abc/retry-settlement",
            "/api/transactions/abc/%72etry-settlement",
            "/api/transactions/abc/retry-settlement;x=1",
            "/api/transactions/abc;x=1/retry-settlement",
            "/api/transactions/a%2Fb/retry-settlement",
            "/API/transactions/abc/retry-settlement",
            "/api/transactions/abc/RETRY-SETTLEMENT",
            "/api/transactions/abc/retry-settlement.json",
        )
        for (path in retryPaths) {
            for ((quem, jwt) in listOf("anonimo" to null, "sem papel" to semPapel)) {
                val response = call("POST", path, jwt)
                println("PROBE POST $path [$quem] -> ${response.statusCode()}")
                assertTrue(response.statusCode() in setOf(400, 401, 403, 404, 405, 500), "POST $path [$quem] -> ${response.statusCode()}")
            }
        }
        verifyNoInteractions(openTransactionSettlementProcessor)
        verify(transactionRepository, never()).findById(anyArg())
    }

    @Test
    fun `cors aceita origens conhecidas e recusa as demais`() {
        val preflight = mapOf("Origin" to "http://localhost:4200", "Access-Control-Request-Method" to "GET", "Access-Control-Request-Headers" to "authorization")
        assertStatus(200, call("OPTIONS", "/api/debug/artifacts", headers = preflight)).also {
            assertEquals("http://localhost:4200", it.headers().firstValue("Access-Control-Allow-Origin").orElse(null))
            assertEquals("true", it.headers().firstValue("Access-Control-Allow-Credentials").orElse(null))
        }
        assertStatus(200, call("OPTIONS", "/api/transactions/abc/retry-settlement", headers = preflight + ("Access-Control-Request-Method" to "POST")))
        assertStatus(200, call("OPTIONS", "/usuario/empresas", headers = preflight + ("Origin" to "http://app.localhost:8080")))

        assertStatus(403, call("OPTIONS", "/api/debug/artifacts", headers = preflight + ("Origin" to "https://evil.example")))
            .also { assertFalse(it.headers().firstValue("Access-Control-Allow-Origin").isPresent) }

        assertStatus(200, call("GET", "/usuario/empresas", token(realmRoles = listOf("filial_a")), headers = mapOf("Origin" to "http://localhost:4200"))).also {
            assertEquals("http://localhost:4200", it.headers().firstValue("Access-Control-Allow-Origin").orElse(null))
        }
        assertStatus(403, call("GET", "/usuario/empresas", token(realmRoles = listOf("filial_a")), headers = mapOf("Origin" to "https://evil.example")))
    }

    private fun call(
        method: String,
        path: String,
        jwt: String? = null,
        body: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): HttpResponse<String> {
        val port = environment.getRequiredProperty("local.server.port")
        val builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path"))
            .timeout(Duration.ofSeconds(10))
            .method(
                method,
                body?.let { HttpRequest.BodyPublishers.ofString(it) } ?: HttpRequest.BodyPublishers.noBody(),
            )
        if (body != null) builder.header("Content-Type", "application/json")
        jwt?.let { builder.header("Authorization", "Bearer $it") }
        headers.forEach { (name, value) -> builder.header(name, value) }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun assertStatus(expected: Int, response: HttpResponse<String>): HttpResponse<String> {
        assertEquals(
            expected,
            response.statusCode(),
            "${response.request().method()} ${response.request().uri().rawPath}: ${response.body()}",
        )
        return response
    }

    companion object {
        private val KEY: RSAKey = RSAKeyGenerator(2048).keyID("chave-teste").generate()

        private val jwks: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/certs") { exchange ->
                val payload = JWKSet(KEY.toPublicJWK()).toString().toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, payload.size.toLong())
                exchange.responseBody.use { it.write(payload) }
            }
            start()
        }

        @JvmStatic
        @DynamicPropertySource
        fun jwkSetUri(registry: DynamicPropertyRegistry) {
            registry.add("keycloak.jwk-set-uri") { "http://127.0.0.1:${jwks.address.port}/certs" }
        }

        @JvmStatic
        @AfterAll
        fun stopJwks() {
            jwks.stop(0)
        }

        internal fun token(
            realmRoles: List<String>? = null,
            clientRoles: Map<String, List<String>>? = null,
            subject: String? = "usuario-teste",
            issuer: String? = ISSUER,
            issuedAt: Instant = Instant.now().minusSeconds(5),
            expiresAt: Instant = Instant.now().plusSeconds(300),
            notBefore: Instant? = null,
            signingKey: RSAKey = KEY,
        ): String {
            val claims = JWTClaimsSet.Builder()
                .subject(subject)
                .issuer(issuer)
                .issueTime(Date.from(issuedAt))
                .expirationTime(Date.from(expiresAt))
                .claim("preferred_username", "operador")
            notBefore?.let { claims.notBeforeTime(Date.from(it)) }
            realmRoles?.let { claims.claim("realm_access", mapOf("roles" to it)) }
            clientRoles?.let { roles -> claims.claim("resource_access", roles.mapValues { mapOf("roles" to it.value) }) }
            val header = JWSHeader.Builder(JWSAlgorithm.RS256).keyID(signingKey.keyID).type(JOSEObjectType.JWT).build()
            return SignedJWT(header, claims.build()).apply { sign(RSASSASigner(signingKey)) }.serialize()
        }

        private fun unsignedToken(): String {
            val encoder = java.util.Base64.getUrlEncoder().withoutPadding()
            val header = encoder.encodeToString("""{"alg":"none","typ":"JWT"}""".toByteArray())
            val now = Instant.now().epochSecond
            val payload = encoder.encodeToString(
                """{"sub":"usuario-teste","iss":"$ISSUER","iat":$now,"exp":${now + 300},"realm_access":{"roles":["admin"]}}""".toByteArray(),
            )
            return "$header.$payload."
        }
    }
}
