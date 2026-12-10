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


/**
 * Represents an HTTP Response in a simplified way
 * <ul>
 * <li>Status code (200, 400, etc.)</li>
 * <li>Header (Content-type: application/json, etc.)</li>
 * <li>Body</li>
 * </ul>
 */
public class HttpResponse {

	private int statusCode;
	// The body is kept as a String: a StringBuilder would copy it once when appended and once more in getBody()
	private String body;
	private StringBuilder header;

	/**
	 * Create a new HTTP Response
	 */
	public HttpResponse() {
		statusCode = 0;
		header = new StringBuilder();
		body = "";
	}

	/**
	 * @return HTTP status code (200, 300, etc.)
	 */
	public int getStatusCode() {
		return statusCode;
	}

	/**
	 * Sets the HTTP status code
	 *
	 * @param code HTTP status code (200, 302, etc.)
	 */
	public void setStatusCode(int code) {
		statusCode = code;
	}

	/**
	 * Get the HTTP header as a single string like below:
	 * <pre>
	 * Content-type: text/html
	 * Content-length: 34094
	 * </pre>
	 * @return the HTTP header
	 */
	public String getHeader() {
		return header.toString();
	}

	/**
	 * Add one header value
	 * @param name Header name (e.g. "Content-type")
	 * @param value Header value (e.g. "text/html")
	 */
	public void appendHeader(String name, String value) {
		if (name != null && value != null && !name.isEmpty() && !value.isEmpty()) {
			header.append(name).append(": ").append(value).append("\n");
		}
	}

	/**
	 * @return the body of the HTTP response
	 */
	public String getBody() {
		return body;
	}

	/**
	 * Append content to the body of the HTTP response
	 * <p>
	 * Each call after the first copies the whole body: the body is meant to be set by a single call.
	 *
	 * @param data Data to append ("null" is appended for null, as StringBuilder.append() does)
	 */
	public void appendBody(String data) {
		String value = String.valueOf(data);
		body = body.isEmpty() ? value : body.concat(value);
	}

	/**
	 * @return the entire HTTP response, header and body
	 */
	@Override
	public String toString() {
		// concat() copies the body once, where a StringBuilder copies it twice
		return header.toString().concat("\n").concat(body);
	}
}
