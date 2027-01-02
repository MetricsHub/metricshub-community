package org.metricshub.engine.connector.model.monitor.task.source.compute;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Engine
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

import static org.metricshub.engine.common.helpers.MetricsHubConstants.NEW_LINE;
import static org.metricshub.engine.common.helpers.StringHelper.addNonNull;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.StringJoiner;
import java.util.function.UnaryOperator;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import org.metricshub.engine.common.helpers.ObjectHelper;
import org.metricshub.engine.connector.model.common.ContentType;

/**
 * Parses a JSON or XML text into an object, see {@link ObjectHelper}. A text that does not parse fails the source.
 */
@Data
@NoArgsConstructor
@EqualsAndHashCode(callSuper = true)
public class ToObject extends Compute {

	private static final long serialVersionUID = 1L;

	/**
	 * The format of the text, <code>null</code> to detect it: XML starts with <code>&lt;</code>.
	 */
	private ObjectHelper.Format from;

	/**
	 * Construct a new instance of ToObject.
	 *
	 * @param type The type of the computation task.
	 * @param from The format of the text, null to detect it.
	 */
	@Builder
	@JsonCreator
	public ToObject(@JsonProperty("type") String type, @JsonProperty("from") ObjectHelper.Format from) {
		super(type);
		this.from = from;
	}

	@Override
	public ContentType getInputContentType() {
		return ContentType.TEXT;
	}

	@Override
	public ContentType getOutputContentType() {
		return ContentType.OBJECT;
	}

	@Override
	public String toString() {
		final StringJoiner stringJoiner = new StringJoiner(NEW_LINE);
		stringJoiner.add(super.toString());
		addNonNull(stringJoiner, "- from=", from);
		return stringJoiner.toString();
	}

	@Override
	public ToObject copy() {
		return ToObject.builder().type(type).from(from).build();
	}

	@Override
	public void update(UnaryOperator<String> updater) {
		// Nothing to update
	}
}
