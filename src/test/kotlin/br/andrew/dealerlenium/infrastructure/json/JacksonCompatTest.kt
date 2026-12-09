package br.andrew.dealerlenium.infrastructure.json

import br.andrew.dealerlenium.controller.PixClienteAdvanceRequest
import br.andrew.dealerlenium.infrastructure.configurations.EmpresaConfig
import br.andrew.dealerlenium.infrastructure.configurations.EmpresaProperties
import br.andrew.dealerlenium.infrastructure.configurations.UzziPixProperties
import br.andrew.dealerlenium.model.Cliente
import br.andrew.dealerlenium.model.TransactionStatus
import br.andrew.dealerlenium.service.DataRetonroPixQrCode
import br.andrew.dealerlenium.service.PixStatusCache
import br.andrew.dealerlenium.service.UzziPixService
import br.andrew.dealerlenium.service.UzziPixTransactionStatus
import br.andrew.dealerlenium.service.contaReceber
import br.andrew.dealerlenium.service.empresaReceber
import org.junit.jupiter.api.Test
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Trava o contrato JSON herdado do Boot 3 / Jackson 2 depois da migracao para Jackson 3
 * (ver [JacksonConfig] e JsonNodeJackson2.kt). Os valores esperados foram conferidos contra a saida
 * do Boot 3.5.
 */
class JacksonCompatTest {

