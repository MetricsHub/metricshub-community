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
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.StringJoiner;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import org.metricshub.engine.connector.deserializer.custom.BooleanDeserializer;
import org.metricshub.engine.connector.deserializer.custom.LinkedHashSetDeserializer;
import org.metricshub.engine.connector.model.common.ExecuteForEachEntryOf;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Compute;
import org.metricshub.engine.deserialization.TimeDeserializer;

/**
 * A source that lists the regular files matching path patterns, one row per file, sorted by path: path, name, size,
 * lastModified, lastAccessed, creationTime (times in seconds since the epoch) and readOnly. An empty cell means that
 * the transport cannot tell.
 */
@Data
@NoArgsConstructor
@EqualsAndHashCode(callSuper = true)
public class ListFilesSource extends Source {

	private static final long serialVersionUID = 1L;

	/**
	 * Default depth of the files found with {@link #recursive}.
	 */
	public static final int DEFAULT_MAX_DEPTH = 5;

	/**
	 * The value of {@link #modifiedSince} for <code>modifiedSince: lastPoll</code>: only the files modified since the
	 * previous poll of the source.
	 */
	public static final long LAST_POLL = -1L;

	/**
	 * The absolute path patterns (a YAML list or a comma-separated string). <code>*</code> and <code>?</code> match
	 * within one segment, in any segment.
	 */
	@JsonSetter(nulls = SKIP)
	@JsonDeserialize(using = LinkedHashSetDeserializer.class)
	private Set<String> path = new LinkedHashSet<>();

	/**
	 * Whether the last segment of a pattern also matches the files of the directories below, up to {@link #maxDepth}.
	 */
	@JsonDeserialize(using = BooleanDeserializer.class)
	private boolean recursive;

	/**
	 * With {@link #recursive}, the depth of the deepest file: 1 for the files of the directory itself.
	 */
	private int maxDepth = DEFAULT_MAX_DEPTH;

	/**
	 * Only the files modified since this duration before now (collector clock), in seconds, or since the previous poll
	 * with {@link #LAST_POLL}; null for all files.
	 */
	@JsonDeserialize(using = ModifiedSinceDeserializer.class)
	private Long modifiedSince;

	/**
	 * Creates a listFiles source.
	 *
	 * @param type                  the source type
	 * @param computes              the computes
	 * @param forceSerialization    whether to force serialization
	 * @param continueOnFailure     whether a failure of the source lets its job go on
	 * @param keyColumns            the columns that key the table of the source in AWK, 1-based
	 * @param path                  the path patterns
	 * @param recursive             whether the last segment is matched in the directories below too
	 * @param maxDepth              the depth of the deepest file with recursive; 0 or less for the default
	 * @param modifiedSince         only the files modified since this duration, in seconds, or since the previous poll
	 *                              with {@link #LAST_POLL}; null or 0 for all files
	 * @param key                   the source key
	 * @param executeForEachEntryOf the execute-for-each-entry-of information
	 */
	@Builder
	public ListFilesSource(
		@JsonProperty("type") String type,
		@JsonProperty("computes") List<Compute> computes,
		@JsonProperty("forceSerialization") boolean forceSerialization,
		@JsonProperty("continueOnFailure") boolean continueOnFailure,
		@JsonProperty("keyColumns") List<Integer> keyColumns,
		@JsonProperty("path") Set<String> path,
		@JsonProperty("recursive") Boolean recursive,
		@JsonProperty("maxDepth") Integer maxDepth,
		@JsonProperty("modifiedSince") Long modifiedSince,
		@JsonProperty("key") String key,
		@JsonProperty("executeForEachEntryOf") ExecuteForEachEntryOf executeForEachEntryOf
	) {
		super(type, computes, forceSerialization, continueOnFailure, keyColumns, key, executeForEachEntryOf);
		this.path = path != null ? path : new LinkedHashSet<>();
		this.recursive = Boolean.TRUE.equals(recursive);
		this.maxDepth = maxDepth != null && maxDepth > 0 ? maxDepth : DEFAULT_MAX_DEPTH;
		this.modifiedSince = modifiedSince != null && (modifiedSince > 0 || modifiedSince == LAST_POLL)
			? modifiedSince
			: null;
	}

	@Override
	public ListFilesSource copy() {
		return ListFilesSource.builder()
			.type(type)
			.key(key)
			.forceSerialization(forceSerialization)
			.continueOnFailure(continueOnFailure)
			.keyColumns(keyColumns)
			.computes(getComputes() != null ? new ArrayList<>(getComputes()) : null)
			.executeForEachEntryOf(executeForEachEntryOf != null ? executeForEachEntryOf.copy() : null)
			.path(new LinkedHashSet<>(path))
			.recursive(recursive)
			.maxDepth(maxDepth)
			.modifiedSince(modifiedSince)
			.build();
	}

	@Override
	public void update(final UnaryOperator<String> updater) {
		path = path.stream().map(updater).collect(Collectors.toCollection(LinkedHashSet::new));
	}

	@Override
	public String toString() {
		final StringJoiner stringJoiner = new StringJoiner(NEW_LINE);
		stringJoiner.add(super.toString());
		addNonNull(stringJoiner, "- path=", path);
		addNonNull(stringJoiner, "- recursive=", recursive);
		addNonNull(stringJoiner, "- maxDepth=", maxDepth);
		addNonNull(stringJoiner, "- modifiedSince=", isModifiedSinceLastPoll() ? "lastPoll" : modifiedSince);
		return stringJoiner.toString();
	}

	/**
	 * @return whether only the files modified since the previous poll are listed (<code>modifiedSince: lastPoll</code>)
	 */
	public boolean isModifiedSinceLastPoll() {
		return modifiedSince != null && modifiedSince == LAST_POLL;
	}

	/**
	 * @return {@code true} with <code>modifiedSince: lastPoll</code>: each poll only lists the files modified since the
	 *         previous one
	 */
	@Override
	public boolean isIncremental() {
		return isModifiedSinceLastPoll();
	}

	/**
	 * Reads <code>modifiedSince</code>: <code>lastPoll</code> (case-insensitive) as {@link #LAST_POLL}, a duration
	 * otherwise.
	 */
	public static class ModifiedSinceDeserializer extends TimeDeserializer {

		@Override
		public Long deserialize(final JsonParser parser, final DeserializationContext ctxt) throws IOException {
			return parser != null && "lastPoll".equalsIgnoreCase(parser.getValueAsString())
				? LAST_POLL
				: super.deserialize(parser, ctxt);
		}
	}
}
