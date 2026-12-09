# Dealerlenium

Build e execução usam Java 25 LTS, Kotlin 2.4.21 e Gradle 9.8.2 pelo wrapper. Selenide 7.19.1 e Selenium 4.51.0 estão alinhados, inclusive o módulo DevTools.

```sh
./gradlew bootJar --no-daemon
docker build .
```

Spring Boot 4.2 (Spring Framework 7.1, Spring Security 7.2, Jackson 3). O JSON da API e das integrações segue o contrato do Jackson 2: o mapper do Boot parte de `configureForJackson2()` (`infrastructure/json/JacksonConfig.kt`) e as leituras de `JsonNode` usam os helpers de `JsonNodeJackson2.kt`; `JacksonCompatTest` trava esse contrato.

No Boot 4 a conexão do MongoDB passou de `spring.data.mongodb.*` para `spring.mongodb.*` (ex.: `spring.mongodb.uri`). Enquanto os `application-*.yml` externos usarem a chave antiga, o `spring-boot-properties-migrator` a remapeia e registra um WARN; renomeie as chaves e depois remova essa dependência. `spring.http.client.*` também foi renomeado para `spring.http.clients.*` (a chave antiga ainda funciona, com aviso de depreciação).

Na atualização para Java 25, 104 testes passaram usando um init script externo para excluir as tags `dealer-pessoa-lookup` e `dealer-adiantamento-pipeline`. Esses cenários acessam o Dealer real e não foram executados. O comando `./gradlew test` inclui os testes de integração existentes; o ambiente e as credenciais determinam quais podem executar. O estágio Docker `builder` também foi compilado.

Para repetir apenas a validação local, crie um init script Groovy fora do repositório:

```groovy
// /tmp/dealer-tests-locais.gradle
allprojects {
    tasks.withType(Test).configureEach {
        useJUnitPlatform {
            excludeTags 'dealer-pessoa-lookup', 'dealer-adiantamento-pipeline'
        }
    }
}
```

Execute `./gradlew -I /tmp/dealer-tests-locais.gradle test bootJar --no-daemon --max-workers=1` com Java 25.
