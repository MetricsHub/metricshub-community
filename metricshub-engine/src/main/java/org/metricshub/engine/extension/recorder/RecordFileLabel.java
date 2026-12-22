package org.metricshub.engine.extension.recorder;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Engine
 * ჻჻჻჻჻჻
 * Copyright (C) 2023 - 2026 MetricsHub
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

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * Derives the readable part of the name of a recorded response file from the request. The name shows only what
 * identifies the kind of request (a program, the words of a path, a table, an MBean type): the arguments, the query
 * strings, the literals and the identifiers, which may hold a credential, a token or a host name, are left out. When in
 * doubt, a generic label is returned.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public class RecordFileLabel {

	/**
	 * Maximum length of a label.
	 */
	static final int MAX_LENGTH = 60;

	/**
	 * Length of the network function and the command number of a raw IPMI command, as in {@code 06 01}.
	 */
	private static final int IPMI_COMMAND_LENGTH = 5;

	private static final String DEFAULT_COMMAND = "command";
	private static final String DEFAULT_HTTP = "http";
	private static final String DEFAULT_QUERY = "query";
	private static final String DEFAULT_MBEAN = "mbean";

	// OS commands
	private static final Pattern SUDO_MACRO = Pattern.compile("\\$\\{sudo::\\s*([^}\\s]+)", Pattern.CASE_INSENSITIVE);
	private static final Pattern FILE_MACRO = Pattern.compile("\\$\\{file::[^}]*}", Pattern.CASE_INSENSITIVE);
	private static final Pattern LEADING_QUOTED_PROGRAM = Pattern.compile("^\\s*\"([^\"$`%]+)\"(?=\\s|$)");
	private static final Pattern QUOTED_TEXT = Pattern.compile(
		"'[^']*'|\"(?:[^\"\\\\]++|\\\\.)*+\"|\\\\[\\s;|&'\"]",
		Pattern.DOTALL
	);
	private static final Pattern OPAQUE_TEXT = Pattern.compile("['\"`#]|\\$\\(");
	private static final Pattern ASSIGNMENT = Pattern.compile("[A-Za-z_]\\w*=[\\w./:$%{}+\\-\0]*");
	private static final Pattern PROGRAM = Pattern.compile("[A-Za-z_./~\\\\][\\w./\\\\:~+-]*");
	private static final Set<String> SHELL_PREFIXES = Set.of(
		"if",
		"then",
		"elif",
		"else",
		"while",
		"until",
		"do",
		"!",
		"{"
	);
	private static final Set<String> SHELL_BUILTINS = Set.of(
		"[",
		"[[",
		"case",
		"cd",
		"done",
		"echo",
		"esac",
		"exit",
		"export",
		"fi",
		"for",
		"printf",
		"read",
		"set",
		"test",
		"unset",
		"}"
	);

	// HTTP paths and MBeans
	private static final Pattern SCHEME_AND_AUTHORITY = Pattern.compile("^(?:[A-Za-z][\\w+.-]*:)?//[^/?#]*");
	private static final Pattern WORD = Pattern.compile(
		"[A-Za-z][A-Za-z_-]{0,31}(?:\\.(?:json|xml|html?|cgi|php|jsp|do))?|v\\d{1,2}"
	);
	private static final Pattern CREDENTIAL_SEGMENT = Pattern.compile(
		"(?i).*(?:login|logon|signin|auth|token|session|passw|secret|key|credential|user).*"
	);
	private static final Pattern COLLECTION_SEGMENT = Pattern.compile("(?i).*(?:s|host|server|node|machine)");
	private static final Pattern MBEAN_PROPERTY = Pattern.compile("[:,]\\s*(?:type|name)\\s*=\\s*([^,]*)");

	// SQL and WQL queries
	private static final Pattern FROM_TABLE = Pattern.compile(
		"\\bFROM\\s+(?:[\\[\"`]?[\\w$]+[\\]\"`]?\\.)*[\\[\"`]?([\\w$]+)",
		Pattern.CASE_INSENSITIVE
	);
	private static final Pattern FIRST_KEYWORD = Pattern.compile("^\\W*([A-Za-z]+)\\b");

	/**
	 * Labels an OS command with the name of its first program. The arguments are never part of the label.
	 *
	 * @param commandLine the command line, with its macros
	 * @return the label
	 */
	public static String ofCommand(final String commandLine) {
		if (commandLine == null) {
			return DEFAULT_COMMAND;
		}
		final Matcher sudo = SUDO_MACRO.matcher(commandLine);
		if (sudo.find()) {
			return toLabel(baseName(sudo.group(1)), DEFAULT_COMMAND);
		}
		final Matcher quotedProgram = LEADING_QUOTED_PROGRAM.matcher(commandLine);
		if (quotedProgram.find()) {
			return toLabel(baseName(quotedProgram.group(1)), DEFAULT_COMMAND);
		}

		// A quoted text is an argument, whose content must not be read as commands. One that itself runs a command cannot
		// be delimited reliably: it stays opaque.
		final String unquoted = QUOTED_TEXT.matcher(commandLine)
			.replaceAll(quoted -> quoted.group().contains("`") || quoted.group().contains("$(") ? "`" : "\0");
		for (final String segment : unquoted.split("[;|&\n]")) {
			final String program = findProgram(segment);
			if (program != null) {
				return toLabel(program, DEFAULT_COMMAND);
			}
		}
		return DEFAULT_COMMAND;
	}

	/**
	 * Finds the program that one part of a command line runs.
	 *
	 * @param segment the part of the command line between two separators
	 * @return the name of the program, {@link #DEFAULT_COMMAND} when it cannot be told from an argument, {@code null}
	 *         when this part runs only shell built-ins
	 */
	private static String findProgram(final String segment) {
		for (final String word : segment.trim().split("\\s+")) {
			if (word.isEmpty() || SHELL_PREFIXES.contains(word) || ASSIGNMENT.matcher(word).matches()) {
				continue;
			}
			if (SHELL_BUILTINS.contains(word)) {
				// What follows an opaque text may be the rest of an argument
				return OPAQUE_TEXT.matcher(segment).find() ? DEFAULT_COMMAND : null;
			}
			if (FILE_MACRO.matcher(word).matches()) {
				return "script";
			}
			return PROGRAM.matcher(word).matches() ? baseName(word) : DEFAULT_COMMAND;
		}
		return null;
	}

	/**
	 * Labels an HTTP request with the words of its path. Leaves out the host, the query string, the segments that are not
	 * plain words (identifiers, tokens, addresses, macros), the item that follows a collection, and all that follows a
	 * segment about authentication.
	 *
	 * @param path the request path, may be {@code null}
	 * @param url  the request URL, used without a path, may be {@code null}
	 * @return the label
	 */
	public static String ofHttpRequest(final String path, final String url) {
		final String location;
		if (path != null && !path.isBlank()) {
			location = path;
		} else if (url != null && SCHEME_AND_AUTHORITY.matcher(url).find()) {
			location = url;
		} else {
			return DEFAULT_HTTP;
		}

		final StringBuilder words = new StringBuilder();
		boolean afterCollection = false;
		for (final String segment : SCHEME_AND_AUTHORITY.matcher(location).replaceFirst("").split("[?#]", 2)[0].split(
			"/"
		)) {
			if (segment.isEmpty()) {
				continue;
			}
			final boolean isWord = WORD.matcher(segment).matches();
			if (isWord && !afterCollection) {
				words.append(segment).append('-');
			}
			if (CREDENTIAL_SEGMENT.matcher(segment).matches()) {
				break;
			}
			afterCollection = isWord && !afterCollection && COLLECTION_SEGMENT.matcher(segment).matches();
		}
		return toLabel(words.toString(), DEFAULT_HTTP);
	}

	/**
	 * Labels an SQL or WQL query with its first table, or its first keyword without a table. The literals are never part
	 * of the label.
	 *
	 * @param query the query
	 * @return the label
	 */
	public static String ofQuery(final String query) {
		if (query == null) {
			return DEFAULT_QUERY;
		}
		final Matcher from = FROM_TABLE.matcher(query);
		if (from.find() && !endsInLiteral(query.substring(0, from.start()))) {
			return toLabel(from.group(1), DEFAULT_QUERY);
		}
		final Matcher keyword = FIRST_KEYWORD.matcher(query);
		return toLabel(keyword.find() ? keyword.group(1) : "", DEFAULT_QUERY);
	}

	/**
	 * Whether the end of the beginning of a query may be inside a literal.
	 *
	 * @param prefix the beginning of the query
	 * @return {@code true} when a quote is open, or when a backslash may escape one
	 */
	private static boolean endsInLiteral(final String prefix) {
		return (prefix.indexOf('\\') >= 0 ||
			prefix.chars().filter(c -> c == '\'').count() % 2 != 0 ||
			prefix.chars().filter(c -> c == '"').count() % 2 != 0);
	}

	/**
	 * Labels a JMX request with the {@code type} and the {@code name} of its MBean, when they are plain words.
	 *
	 * @param objectName the MBean ObjectName pattern
	 * @return the label
	 */
	public static String ofObjectName(final String objectName) {
		if (objectName == null) {
			return DEFAULT_MBEAN;
		}
		return toLabel(
			MBEAN_PROPERTY.matcher(objectName)
				.results()
				.map(property -> property.group(1).trim())
				.filter(value -> WORD.matcher(value).matches())
				.collect(Collectors.joining("-")),
			DEFAULT_MBEAN
		);
	}

	/**
	 * Labels an IPMI request with its type and, for a raw command, its network function and command number. The data
	 * bytes that follow, which hold the password in a command that sets one, are not part of the label.
	 *
	 * @param requestType the type of the request
	 * @param query       the bytes of a raw command as two-digit hexadecimal numbers, {@code null} for the other types
	 * @return the label
	 */
	public static String ofIpmiRequest(final String requestType, final String query) {
		final String command = query == null ? "" : query.substring(0, Math.min(query.length(), IPMI_COMMAND_LENGTH));
		return toLabel(requestType + " " + command, "ipmi");
	}

	/**
	 * Converts a text to lowercase ASCII letters, digits, underscores and single hyphens, cut to {@link #MAX_LENGTH}.
	 *
	 * @param text         the text to convert
	 * @param defaultLabel the label to use when nothing is left of the text
	 * @return the label
	 */
	static String toLabel(final String text, final String defaultLabel) {
		String label = Arrays.stream(text.toLowerCase(Locale.ROOT).split("[^a-z0-9_]+"))
			.filter(part -> !part.isEmpty())
			.collect(Collectors.joining("-"));
		if (label.length() > MAX_LENGTH) {
			label = label.substring(0, MAX_LENGTH).replaceFirst("-$", "");
		}
		return label.isEmpty() ? defaultLabel : label;
	}

	/**
	 * Returns the last element of a Windows or UNIX path.
	 *
	 * @param path the path
	 * @return the file name
	 */
	private static String baseName(final String path) {
		return path.substring(Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1);
	}
}
