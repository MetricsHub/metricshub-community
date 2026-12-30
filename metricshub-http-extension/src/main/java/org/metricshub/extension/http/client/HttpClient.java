package org.metricshub.extension.http.client;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub HTTP Extension
 * ჻჻჻჻჻჻
 * Copyright 2023 - 2026 MetricsHub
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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.KeyManagementException;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;
import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedTrustManager;

/**
 * Simple HTTP Client implementation for Java's HttpURLConnection.<br>
 * It has no external dependencies and facilitates the execution of HTTP requests.
 */
public class HttpClient {
	static {
		configureJdk();
	}

	/**
	 * The User-Agent of the requests
	 */
	public static final String DEFAULT_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/51.0.2704.79 Safari/537.36 Edge/14.14393 org.metricshub.http";
	private static final int MAX_CONTENT_LENGTH = 50 * 1024 * 1024; // 50 MB max
	private static final int BUFFER_SIZE = 64 * 1024; // 64 KB chunks
	private static final Charset UTF8_CHARSET = StandardCharsets.UTF_8;
	private static final Pattern CHARSET_REGEX = Pattern.compile("charset=\\s*\"?([^; \"]+)", Pattern.CASE_INSENSITIVE);

	private static final String AUTHORIZATION = "Authorization";
	private static final String REENABLED_DIGEST_ALGORITHMS = "http.auth.digest.reEnabledAlgorithms";
	private static final Set<String> CLIENT_HEADERS = Set.of("connection", "content-length", "expect", "host", "upgrade");
	private static final Pattern NOT_IN_URI_REGEX = Pattern.compile(
		"[^\\w\\-.~:/?#\\[\\]@!$&'()*+,;=%]|%(?![0-9A-Fa-f]{2})"
	);

	/**
	 * A <code>Basic</code> challenge and its parameters, wherever it is in the list of a <code>WWW-Authenticate</code>
	 * header, and not in a quoted value
	 */
	private static final Pattern BASIC_CHALLENGE_REGEX = Pattern.compile(
		"(?im)^www-authenticate:(?:(?:[^\",\\n]++|\"[^\"\\n]*+\")*+,)* *basic\\b(?! *=)(?: *[\\w-]+ *= *(?:\"[^\"\\n]*+\"|[^\\s\",]+) *,?)*"
	);

	private static final Pattern LOCATION_REGEX = Pattern.compile("(?im)^location: (.+)$");

	/**
	 * The status of a redirection that asks for the same request, method and body, at another URL
	 */
	private static final int TEMPORARY_REDIRECT = 307;

	/**
	 * The carriage returns before a line feed, converted to LF as StringHelper.toLf does in the engine (the client
	 * depends on the JDK only)
	 */
	private static final Pattern CR_BEFORE_LF = Pattern.compile("\r+\n");

	/**
	 * Hostname verifier that doesn't verify sh*t
	 */
	private static final HostnameVerifier LOUSY_HOSTNAME_VERIFIER = (String _, SSLSession _) -> true;

	/**
	 * Trust manager that welcomes any certificate from anywhere, for any hostname: the JDK checks the hostname itself
	 * for a trust manager that is not an extended one
	 */
	private static final TrustManager[] LOUSY_TRUST_MANAGER = new TrustManager[] { new X509ExtendedTrustManager() {
		@Override
		public java.security.cert.X509Certificate[] getAcceptedIssuers() {
			return null;
		}

		@Override
		public void checkClientTrusted(java.security.cert.X509Certificate[] certs, String authType) {}

		@Override
		public void checkServerTrusted(java.security.cert.X509Certificate[] certs, String authType) {}

		@Override
		public void checkClientTrusted(java.security.cert.X509Certificate[] certs, String authType, Socket socket) {}

		@Override
		public void checkServerTrusted(java.security.cert.X509Certificate[] certs, String authType, Socket socket) {}

		@Override
		public void checkClientTrusted(java.security.cert.X509Certificate[] certs, String authType, SSLEngine engine) {}

		@Override
		public void checkServerTrusted(java.security.cert.X509Certificate[] certs, String authType, SSLEngine engine) {}
	} };