    private val mapper: JsonMapper = run {
        var built: JsonMapper? = null
        ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration::class.java))
            .withUserConfiguration(JacksonConfig::class.java)
            .run { built = it.getBean(JsonMapper::class.java) }
        built!!
    }

    @Test
    fun `serializa datas como ISO e mantem a ordem de declaracao`() {
        assertEquals(
            """{"tituloId":"123","empresaId":"FILIAL_A","empresaNome":"Filial exemplo","documento":"456",""" +
                """"parcela":"2","clienteId":"789","clienteNome":"Cliente exemplo","clienteDocumento":null,""" +
                """"emissao":"2026-10-01","vencimento":"2026-10-20","valorOriginal":100.00,"saldoAberto":50.00,""" +
                """"situacao":"PARCIAL","podeGerarPix":true}""",
            mapper.writeValueAsString(contaReceber()),
        )
        assertEquals(
            """{"txId":"t","originalAmount":null,"paid":null,"paymentDate":"2026-10-20T10:11:12-04:00",""" +
                """"paymentType":null,"receivedAmount":null,"status":null,"consultadoEm":"2026-10-20T13:14:15.123456Z",""" +
                """"desatualizado":false}""",
            mapper.writeValueAsString(
                UzziPixTransactionStatus(
                    txId = "t",
                    paymentDate = OffsetDateTime.of(2026, 10, 20, 10, 11, 12, 0, ZoneOffset.ofHours(-4)),
                    consultadoEm = Instant.parse("2026-10-20T13:14:15.123456Z"),
                ),
            ),
        )
        assertEquals("\"Erro na baixa\"", mapper.writeValueAsString(TransactionStatus.ERRO_BAIXA))
        assertEquals("""{"b":1,"a":"2026-01-02"}""", mapper.writeValueAsString(linkedMapOf("b" to 1, "a" to LocalDate.of(2026, 1, 2))))
    }

    @Test
    fun `mantem o nome de propriedade gerado pelo Jackson 2`() {
        val json = mapper.readTree(mapper.writeValueAsString(registroContasReceber()))
        assertEquals("pendente", json.get("aaprovar").asString())
        assertNull(json.get("AAprovar"))
    }

    @Test
    fun `desserializa classes Kotlin pelo construtor e tolera campos extras e tokens excedentes`() {
        assertEquals(
            PixClienteAdvanceRequest("1", "F", BigDecimal("10.5"), departamentoCod = 3),
            mapper.readValue("""{"idCliente":1,"branchId":"F","valor":10.5,"departamentoCod":"3","extra":true} {}""", PixClienteAdvanceRequest::class.java),
        )
        assertEquals(
            Cliente(0, null, null, null, null, null, false),
            mapper.readValue("""{"codigo":null,"ativo":null}""", Cliente::class.java),
        )
        assertEquals(TransactionStatus.ERRO_BAIXA, mapper.readValue("\"erro_baixa\"", TransactionStatus::class.java))

        val pix = mapper.readValue(
            """{"data":{"textContent":"t","link":"l","reference":"r","createdAt":"2026-10-20T10:11:12-04:00","x":1},"y":2}""",
            DataRetonroPixQrCode::class.java,
        )
        assertEquals(OffsetDateTime.parse("2026-10-20T14:11:12Z"), pix.data.generatedAt)
    }

    @Test
    fun `helpers de JsonNode seguem a semantica do Jackson 2`() {
        val node = mapper.readTree("""{"o":{"a":1},"arr":[1],"n":null,"i":5,"d":1.7,"big":12345678901,"s":" x ","b":true}""")
        assertEquals("", node.path("o").asTextJackson2())
        assertEquals("", node.path("arr").asTextJackson2())
        assertEquals("null", node.path("n").asTextJackson2())
        assertEquals("", node.path("ausente").asTextJackson2())
        assertEquals("5", node.path("i").asTextJackson2())
        assertEquals(" x ", node.path("s").asTextJackson2())
        assertEquals("true", node.path("b").asTextJackson2())

        assertEquals(5, node.path("i").intValueJackson2())
        assertEquals(1, node.path("d").intValueJackson2())
        assertEquals(12345678901L.toInt(), node.path("big").intValueJackson2())
        assertEquals(0, node.path("s").intValueJackson2())
        assertEquals(0, node.path("o").intValueJackson2())
    }

    @Test
    fun `status do UzziPix tolera campos com tipos inesperados`() {
        val builder = RestClient.builder()
        val server = MockRestServiceServer.bindTo(builder).build()
        val properties = UzziPixProperties(baseUrl = "http://uzzipix.test/")
        val clock = Clock.fixed(Instant.parse("2026-10-20T12:00:00Z"), ZoneOffset.UTC)
        val service = UzziPixService(
            properties,
            EmpresaProperties(mapOf("FILIAL_A" to empresaReceber(1))),
            PixStatusCache(properties, clock),
            clock,
            builder,
        )

        server.expect(requestTo("http://uzzipix.test/cnpj/00000000000191/transaction/r1"))
            .andRespond(withSuccess("""{"data":"x","txId":{"a":1},"paid":[1],"status":["a"],"amount":{"v":1}}""", MediaType.APPLICATION_JSON))
        server.expect(requestTo("http://uzzipix.test/cnpj/00000000000191/transaction/r2"))
            .andRespond(withSuccess("""{"data":{"txid":123,"isPaid":0.5,"amountPaid":"10,50","situacao":"recebido","paidAt":"2026-10-20T14:11:12Z"}}""", MediaType.APPLICATION_JSON))

        val vazio = service.verifica("FILIAL_A", "r1")
        assertEquals(UzziPixTransactionStatus(consultadoEm = clock.instant()), vazio)

        val pago = service.verifica("FILIAL_A", "r2")
        assertEquals("123", pago.txId)
        assertEquals(false, pago.paid) // 0.5 trunca para 0, como no Jackson 2
        assertEquals(BigDecimal("10.50"), pago.receivedAmount)
        assertEquals("recebido", pago.status)
        assertEquals(OffsetDateTime.parse("2026-10-20T14:11:12Z"), pago.paymentDate)
        server.verify()
    }

    private fun registroContasReceber(): Any {
        val ctor = br.andrew.dealerlenium.pages.ContasReceberRegistro::class.constructors.single()
        val args = ctor.parameters.associateWith { parameter ->
            when {
                parameter.name == "aAprovar" -> "pendente"
                parameter.type.classifier == Boolean::class -> false
                else -> null
            }
        }
        return ctor.callBy(args)
    }
}
