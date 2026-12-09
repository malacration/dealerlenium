package br.andrew.dealerlenium.infrastructure.json

import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.Ordered
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.MapperFeature
import tools.jackson.databind.cfg.DateTimeFeature
import tools.jackson.databind.json.JsonMapper

/**
 * Spring Boot 4 usa Jackson 3, cujos defaults mudam o JSON (ordem alfabetica das propriedades,
 * falha em tokens excedentes, null em primitivos etc.). Para manter o contrato com o front e com o
 * UzziPix identico ao do Boot 3, o mapper do Boot parte dos defaults do Jackson 2.
 *
 * Equivale a `spring.jackson.use-jackson2-defaults=true`, mas fica no codigo porque a configuracao
 * da aplicacao e externa ao repositorio. Precisa rodar antes do customizer padrao do Boot (ordem 0),
 * que em seguida aplica os ajustes de sempre (datas ISO, ignora propriedades desconhecidas) e as
 * propriedades `spring.jackson.*`.
 */
@Configuration(proxyBeanMethods = false)
class JacksonConfig {
    @Bean
    fun jackson2DefaultsCustomizer(): JsonMapperBuilderCustomizer = Jackson2DefaultsCustomizer()

    internal class Jackson2DefaultsCustomizer : JsonMapperBuilderCustomizer, Ordered {
        override fun customize(builder: JsonMapper.Builder) {
            builder.configureForJackson2()
                // Mesmos ajustes que o Boot 4 aplica junto com use-jackson2-defaults (e que o Boot 3
                // aplicava sempre).
                .disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS, DateTimeFeature.WRITE_DURATIONS_AS_TIMESTAMPS)
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .disable(MapperFeature.DEFAULT_VIEW_INCLUSION)
                // No Boot 3 o ParameterNamesModule estava registrado: classes Kotlin sem anotacoes
                // (corpos de requisicao, resposta do UzziPix) eram criadas pelo construtor.
                .enable(MapperFeature.DETECT_PARAMETER_NAMES)
        }

        override fun getOrder(): Int = Ordered.HIGHEST_PRECEDENCE
    }
}