	/**
	 * The lousy SSL context, that accepts any certificate
	 */
	private static final SSLContext LOUSY_SSL_CONTEXT;

	/**
	 * The lousy SSL Socket Factory, that accepts any certificate
	 */
	private static final SSLSocketFactory BASE_SOCKET_FACTORY;

	static {
		SSLContext sc = null;
		try {
			sc = SSLContext.getInstance("SSL");
			sc.init(null, LOUSY_TRUST_MANAGER, new java.security.SecureRandom());
		} catch (NoSuchAlgorithmException | KeyManagementException e) {}
		LOUSY_SSL_CONTEXT = sc;
		BASE_SOCKET_FACTORY = sc.getSocketFactory();
	}

	/**
	 * Sets the system properties of the HTTP client of the JDK, which reads them once, at the first HTTP connection of
	 * the JVM: to be called before it.
	 */
	public static void configureJdk() {
		// Fix JDK-8208526 issue
		System.setProperty("jdk.tls.acknowledgeCloseNotify", "true");
		// A POST whose connection closes before the response may have been executed: the JDK would send it again
		System.setProperty("sun.net.http.retryPost", "false");
		// The JDK refuses Digest with MD5, the only algorithm that many appliances know. The user may set another list
		if (System.getProperty(REENABLED_DIGEST_ALGORITHMS) == null) {
			System.setProperty(REENABLED_DIGEST_ALGORITHMS, "MD5");
		}
	}

	/**
	 * Returns the InputStream that will be properly decoded, according to the
	 * content encoding of the HTTP response.
	 *
	 * @param httpURL HttpURLConnection instance
	 * @return the input stream to read from
	 */
	private static InputStream getDecodedStream(HttpURLConnection httpURL) {
		String contentEncoding = httpURL.getContentEncoding();

		try {
			return decode(httpURL.getInputStream(), contentEncoding);
		} catch (IOException e) {
			// If getInputStream() failed, then use the error stream, if available
			return httpURL.getErrorStream();
		}
	}

	/**
	 * Decodes a body.
	 *
	 * @param stream          The body as it was received
	 * @param contentEncoding The content encoding of the response
	 * @return the decoded body
	 * @throws IOException when the body is not encoded as announced
	 */
	private static InputStream decode(final InputStream stream, final String contentEncoding) throws IOException {
		if ("gzip".equalsIgnoreCase(contentEncoding)) {
			return new GZIPInputStream(stream);
		}
		return "deflate".equalsIgnoreCase(contentEncoding) ? new InflaterInputStream(stream) : stream;
	}

	/**
	 * Sends an HTTP request and reads its response as a text.
	 *
	 * @param url The URL to be requested (e.g. https://w3.test.org/site/list.jsp)
	 * @param method GET|POST|PUT|DELETE or whatever HTTP verb is supported
	 * @param username Username to access the specified URL
	 * @param password Password associated to username
	 * @param addHeaderMap Additional headers to be added to the HTTP request (pairs of key and value)
	 * @param body Body of the HTTP request to be sent
	 * @param timeout Timeout in seconds before the operation is canceled
	 * @return an HttpResponse, which itself contains the HTTP status code, the headers and the body of the response
	 * @throws IOException when the URL is invalid or anything wrong happens during the connection and while reading the response
	 */
	public static HttpResponse sendRequest(
		String url,
		String method,
		String username,
		char[] password,
		Map<String, String> addHeaderMap,
		String body,
		int timeout
	) throws IOException {
		return sendRequest(url, method, username, password, addHeaderMap, body, timeout, true, false);
	}

