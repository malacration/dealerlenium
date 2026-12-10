import org.jetbrains.kotlin.gradle.plugin.getKotlinPluginVersion

// Build-time only: the dependency-check plugin classpath pulls vulnerable releases of these
// libraries (GitHub advisories, HIGH/MEDIUM). Raise them to the patched versions; nothing here goes
// into the application jar.
buildscript {
    dependencies {
        classpath(platform("com.fasterxml.jackson:jackson-bom:2.22.4"))
        constraints {
            classpath("com.google.guava:guava:33.8.0-jre")
            classpath("org.jsoup:jsoup:1.24.1")
            classpath("org.json:json:20260814")
        }
    }
}

plugins {
    kotlin("jvm") version "2.4.21"
    kotlin("plugin.spring") version "2.4.21"
    id("org.springframework.boot") version "4.2.0"
    id("io.spring.dependency-management") version "1.1.7"
    id("org.owasp.dependencycheck") version "13.0.0"
}

group = "br.andrew"
version = findProperty("projectVersion")?.toString() ?: "1.0-SNAPSHOT"

repositories {
    mavenCentral()
}

sourceSets {
    named("test") {
        resources.srcDir("environments")
    }
}

dependencies {
    implementation("org.springframework.boot:spring-boot-starter")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    // Boot 4: a auto-config do RestClient.Builder saiu do starter web para um modulo proprio.
    implementation("org.springframework.boot:spring-boot-starter-restclient")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server")
    implementation("org.springframework.boot:spring-boot-starter-data-mongodb")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    // Boot 4 deixou de ler spring.data.mongodb.uri (agora spring.mongodb.uri) e a configuracao de
    // producao e externa ao repositorio. O migrator remapeia as chaves antigas em runtime e loga um WARN
    // com o que renomear; remover depois que application-*.yml de hmg/prd estiverem migrados.
    runtimeOnly("org.springframework.boot:spring-boot-properties-migrator")
    implementation("com.codeborne:selenide:7.19.1")
    implementation("net.sourceforge.tess4j:tess4j:5.20.0")
    testRuntimeOnly("org.seleniumhq.selenium:selenium-devtools-v155:4.51.0") {
        isTransitive = false
    }
    testImplementation(kotlin("test"))
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// The Kotlin plugin creates kotlinAbiValidationCompatClasspath (ABI validation, unused here) with
// kotlin-build-tools-impl "strictly 2.4.0", affected by CVE-2026-53914 (fixed in 2.4.20). It is not
// packaged, but dependency-check scans it; align it with the project's Kotlin plugin version.
configurations.matching { it.name == "kotlinAbiValidationCompatClasspath" }.configureEach {
    resolutionStrategy.dependencySubstitution {
        listOf("kotlin-build-tools-impl", "kotlin-build-tools-cri-impl", "kotlin-compiler-runner").forEach {
            substitute(module("org.jetbrains.kotlin:$it"))
                .using(module("org.jetbrains.kotlin:$it:${getKotlinPluginVersion()}"))
                .because("CVE-2026-53914: build tools < 2.4.20")
        }
    }
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()

    val dealerTestContext = providers.gradleProperty("dealerTestContext")
        .orElse(providers.systemProperty("dealer.test.context"))
        .orElse(providers.systemProperty("DEALER_TEST_CONTEXT"))
        .orElse(providers.environmentVariable("DEALER_TEST_CONTEXT"))
        .getOrElse("hmg")

    systemProperty("DEALER_TEST_CONTEXT", dealerTestContext)
}

// Sonda manual do Dealer real (grava HTML em build/probe): fora do `test` padrao, salvo com
// -PdealerProbe (ou DEALER_PROBE=true). Tambem roda isolada em `dealerProbeTest`.
val dealerProbe = providers.gradleProperty("dealerProbe")
    .orElse(providers.environmentVariable("DEALER_PROBE"))
    .map { it.isBlank() || it.toBoolean() }
    .getOrElse(false)

tasks.named<Test>("test") {
    useJUnitPlatform {
        if (!dealerProbe) excludeTags("dealer-probe")
        // Integracao com o Dealer real (perfil dealer-e2e-pipeline, yml fora do git): so nas tasks proprias.
        excludeTags("dealer-pessoa-lookup", "dealer-adiantamento-pipeline")
    }
}

tasks.register<Test>("dealerProbeTest") {
    description = "Executa a sonda manual (dealer-probe) contra o Dealer real."
    group = "verification"
    // Test task extra nao herda as classes/classpath do source set de teste.
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform {
        includeTags("dealer-probe")
    }
    shouldRunAfter(tasks.test)
}

tasks.register<Test>("dealerAdiantamentoPipelineTest") {
    description = "Executa o teste de pipeline da baixa de adiantamento usando o Dealer real."
    group = "verification"
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform {
        includeTags("dealer-adiantamento-pipeline")
    }
    shouldRunAfter(tasks.test)
}

tasks.register<Test>("dealerPessoaLookupIntegrationTest") {
    description = "Executa o teste de integracao de busca de pessoa no Dealer real."
    group = "verification"
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform {
        includeTags("dealer-pessoa-lookup")
    }
    shouldRunAfter(tasks.test)
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile> {
    compilerOptions {
        freeCompilerArgs.add("-Xjsr305=strict")
    }
}
kotlin {
    jvmToolchain(25)
}

// Gate de dependencias vulneraveis (OWASP dependency-check), igual ao sap-rovema: falha com CVSS >= 7.
// NVD_API_KEY e opcional (sem ela o download do NVD e bem mais lento).
dependencyCheck {
    failBuildOnCVSS = 7.0f
    failOnError = true
    skipTestGroups = false
    formats = listOf("HTML", "JSON")
    System.getenv("NVD_API_KEY")?.takeIf { it.isNotBlank() }?.let { nvd.apiKey = it }
    // CI runs dependencyCheckUpdate as its own step and analyzes with -PnvdAutoUpdate=false,
    // so a partial NVD download is never cached and the gate result is independent of the update.
    autoUpdate = (findProperty("nvdAutoUpdate") as String?)?.toBoolean() ?: true
}
