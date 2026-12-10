package br.andrew.dealerlenium.infrastructure

import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.ConstraintViolationException
import br.andrew.dealerlenium.service.DealerEtapaException
import br.andrew.dealerlenium.service.PixProviderRateLimitException
import org.openqa.selenium.WebDriverException
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.method.annotation.HandlerMethodValidationException
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import org.springframework.web.server.ResponseStatusException
import org.slf4j.LoggerFactory
import java.time.OffsetDateTime

@RestControllerAdvice
class ApiExceptionHandler {
    private val logger = LoggerFactory.getLogger(ApiExceptionHandler::class.java)

    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun handleUnreadableBody(
        ex: HttpMessageNotReadableException,
        request: HttpServletRequest,
    ): ResponseEntity<ApiErrorResponse> = build(
        HttpStatus.BAD_REQUEST, "Corpo da requisicao invalido. Confira o JSON e os campos obrigatorios.", request.requestURI, ex,
    )

    @ExceptionHandler(ConstraintViolationException::class)
    fun handleConstraintViolation(
        ex: ConstraintViolationException,
        request: HttpServletRequest,
    ): ResponseEntity<ApiErrorResponse> {
        return build(HttpStatus.BAD_REQUEST, ex.message ?: "Parametro invalido.", request.requestURI, ex)
    }

    @ExceptionHandler(MethodArgumentNotValidException::class)
    fun handleMethodArgumentNotValid(
        ex: MethodArgumentNotValidException,
        request: HttpServletRequest,
    ): ResponseEntity<ApiErrorResponse> {
        val firstMessage = ex.bindingResult.fieldErrors.firstOrNull()?.defaultMessage
            ?: ex.bindingResult.globalErrors.firstOrNull()?.defaultMessage
        return build(HttpStatus.BAD_REQUEST, firstMessage ?: "Requisicao invalida.", request.requestURI, ex)
    }

    @ExceptionHandler(HandlerMethodValidationException::class)
    fun handleHandlerMethodValidation(
        ex: HandlerMethodValidationException,
        request: HttpServletRequest,
    ): ResponseEntity<ApiErrorResponse> {
        val firstMessage = ex.parameterValidationResults
            .flatMap { it.resolvableErrors }
            .firstOrNull()
            ?.defaultMessage
        return build(HttpStatus.BAD_REQUEST, firstMessage ?: ex.message ?: "Requisicao invalida.", request.requestURI, ex)
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException::class)
    fun handleTypeMismatch(
        ex: MethodArgumentTypeMismatchException,
        request: HttpServletRequest,
    ): ResponseEntity<ApiErrorResponse> {
        val message = "Parametro '${ex.name}' invalido."
        return build(HttpStatus.BAD_REQUEST, message, request.requestURI, ex)
    }

    @ExceptionHandler(IllegalArgumentException::class)
    fun handleIllegalArgument(
        ex: IllegalArgumentException,
        request: HttpServletRequest,
    ): ResponseEntity<ApiErrorResponse> {
        return build(HttpStatus.BAD_REQUEST, ex.message ?: "Argumento invalido.", request.requestURI, ex)
    }

    @ExceptionHandler(PixProviderRateLimitException::class)
    fun handleProviderRateLimit(
        ex: PixProviderRateLimitException,
        request: HttpServletRequest,
    ): ResponseEntity<ApiErrorResponse> {
        val headers = HttpHeaders()
        ex.retryAfter?.let { headers.set(HttpHeaders.RETRY_AFTER, it.seconds.coerceAtLeast(1).toString()) }
        return build(
            HttpStatus.TOO_MANY_REQUESTS,
            "Estamos consultando o banco no momento. Aguarde alguns instantes e tente novamente.",
            request.requestURI,
            ex,
            headers,
        )
    }

    @ExceptionHandler(ResponseStatusException::class)
    fun handleResponseStatus(
        ex: ResponseStatusException,
        request: HttpServletRequest,
    ): ResponseEntity<ApiErrorResponse> {
        val message = ex.reason ?: ex.message ?: "Erro na requisicao."
        return build(HttpStatus.valueOf(ex.statusCode.value()), message, request.requestURI, ex)
    }

    @ExceptionHandler(Exception::class)
    fun handleGeneric(
        ex: Exception,
        request: HttpServletRequest,
    ): ResponseEntity<ApiErrorResponse> {
        val dealerAccessMessage = resolveDealerAccessMessage(ex)
        return build(
            HttpStatus.INTERNAL_SERVER_ERROR,
            dealerAccessMessage ?: ex.message ?: "Erro interno.",
            request.requestURI,
            ex,
        )
    }

    private fun resolveDealerAccessMessage(ex: Throwable): String? {
        val currentChain = generateSequence(ex) { it.cause }
        val etapa = currentChain.filterIsInstance<DealerEtapaException>().firstOrNull()?.etapa

        return if (etapa != null) {
            "Falha ao obter acesso ao dealernet (etapa: $etapa)"
        } else if (currentChain.any { cause ->
            cause is WebDriverException || cause.javaClass.name.startsWith("com.codeborne.selenide")
        }) {
            "Falha ao obter acesso ao dealernet"
        } else {
            null
        }
    }

    private fun build(
        status: HttpStatus,
        message: String,
        path: String,
        ex: Exception,
        headers: HttpHeaders = HttpHeaders(),
    ): ResponseEntity<ApiErrorResponse> {
        if (status.is5xxServerError) {
            logger.error("API error {} on {}: {}", status.value(), path, message, ex)
        } else {
            logger.warn("API error {} on {}: {}", status.value(), path, message, ex)
        }
        return ResponseEntity.status(status).headers(headers).body(
            ApiErrorResponse(
                status = status.value(),
                error = status.reasonPhrase,
                message = message,
                path = path,
                timestamp = OffsetDateTime.now().toString(),
            ),
        )
    }
}

data class ApiErrorResponse(
    val status: Int,
    val error: String,
    val message: String,
    val path: String,
    val timestamp: String,
)