	/**
	 * Sends an HTTP request and reads its response as a text.
	 *
	 * @param url The URL to be requested (e.g. https://w3.test.org/site/list.jsp)
	 * @param method GET|POST|PUT|DELETE or whatever HTTP verb is supported
	 * @param username Username to access the specified URL
	 * @param password Password associated to username
	 * @param addHeaderMap Additional headers to be added to the HTTP request (pairs of key and value)
	 * @param body Body of the HTTP request to be sent
	 * @param timeout Timeout in seconds before the operation is canceled
	 * @param followRedirects Whether a redirection (3xx) is followed, or is itself the response
	 * @param sendOnce Whether a PUT or a DELETE is never sent again when the connection closes before the response, as
	 *                 a POST or a PATCH never is. A GET, which changes nothing, still is: the JDK has no option for it
	 * @return an HttpResponse, which itself contains the HTTP status code, the headers and the body of the response
	 * @throws IOException when the URL is invalid or anything wrong happens during the connection and while reading the response
	 */
	public static HttpResponse sendRequest(
		final String url,
		final String method,
		final String username,
		final char[] password,
		final Map<String, String> addHeaderMap,
		final String body,
		final int timeout,
		final boolean followRedirects,
		final boolean sendOnce
	) throws IOException {
		final boolean patch = "PATCH".equals(method);
		if (!patch && (!sendOnce || !("PUT".equals(method) || "DELETE".equals(method)))) {
			return send(url, method, username, password, addHeaderMap, body, timeout, followRedirects);
		}

		HttpResponse response = sendWithoutRetry(url, method, null, addHeaderMap, body, timeout);
		if (patch) {
			final String authorization = basicAuthorization(response, username, password, addHeaderMap);
			if (authorization != null) {
				response = sendWithoutRetry(url, method, authorization, addHeaderMap, body, timeout);
			}
		} else if (response.getStatusCode() == HttpURLConnection.HTTP_UNAUTHORIZED && username != null) {
			// The server refused the request: it is sent again with HttpURLConnection, which also knows Digest and NTLM
			// ponytail: the JDK may send that second request twice, if its connection closes before the response. PUT and
			// DELETE are idempotent, and most APIs take a token instead. Otherwise, authenticate here instead of in the JDK
			response = send(url, method, username, password, addHeaderMap, body, timeout, false);
		}

		final URL source = parseUrl(url);
		final URL target = followRedirects ? redirectionOf(source, response) : null;
		if (target == null) {
			return response;
		}
		// As the JDK does for a POST: only a 307 asks for the same request at another URL. The server may have executed
		// the operation before any other redirection, which is read with a GET. Another host gets no secret
		final boolean repeat = response.getStatusCode() == TEMPORARY_REDIRECT;
		final boolean sameHost = source.getHost().equalsIgnoreCase(target.getHost()) && portOf(source) == portOf(target);
		return sendRequest(
			target.toString(),
			repeat ? method : "GET",
			sameHost ? username : null,
			sameHost ? password : null,
			sameHost ? addHeaderMap : null,
			repeat ? body : null,
			timeout,
			!repeat,
			repeat
		);
	}

	/**
	 * Where a response redirects to, for the redirections that the JDK follows.
	 *
	 * @param source   The URL of the request
	 * @param response The response
	 * @return The URL, <code>null</code> when there is none to follow: another status, no valid location, or another
	 *         protocol
	 */
	private static URL redirectionOf(final URL source, final HttpResponse response) {
		final int statusCode = response.getStatusCode();
		final Matcher location = LOCATION_REGEX.matcher(response.getHeader());
		if (((statusCode < 301 || statusCode > 303) && statusCode != TEMPORARY_REDIRECT) || !location.find()) {
			return null;
		}
		try {
			@SuppressWarnings("deprecation")
			final URL target = new URL(source, location.group(1).trim());
			return source.getProtocol().equalsIgnoreCase(target.getProtocol()) ? target : null;
		} catch (MalformedURLException _) {
			return null;
		}
	}

	private static int portOf(final URL url) {
		return url.getPort() == -1 ? url.getDefaultPort() : url.getPort();
	}

	/**
	 * Parses a URL. Not <code>URI.create(url).toURL()</code>: it refuses characters that the URLs of the connectors may
	 * contain.
	 *
	 * @param url The URL
	 * @return The parsed URL
	 * @throws MalformedURLException when the URL is invalid
	 */
	@SuppressWarnings("deprecation")
	private static URL parseUrl(final String url) throws MalformedURLException {
		return new URL(url);
	}

