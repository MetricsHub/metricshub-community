package org.metricshub.engine.connector.model.monitor.task.source;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Engine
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

import static com.fasterxml.jackson.annotation.Nulls.SKIP;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.NEW_LINE;
import static org.metricshub.engine.common.helpers.StringHelper.addNonNull;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;
import java.util.function.UnaryOperator;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import org.metricshub.engine.connector.deserializer.custom.BooleanDeserializer;
import org.metricshub.engine.connector.deserializer.custom.SizeDeserializer;
import org.metricshub.engine.connector.model.common.ContentType;
import org.metricshub.engine.connector.model.common.ExecuteForEachEntryOf;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Compute;
import org.metricshub.engine.strategy.source.ISourceProcessor;
import org.metricshub.engine.strategy.source.SourceResult;

/**
 * A source that reads the text of one file: the whole file (at most its last {@link #maxSize} bytes), or with
 * {@link #log} the complete lines appended since the previous poll.
 */
@Data
@NoArgsConstructor
@EqualsAndHashCode(callSuper = true)
public class ReadFileSource extends Source {

	private static final long serialVersionUID = 1L;

	/**
	 * The encoding that reads the byte order mark of the file: UTF-8, UTF-16LE or UTF-16BE, else UTF-8.
	 */
	public static final String AUTO_ENCODING = "auto";

	/**
	 * Default maximum number of bytes read from the file by one poll (5 MiB).
	 */
	public static final long DEFAULT_MAX_SIZE = 5L * 1024 * 1024;

	/**
	 * The literal absolute path of the file, never a pattern.
	 */
	private String path;

	/**
	 * Whether only the complete lines appended since the previous poll are returned.
	 */
	@JsonDeserialize(using = BooleanDeserializer.class)
	private boolean log;

	/**
	 * {@link #AUTO_ENCODING} or the name of a Java charset.
	 */
	@JsonSetter(nulls = SKIP)
	private String encoding = AUTO_ENCODING;

	/**
	 * The maximum number of bytes read from the file by one poll; negative for no limit. In a connector, a plain number
	 * is in megabytes: <code>100b</code> is 100 bytes (see {@link SizeDeserializer}).
	 */
	@JsonDeserialize(using = SizeDeserializer.class)
	private long maxSize = DEFAULT_MAX_SIZE;

	/**
	 * Creates a readFile source.
	 *
	 * @param type                  the source type
	 * @param computes              the computes
	 * @param forceSerialization    whether to force serialization
	 * @param continueOnFailure     whether a failure of the source lets its job go on
	 * @param path                  the literal path of the file
	 * @param log                   whether only the lines appended since the previous poll are returned
	 * @param encoding              auto or the name of a charset; null or blank for auto
	 * @param maxSize               the maximum number of bytes read by one poll; null or 0 for the default, negative
	 *                              for no limit
	 * @param key                   the source key
	 * @param executeForEachEntryOf the execute-for-each-entry-of information
	 */
	@Builder
	public ReadFileSource(
		@JsonProperty("type") String type,
		@JsonProperty("computes") List<Compute> computes,
		@JsonProperty("forceSerialization") boolean forceSerialization,
		@JsonProperty("continueOnFailure") boolean continueOnFailure,
		@JsonProperty("path") String path,
		@JsonProperty("log") Boolean log,
		@JsonProperty("encoding") String encoding,
		@JsonProperty("maxSize") Long maxSize,
		@JsonProperty("key") String key,
		@JsonProperty("executeForEachEntryOf") ExecuteForEachEntryOf executeForEachEntryOf
	) {
		super(type, computes, forceSerialization, continueOnFailure, key, executeForEachEntryOf);
		this.path = path;
		this.log = Boolean.TRUE.equals(log);
		this.encoding = encoding == null || encoding.isBlank() ? AUTO_ENCODING : encoding.trim();
		this.maxSize = maxSize == null || maxSize == 0 ? DEFAULT_MAX_SIZE : maxSize;
	}

	@Override
	public ReadFileSource copy() {
		return ReadFileSource.builder()
			.type(type)
			.key(key)
			.forceSerialization(forceSerialization)
			.continueOnFailure(continueOnFailure)
			.computes(getComputes() != null ? new ArrayList<>(getComputes()) : null)
			.executeForEachEntryOf(executeForEachEntryOf != null ? executeForEachEntryOf.copy() : null)
			.path(path)
			.log(log)
			.encoding(encoding)
			.maxSize(maxSize)
			.build();
	}

	@Override
	public void update(final UnaryOperator<String> updater) {
		path = updater.apply(path);
		encoding = updater.apply(encoding);
	}

	@Override
	public ContentType getOutputContentType() {
		return ContentType.TEXT;
	}

	@Override
	public String toString() {
		final StringJoiner stringJoiner = new StringJoiner(NEW_LINE);
		stringJoiner.add(super.toString());
		addNonNull(stringJoiner, "- path=", path);
		addNonNull(stringJoiner, "- log=", log);
		addNonNull(stringJoiner, "- encoding=", encoding);
		addNonNull(stringJoiner, "- maxSize=", maxSize);
		return stringJoiner.toString();
	}

	/**
	 * @return {@code true} with <code>log: true</code>: each poll only returns the lines added since the previous one
	 */
	@Override
	public boolean isIncremental() {
		return log;
	}

	/**
	 * @return {@code true}: the content of a file is logged only with <code>logFileSourceDetails</code>
	 */
	@Override
	public boolean isResultLoggedOnDemand() {
		return true;
	}

	@Override
	public SourceResult accept(final ISourceProcessor sourceProcessor) {
		return sourceProcessor.process(this);
	}
}
