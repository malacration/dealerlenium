package br.andrew.dealerlenium.infrastructure.json

import tools.jackson.databind.JsonNode

/*
 * Leitura de JsonNode com a semantica do Jackson 2. No Jackson 3, asString()/asText() lanca excecao
 * em objetos e arrays e devolve "" para null; intValue() lanca excecao em numeros com parte
 * fracionaria ou fora da faixa de int. Os payloads do Dealer e do UzziPix nao tem schema garantido,
 * entao estas funcoes preservam o comportamento anterior (valores inesperados viram "" / truncam).
 */

/** Jackson 2 `asText()`: objeto/array/ausente -> "", null -> "null", demais -> texto do valor. */
fun JsonNode.asTextJackson2(): String = when {
    isContainer || isMissingNode -> ""
    isNull -> "null"
    else -> asString()
}

/** Jackson 2 `intValue()`: numeros sao convertidos com truncamento; nao numericos -> 0. */
fun JsonNode.intValueJackson2(): Int = if (isNumber) numberValue().toInt() else 0