	/**
	 * Sends an HTTP request with the JDK and reads its response as a text.
	 *
	 * @param url The URL to be requested (e.g. https://w3.test.org/site/list.jsp)
	 * @param method GET|POST|PUT|DELETE or whatever HTTP verb is supported
	 * @param username Username to access the specified URL
	 * @param password Password associated to username
	 * @param addHeaderMap Additional headers to be added to the HTTP request (pairs of key and value)
	 * @param body Body of the HTTP request to be sent
	 * @param timeout Timeout in seconds before the operation is canceled
	 * @param followRedirects Whether the JDK follows a redirection (3xx), or it is itself the response
	 * @return the response
	 * @throws IOException when the URL is invalid or anything wrong happens during the connection and while reading the response
	 */
	private static HttpResponse send(
		final String url,
		final String method,
		final String username,
		final char[] password,
		final Map<String, String> addHeaderMap,
		final String body,
		final int timeout,
		final boolean followRedirects
	) throws IOException {
		final HttpURLConnection httpURL = (HttpURLConnection) parseUrl(url).openConnection();

		// In order to accept to connect to all invalid HTTPS servers, we need to setup
		// our own lousy -- very untight -- verifiers
		if (httpURL instanceof HttpsURLConnection httpsURL) {
			httpsURL.setHostnameVerifier(LOUSY_HOSTNAME_VERIFIER);
			httpsURL.setSSLSocketFactory(BASE_SOCKET_FACTORY);
		}

		// Setup the HTTP connection
		httpURL.setRequestMethod(method);
		httpURL.setDefaultUseCaches(false);
		httpURL.setDoOutput(true);
		httpURL.setDoInput(true);
		httpURL.setConnectTimeout(timeout * 1000);
		httpURL.setReadTimeout(timeout * 1000);
		httpURL.setAllowUserInteraction(false);
		httpURL.setInstanceFollowRedirects(followRedirects);

		final byte[] bodyToSend = body == null ? new byte[0] : body.getBytes(UTF8_CHARSET);

		// User agent
		httpURL.addRequestProperty("User-Agent", DEFAULT_USER_AGENT);

		// Add the additional specified headers
		if (addHeaderMap != null) {
			addHeaderMap.forEach((header, value) -> {
				if (header != null && value != null && !header.isEmpty() && !value.isEmpty()) {
					httpURL.addRequestProperty(header, value);
				}
			});
		}

		// Authentication
		ThreadSafeNoCacheAuthenticator.install(httpURL, username, password);

		// Go!
		try {
			httpURL.connect();

			// Send our request
			if (bodyToSend.length > 0) {
				try (OutputStream os = httpURL.getOutputStream()) {
					os.write(bodyToSend);
				}
			}

			// New HttpResponse
			HttpResponse response = new HttpResponse();

			// Get the HTTP response code
			// Note: this may fail and trigger an IOException with JRE1.6 on some 401 (Unauthorized) responses
			response.setStatusCode(httpURL.getResponseCode());

			// Read the response headers
			httpURL.getHeaderFields()
				.forEach((header, valueList) -> valueList.forEach(value -> response.appendHeader(header, value)));

			readBody(response, () -> getDecodedStream(httpURL), httpURL.getContentLength(), httpURL.getContentType());

			// Return
			return response;
		} finally {
			// Disconnect
			httpURL.disconnect();

			// Clear the credentials
			ThreadSafeNoCacheAuthenticator.clearCredentials();
		}
	}

