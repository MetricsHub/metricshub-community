package org.metricshub.web.controller;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Agent
 * ჻჻჻჻჻჻
 * Copyright 2023 - 2025 MetricsHub
 * ჻჻჻჻჻჻
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 * ╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱
 */

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.web.dto.ErrorResponse;
import org.metricshub.web.exception.ConfigFilesException;
import org.metricshub.web.exception.LogFilesException;
import org.metricshub.web.exception.OtelCollectorException;
import org.metricshub.web.exception.TextPlainException;
import org.metricshub.web.exception.UnauthorizedException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.BindException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.server.ResponseStatusException;

/**
 * Global exception handler for REST controllers.
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
@ControllerAdvice
@Slf4j
public class RestExceptionHandler {

	/**
	 * What is wrong with a request body that cannot be read.
	 */
	static final String UNREADABLE_BODY_MESSAGE = "The request cannot be read: a value has the wrong type or is out of range.";

	/**
	 * Handle UnauthorizedException exceptions.
	 *
	 * @param <T>       the type of the exception
	 * @param exception the exception to handle
	 * @return a ResponseEntity containing the error response
	 */
	@ExceptionHandler({ UnauthorizedException.class })
	protected <T extends UnauthorizedException> ResponseEntity<Object> handleUnauthorizedException(final T exception) {
		return new ResponseEntity<>(
			ErrorResponse.builder().httpStatus(HttpStatus.UNAUTHORIZED).message(exception.getMessage()).build(),
			HttpStatus.UNAUTHORIZED
		);
	}

	/**
	 * Handle AccessDeniedException exceptions.
	 *
	 * @param <T>       the type of the exception
	 * @param exception the exception to handle
	 * @return a ResponseEntity containing the error response
	 */
	@ExceptionHandler({ AccessDeniedException.class })
	protected <T extends RuntimeException> ResponseEntity<Object> handleAccessDeniedException(final T exception) {
		return new ResponseEntity<>(
			ErrorResponse.builder().httpStatus(HttpStatus.FORBIDDEN).message(exception.getMessage()).build(),
			HttpStatus.FORBIDDEN
		);
	}

	/**
	 * Handle ConfigFilesException exceptions.
	 *
	 * @param ex the exception to handle
	 * @return a ResponseEntity containing the error response
	 */
	@ExceptionHandler(ConfigFilesException.class)
	protected ResponseEntity<Object> handleConfigFilesException(final ConfigFilesException ex) {
		HttpStatus status;
		switch (ex.getCode()) {
			case CONFIG_DIR_UNAVAILABLE:
				status = HttpStatus.SERVICE_UNAVAILABLE;
				break;
			case FILE_NOT_FOUND:
				status = HttpStatus.NOT_FOUND;
				break;
			case INVALID_FILE_NAME, INVALID_EXTENSION, INVALID_PATH, VALIDATION_FAILED:
				status = HttpStatus.BAD_REQUEST;
				break;
			case TARGET_EXISTS:
				status = HttpStatus.CONFLICT;
				break;
			case IO_FAILURE:
			default:
				status = HttpStatus.INTERNAL_SERVER_ERROR;
				break;
		}

		final String message = (ex.getMessage() != null && !ex.getMessage().isEmpty())
			? ex.getMessage()
			: ex.getCode().name();

		return new ResponseEntity<>(ErrorResponse.builder().httpStatus(status).message(message).build(), status);
	}

	/**
	 * Handle LogFilesException exceptions.
	 *
	 * @param ex the exception to handle
	 * @return a ResponseEntity containing the error response
	 */
	@ExceptionHandler(LogFilesException.class)
	protected ResponseEntity<Object> handleLogFilesException(final LogFilesException ex) {
		HttpStatus status;
		switch (ex.getCode()) {
			case LOGS_DIR_UNAVAILABLE:
				status = HttpStatus.SERVICE_UNAVAILABLE;
				break;
			case FILE_NOT_FOUND:
				status = HttpStatus.NOT_FOUND;
				break;
			case INVALID_FILE_NAME, INVALID_PATH:
				status = HttpStatus.BAD_REQUEST;
				break;
			case IO_FAILURE:
			default:
				status = HttpStatus.INTERNAL_SERVER_ERROR;
				break;
		}

		final String message = (ex.getMessage() != null && !ex.getMessage().isEmpty())
			? ex.getMessage()
			: ex.getCode().name();

		return new ResponseEntity<>(ErrorResponse.builder().httpStatus(status).message(message).build(), status);
	}

	/**
	 * Handle OtelCollectorException exceptions.
	 *
	 * @param ex the exception to handle
	 * @return a ResponseEntity containing the error response
	 */
	@ExceptionHandler(OtelCollectorException.class)
	protected ResponseEntity<Object> handleOtelCollectorException(final OtelCollectorException ex) {
		HttpStatus status;
		switch (ex.getCode()) {
			case CONTEXT_UNAVAILABLE:
			case OUTPUT_DIR_NOT_CONFIGURED:
				status = HttpStatus.SERVICE_UNAVAILABLE;
				break;
			case LOG_FILE_NOT_FOUND:
				status = HttpStatus.NOT_FOUND;
				break;
			case RESTART_FAILED:
			case IO_FAILURE:
			default:
				status = HttpStatus.INTERNAL_SERVER_ERROR;
				break;
		}

		final String message = (ex.getMessage() != null && !ex.getMessage().isEmpty())
			? ex.getMessage()
			: ex.getCode().name();

		return new ResponseEntity<>(ErrorResponse.builder().httpStatus(status).message(message).build(), status);
	}

	/**
	 * Handle BindException exceptions.
	 *
	 * @param ex the exception to handle
	 * @return a ResponseEntity containing the validation errors
	 */
	@ExceptionHandler(BindException.class)
	public ResponseEntity<Map<String, String>> handleValidationExceptions(final BindException ex) {
		return ResponseEntity.badRequest().body(fieldErrorsToMap(ex));
	}

	/**
	 * Handle {@link MethodArgumentNotValidException} (e.g. {@code @Valid} on {@code @RequestBody}).
	 *
	 * @param ex the exception to handle
	 * @return a ResponseEntity containing the validation errors
	 */
	@ExceptionHandler(MethodArgumentNotValidException.class)
	public ResponseEntity<Map<String, String>> handleMethodArgumentNotValid(final MethodArgumentNotValidException ex) {
		return ResponseEntity.badRequest().body(fieldErrorsToMap(ex));
	}

	/**
	 * Handle {@link TextPlainException} exceptions.
	 * <p>
	 * Returns the error message as {@code text/plain} so that endpoints
	 * producing plain text get a consistent content type even on errors.
	 *
	 * @param ex the exception to handle
	 * @return a ResponseEntity containing the plain-text error message
	 */
	@ExceptionHandler(TextPlainException.class)
	public ResponseEntity<String> handleTextPlainException(final TextPlainException ex) {
		return ResponseEntity.status(ex.getStatus()).contentType(MediaType.TEXT_PLAIN).body(ex.getMessage());
	}

	/**
	 * Handle {@link ResponseStatusException} exceptions.
	 * <p>
	 * A refused request (4xx) is answered with the reason, for the user to correct it. The reason of a server error
	 * (5xx) is only logged.
	 *
	 * @param ex the exception to handle
	 * @return a ResponseEntity containing the error response
	 */
	@ExceptionHandler(ResponseStatusException.class)
	public ResponseEntity<Object> handleResponseStatusException(final ResponseStatusException ex) {
		final HttpStatus status = HttpStatus.valueOf(ex.getStatusCode().value());
		String message = ex.getReason();
		if (status.is5xxServerError()) {
			log.error("Server error while handling the request", ex);
			message = status.getReasonPhrase();
		}
		return new ResponseEntity<>(ErrorResponse.builder().httpStatus(status).message(message).build(), status);
	}

	/**
	 * Handle {@link HttpMessageNotReadableException}: a request body that is not valid JSON, or with a value that its
	 * field does not accept.
	 *
	 * @param ex the exception to handle, whose message is not answered as the body may hold credentials
	 * @return a ResponseEntity containing the error response
	 */
	@ExceptionHandler(HttpMessageNotReadableException.class)
	public ResponseEntity<Object> handleUnreadableBody(final HttpMessageNotReadableException ex) {
		return ResponseEntity.badRequest()
			.body(ErrorResponse.builder().httpStatus(HttpStatus.BAD_REQUEST).message(UNREADABLE_BODY_MESSAGE).build());
	}

	/**
	 * Handle I/O errors raised while writing the response. Once the response is committed (typically an SSE stream
	 * whose client aborted the connection), nothing can be sent back and Tomcat would otherwise log the exception as a
	 * SEVERE error with a full stack trace for every abrupt client disconnect: log it at debug level instead. An I/O
	 * error before the response is committed is a genuine server error.
	 *
	 * @param ex       the I/O exception
	 * @param response the HTTP response
	 * @return {@code null} when the response is already committed, an error response otherwise
	 */
	@ExceptionHandler(IOException.class)
	public ResponseEntity<Object> handleIoException(final IOException ex, final HttpServletResponse response) {
		if (response.isCommitted()) {
			log.debug("Client connection aborted after the response was committed: {}", ex.getMessage());
			return null;
		}
		log.error("I/O error while handling the request", ex);
		return new ResponseEntity<>(
			ErrorResponse.builder().httpStatus(HttpStatus.INTERNAL_SERVER_ERROR).message(ex.getMessage()).build(),
			HttpStatus.INTERNAL_SERVER_ERROR
		);
	}

	private static Map<String, String> fieldErrorsToMap(
		final org.springframework.validation.BindingResult bindingResult
	) {
		return bindingResult.getFieldErrors()
			.stream()
			.map(
				error -> Map.entry(
					error.getField(),
					error.getDefaultMessage() != null ? error.getDefaultMessage() : "Invalid value"
				)
			)
			.collect(HashMap::new, (m, e) -> m.put(e.getKey(), e.getValue()), HashMap::putAll);
	}

	private static Map<String, String> fieldErrorsToMap(final BindException ex) {
		return fieldErrorsToMap(ex.getBindingResult());
	}

	private static Map<String, String> fieldErrorsToMap(final MethodArgumentNotValidException ex) {
		return fieldErrorsToMap(ex.getBindingResult());
	}
}