	/**
	 * Reads the body of a response as a text, with LF line endings.
	 *
	 * @param response      The response that receives the body
	 * @param stream        Opens the body, decoded
	 * @param contentLength The announced length of the body, -1 when it is unknown
	 * @param contentType   The content type of the body, which may name its charset
	 * @throws IOException when the body cannot be read, or is too large
	 */
	private static void readBody(
		final HttpResponse response,
		final BodyStream stream,
		final int contentLength,
		final String contentType
	) throws IOException {
		// If content is too large, then discard it
		if (contentLength > MAX_CONTENT_LENGTH) {
			throw new IOException("Content is too large (" + contentLength + " bytes > " + MAX_CONTENT_LENGTH + " bytes)");
		}

		// What is the encoding (so we can build the String accordingly)
		Charset charset = UTF8_CHARSET;
		if (contentType != null) {
			Matcher charsetMatcher = CHARSET_REGEX.matcher(contentType);
			if (charsetMatcher.find()) {
				charset = Charset.forName(charsetMatcher.group(1));
			}
		}

		// Read body by chunks
		ByteArrayOutputStream bodyBytes = contentLength > 0
			? new ByteArrayOutputStream(contentLength)
			: new ByteArrayOutputStream();

		byte[] buffer = new byte[BUFFER_SIZE];
		int totalBytesCount = 0;
		int bytesCount;

		try (InputStream httpStream = stream.open()) {
			while (httpStream != null && (bytesCount = httpStream.read(buffer)) != -1) {
				bodyBytes.write(buffer, 0, bytesCount);
				totalBytesCount += bytesCount;
				if (totalBytesCount > MAX_CONTENT_LENGTH) {
					throw new IOException("Content is too large (maximum " + MAX_CONTENT_LENGTH + " bytes)");
				}
			}
		}
		// Decode straight from the buffer (toByteArray() would copy it first), with LF line endings
		final String text = bodyBytes.toString(charset);
		response.appendBody(text.indexOf('\r') < 0 ? text : CR_BEFORE_LF.matcher(text).replaceAll("\n"));
	}

	/**
	 * Opens the body of a response.
	 */
	@FunctionalInterface
	private interface BodyStream {
		InputStream open() throws IOException;
	}

	/**
	 * Sends a request with the other HTTP client of the JDK, which accepts a PATCH and sends no request again, except a
	 * GET. It follows no redirection and answers no authentication challenge.
	 *
	 * @param url The URL to be requested
	 * @param method PATCH, PUT or DELETE
	 * @param authorization The value of the <code>Authorization</code> header, <code>null</code> for none
	 * @param addHeaderMap Additional headers to be added to the HTTP request (pairs of key and value)
	 * @param body Body of the HTTP request to be sent
	 * @param timeout Timeout in seconds of the whole exchange, 0 for none
	 * @return the response
	 * @throws IOException when the URL is invalid or anything wrong happens during the connection and while reading the response
	 */
	private static HttpResponse sendWithoutRetry(
		final String url,
		final String method,
		final String authorization,
		final Map<String, String> addHeaderMap,
		final String body,
		final int timeout
	) throws IOException {
		final HttpRequest.Builder request = HttpRequest.newBuilder(toUri(url))
			.method(method, BodyPublishers.ofString(body == null ? "" : body, UTF8_CHARSET))
			.header("User-Agent", DEFAULT_USER_AGENT);
		if (addHeaderMap != null) {
			addHeaderMap.forEach((header, value) -> {
				if (header != null && value != null && !header.isEmpty() && !value.isEmpty() && !isSetByTheClient(header)) {
					request.header(header, value);
				}
			});
		}
		if (authorization != null) {
			request.setHeader(AUTHORIZATION, authorization);
		}

		final java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder()
			.version(java.net.http.HttpClient.Version.HTTP_1_1)
			.followRedirects(java.net.http.HttpClient.Redirect.NEVER)
			.sslContext(LOUSY_SSL_CONTEXT)
			.build();
		try {
			final var exchange = client.sendAsync(
				request.build(),
				BodyHandlers.limiting(BodyHandlers.ofByteArray(), MAX_CONTENT_LENGTH)
			);
			final java.net.http.HttpResponse<byte[]> answer = timeout == 0
				? exchange.get()
				: exchange.get(timeout, TimeUnit.SECONDS);

			final HttpResponse response = new HttpResponse();
			response.setStatusCode(answer.statusCode());
			answer.headers().map().forEach((header, values) -> values.forEach(value -> response.appendHeader(header, value)));
			readBody(
				response,
				() -> decode(
					new ByteArrayInputStream(answer.body()),
					// An empty body, as the one of a 204, is not compressed, whatever the header says
					answer.body().length == 0 ? "" : answer.headers().firstValue("Content-Encoding").orElse("")
				),
				answer.body().length,
				answer.headers().firstValue("Content-Type").orElse(null)
			);
			return response;
		} catch (TimeoutException e) {
			throw timedOut(e);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			final InterruptedIOException interrupted = new InterruptedIOException("HTTP request interrupted");
			interrupted.initCause(e);
			throw interrupted;
		} catch (ExecutionException e) {
			throw e.getCause() instanceof final IOException ioException ? ioException : new IOException(e.getCause());
		} finally {
			client.shutdownNow();
		}
	}

	private static SocketTimeoutException timedOut(final TimeoutException e) {
		final SocketTimeoutException timedOut = new SocketTimeoutException("Read timed out");
		timedOut.initCause(e);
		return timedOut;
	}

	/**
	 * Whether the client sets a header itself, and refuses it from the request. {@link HttpURLConnection} ignores them.
	 *
	 * @param header The name of the header
	 * @return whether the header of the request is to be ignored
	 */
	private static boolean isSetByTheClient(final String header) {
		return CLIENT_HEADERS.contains(header.toLowerCase(Locale.ROOT));
	}

	/**
	 * The <code>Authorization</code> header that answers the <code>Basic</code> challenge of a response. It is the only
	 * scheme supported for a PATCH: {@link HttpURLConnection}, which also knows Digest and NTLM, refuses that method.
	 *
	 * @param response     The response
	 * @param username     Username to access the URL
	 * @param password     Password associated to username
	 * @param addHeaderMap The headers of the request: an <code>Authorization</code> among them was refused
	 * @return The value of the header, <code>null</code> when the request must not be sent again
	 */
	private static String basicAuthorization(
		final HttpResponse response,
		final String username,
		final char[] password,
		final Map<String, String> addHeaderMap
	) {
		final Matcher challenge = BASIC_CHALLENGE_REGEX.matcher(response.getHeader());
		if (
			response.getStatusCode() != HttpURLConnection.HTTP_UNAUTHORIZED ||
				username == null ||
				password == null ||
				(addHeaderMap != null && addHeaderMap.keySet().stream().anyMatch(AUTHORIZATION::equalsIgnoreCase)) ||
				!challenge.find()
		) {
			return null;
		}
		// The charset that the JDK uses for the other methods
		final Charset charset = challenge.group().toLowerCase(Locale.ROOT).contains("utf-8")
			? UTF8_CHARSET
			: StandardCharsets.ISO_8859_1;
		final CharBuffer credentials = CharBuffer.allocate(username.length() + 1 + password.length)
			.put(username)
			.put(':')
			.put(password)
			.flip();
		return "Basic " + StandardCharsets.ISO_8859_1.decode(Base64.getEncoder().encode(charset.encode(credentials)));
	}

	/**
	 * Converts a URL to a URI, with the characters that a URI refuses percent-encoded: the URLs of the connectors may
	 * contain some.
	 *
	 * @param url The URL
	 * @return The URI
	 * @throws MalformedURLException when the URL is invalid
	 */
	private static URI toUri(final String url) throws MalformedURLException {
		final URL parsed = parseUrl(url);
		// Brackets are valid around an IPv6 address and in the query, but not in the path
		final String path = parsed.getPath();
		final String escaped = parsed.toExternalForm().replace(path, path.replace("[", "%5B").replace("]", "%5D"));
		final String encoded = NOT_IN_URI_REGEX.matcher(escaped)
			.replaceAll(character -> URLEncoder.encode(character.group(), UTF8_CHARSET).replace("+", "%20"));
		try {
			return new URI(encoded);
		} catch (URISyntaxException e) {
			final MalformedURLException malformed = new MalformedURLException(e.getMessage());
			malformed.initCause(e);
			throw malformed;
		}
	}
}
