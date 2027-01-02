package org.metricshub.engine.awk;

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

import io.jawk.ext.AbstractExtension;
import io.jawk.ext.annotations.JawkFunction;
import io.jawk.ext.annotations.JawkOptional;
import io.jawk.jrt.GawkBool;
import io.jawk.jrt.JRT;
import java.math.BigDecimal;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.metricshub.engine.common.helpers.state.DuplexMode;
import org.metricshub.engine.common.helpers.state.IState;
import org.metricshub.engine.common.helpers.state.IntrusionStatus;
import org.metricshub.engine.common.helpers.state.LinkStatus;
import org.metricshub.engine.common.helpers.state.NeedsCleaning;
import org.metricshub.engine.common.helpers.state.PredictedFailure;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.common.TranslationTable;
import org.metricshub.engine.strategy.utils.MappingFunctions;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.TelemetryManager;

/**
 * The functions of the mapping expressions (a mapping value that starts with <code>=</code>), with the context of the
 * evaluation that calls them: the host, the collect time, the monitor and the key computed. A function that cannot
 * answer throws {@link NoValue}: the whole value is left out.
 * <p>
 * One instance per evaluator, which calls {@link #prepare(Monitor, String)} before each value. The instances without
 * context only compile expressions.
 */
public class MappingExtensionForJawk extends AbstractExtension {

	/**
	 * The key of the translation of the values that a translation table does not have
	 */
	private static final String DEFAULT_TRANSLATION = "default";

	private final TelemetryManager telemetryManager;
	private final String hostname;
	private final long collectTime;
	private final Connector connector;

	private Monitor monitor;
	private String key;
	private final Set<String> stateIds = new HashSet<>();

	/**
	 * A prototype that compiles expressions: no context, never called.
	 */
	public MappingExtensionForJawk() {
		this(null, null, 0L, null);
	}

	/**
	 * The extension of one evaluator: the host and the collect time of the table it evaluates.
	 *
	 * @param telemetryManager The host
	 * @param hostname         The host name, for the logs
	 * @param collectTime      The collect time, in milliseconds
	 * @param connector        The connector, whose translation tables <code>translate()</code> reads, or
	 *                         <code>null</code>
	 */
	public MappingExtensionForJawk(
		final TelemetryManager telemetryManager,
		final String hostname,
		final long collectTime,
		final Connector connector
	) {
		this.connector = connector;
		this.telemetryManager = telemetryManager;
		this.hostname = hostname;
		this.collectTime = collectTime;
	}

	/**
	 * Sets the context of the next evaluation, and resets the ids of the state calls.
	 *
	 * @param monitor The monitor of a metric, <code>null</code> in the other sections: the functions that read or
	 *                write the monitor have no value there
	 * @param key     The key computed
	 */
	public void prepare(final Monitor monitor, final String key) {
		this.monitor = monitor;
		this.key = key;
		this.stateIds.clear();
	}

	@Override
	public String getExtensionName() {
		return "MetricsHub mapping";
	}

	/**
	 * Converts megabits to bits.
	 *
	 * @param value A number
	 * @return the value in bits
	 */
	@JawkFunction("megaBit2Bit")
	public Double megaBit2Bit(final Object value) {
		return num(value) * MappingFunctions.MEGABIT_2_BIT_FACTOR;
	}

	/**
	 * Converts megabits to bytes.
	 *
	 * @param value A number
	 * @return the value in bytes
	 */
	@JawkFunction("megaBit2Byte")
	public Double megaBit2Byte(final Object value) {
		return num(value) * MappingFunctions.MEGABIT_2_BYTE_FACTOR;
	}

	/**
	 * Converts a percentage to a ratio.
	 *
	 * @param value A number
	 * @return the ratio
	 */
	@JawkFunction("percent2Ratio")
	public Double percent2Ratio(final Object value) {
		return num(value) * MappingFunctions.PERCENT_2_RATIO_FACTOR;
	}

	/**
	 * Converts megahertz to hertz.
	 *
	 * @param value A number
	 * @return the value in hertz
	 */
	@JawkFunction("megaHertz2Hertz")
	public Double megaHertz2Hertz(final Object value) {
		return num(value) * MappingFunctions.MEGAHERTZ_2_HERTZ_FACTOR;
	}

	/**
	 * Converts mebibytes to bytes.
	 *
	 * @param value A number
	 * @return the value in bytes
	 */
	@JawkFunction("mebiByte2Byte")
	public Double mebiByte2Byte(final Object value) {
		return num(value) * MappingFunctions.MEBIBYTE_2_BYTE_FACTOR;
	}

	/**
	 * Converts millivolts to volts.
	 *
	 * @param value A number
	 * @return the value in volts
	 */
	@JawkFunction("milliVolt2Volt")
	public Double milliVolt2Volt(final Object value) {
		return num(value) * MappingFunctions.MILLIVOLT_2_VOLT_FACTOR;
	}

	/**
	 * The <code>boolean()</code> function.
	 *
	 * @param value A text
	 * @return 1 for <code>1</code> or <code>true</code> in any case, else 0
	 */
	@JawkFunction("boolean")
	public Long toBoolean(final Object value) {
		return MappingFunctions.isTrue(textOf(value)) ? 1L : 0L;
	}

	/**
	 * Translates a value with a translation table of the connector, as the <code>translate</code> compute does: the
	 * keys of the table are not case-sensitive, and its <code>default</code> is the translation of any other value. A
	 * boolean of an object is looked up as <code>true</code> or <code>false</code>, then as <code>1</code> or
	 * <code>0</code>.
	 *
	 * @param table The name of the translation table
	 * @param value The value
	 * @return its translation. No value when the table has neither the value nor a <code>default</code>, or when the
	 *         connector has no such table
	 */
	@JawkFunction("translate")
	public String translate(final Object table, final Object value) {
		final TranslationTable translationTable = connector == null || connector.getTranslations() == null
			? null
			: connector.getTranslations().get(textOf(table));
		if (translationTable == null || translationTable.getTranslations() == null) {
			throw NoValue.NO_TRANSLATION_TABLE;
		}
		final Map<String, String> translations = translationTable.getTranslations();
		String translation = value instanceof GawkBool bool
			? translations.get(Boolean.toString(bool.booleanValue()))
			: null;
		if (translation == null) {
			translation = translations.get(textOf(value).toLowerCase());
		}
		if (translation == null) {
			translation = translations.get(DEFAULT_TRANSLATION);
		}
		if (translation == null) {
			throw NoValue.NO_TRANSLATION;
		}
		return translation;
	}

	/**
	 * Converts a legacy intrusion status.
	 *
	 * @param value A state
	 * @return its numeric value
	 */
	@JawkFunction("legacyIntrusionStatus")
	public Long legacyIntrusionStatus(final Object value) {
		return state(IntrusionStatus.interpret(textOf(value)));
	}

	/**
	 * Converts a legacy predicted failure.
	 *
	 * @param value A state
	 * @return its numeric value
	 */
	@JawkFunction("legacyPredictedFailure")
	public Long legacyPredictedFailure(final Object value) {
		return state(PredictedFailure.interpret(textOf(value)));
	}

	/**
	 * Converts a legacy needs cleaning state.
	 *
	 * @param value A state
	 * @return its numeric value
	 */
	@JawkFunction("legacyNeedsCleaning")
	public Long legacyNeedsCleaning(final Object value) {
		return state(NeedsCleaning.interpret(textOf(value)));
	}

	/**
	 * Converts a legacy link status.
	 *
	 * @param value A state
	 * @return its numeric value
	 */
	@JawkFunction("legacyLinkStatus")
	public Long legacyLinkStatus(final Object value) {
		return state(LinkStatus.interpret(textOf(value)));
	}

	/**
	 * Converts a legacy duplex mode.
	 *
	 * @param value A state
	 * @return its numeric value
	 */
	@JawkFunction("legacyFullDuplex")
	public Long legacyFullDuplex(final Object value) {
		return state(DuplexMode.interpret(textOf(value)));
	}

	/**
	 * The attribute of the first monitor of a type whose attribute matches a value.
	 *
	 * @param type     The monitor type
	 * @param returned The attribute to return
	 * @param matched  The attribute to match
	 * @param value    The value it must have
	 * @return the attribute
	 */
	@JawkFunction("lookup")
	public String lookup(final Object type, final Object returned, final Object matched, final Object value) {
		final String typeText = textOf(type);
		final String returnedText = textOf(returned);
		final String matchedText = textOf(matched);
		final String valueText = textOf(value);
		if (typeText.isEmpty() || returnedText.isEmpty() || matchedText.isEmpty() || valueText.isEmpty()) {
			throw NoValue.EMPTY_ARGUMENT;
		}
		final Monitor found = MappingFunctions.findMonitor(
			telemetryManager.findMonitorsByType(typeText),
			matchedText,
			valueText
		);
		final String result = found == null ? null : found.getAttributes().get(returnedText);
		if (result == null || result.isEmpty()) {
			throw NoValue.NO_MATCH;
		}
		return result;
	}

	/**
	 * The status of a LED state, from the attributes of the monitor.
	 *
	 * @param value The LED state
	 * @return the lowercased status
	 */
	@JawkFunction("legacyLedStatus")
	public String legacyLedStatus(final Object value) {
		final String status = MappingFunctions.ledStatus(requireMonitor().getAttributes(), textOf(value));
		if (status == null || status.isEmpty()) {
			throw NoValue.UNKNOWN_STATE;
		}
		return status;
	}

	/**
	 * The rate of a counter, kept in <code>__&lt;id&gt;.rate_from</code>.
	 *
	 * @param value The counter
	 * @param id    The id of the counter, the key computed when omitted
	 * @return the increase per second since the previous collect
	 */
	@JawkFunction("rate")
	public Double rate(final Object value, @JawkOptional final Object id) {
		final Monitor current = requireMonitor();
		final String stateId = stateId("rate", id);
		final Double result = MappingFunctions.rate(
			current,
			stateId,
			num(value),
			collectTime,
			hostname,
			telemetryManager.getConnectorStore()
		);
		if (result == null) {
			throw NoValue.NO_RESULT_YET;
		}
		return result;
	}

	/**
	 * A counter made from a rate, kept in <code>__&lt;id&gt;.fake_counter</code>.
	 *
	 * @param value The rate
	 * @param id    The id of the counter, the key computed when omitted
	 * @return the counter
	 */
	@JawkFunction("fakeCounter")
	public Double fakeCounter(final Object value, @JawkOptional final Object id) {
		final Monitor current = requireMonitor();
		final String stateId = stateId("fakeCounter", id);
		final Double result = MappingFunctions.fakeCounterTotal(
			current,
			stateId,
			num(value),
			collectTime,
			hostname,
			telemetryManager.getConnectorStore()
		);
		if (result == null) {
			throw NoValue.NO_RESULT_YET;
		}
		return result;
	}

	/**
	 * A total made from deltas, kept in <code>__&lt;id&gt;.accumulate</code>.
	 *
	 * @param value The delta
	 * @param id    The id of the total, the key computed when omitted
	 * @return the delta plus the previous total
	 */
	@JawkFunction("accumulate")
	public Double accumulate(final Object value, @JawkOptional final Object id) {
		final Monitor current = requireMonitor();
		final String stateId = stateId("accumulate", id);
		return MappingFunctions.accumulateTotal(
			current,
			stateId,
			num(value),
			collectTime,
			hostname,
			telemetryManager.getConnectorStore()
		);
	}

	/**
	 * A number argument, with the strict grammar of the arithmetic of the expression.
	 *
	 * @param value The argument
	 * @return its finite value
	 */
	private static double num(final Object value) {
		if (!JRT.isNumber(value)) {
			throw NoValue.NOT_A_NUMBER;
		}
		final double number = JRT.toDouble(value);
		if (!Double.isFinite(number)) {
			throw NoValue.NOT_A_NUMBER;
		}
		return number;
	}

	private static Long state(final Optional<? extends IState> state) {
		return state.map(s -> (long) s.getNumericValue()).orElseThrow(() -> NoValue.UNKNOWN_STATE);
	}

	private Monitor requireMonitor() {
		if (monitor == null) {
			throw NoValue.NO_MONITOR;
		}
		return monitor;
	}

	/**
	 * The id of a state call: the given id, or the key computed. A second call of the function with the same id in
	 * this evaluation is refused.
	 *
	 * @param function The function called
	 * @param id       The id argument, <code>null</code> when omitted
	 * @return the id
	 */
	private String stateId(final String function, final Object id) {
		final String stateId = id == null ? key : String.valueOf(id);
		if (!stateIds.add(function + ':' + stateId)) {
			throw NoValue.SECOND_STATE_CALL;
		}
		return stateId;
	}

	/**
	 * Thrown by a function that cannot answer: the evaluator leaves the whole value out. Stackless, immutable,
	 * shared: its message is a constant reason, never data.
	 */
	public static final class NoValue extends RuntimeException {

		private static final long serialVersionUID = 1L;

		/**
		 * An argument is not a number
		 */
		public static final NoValue NOT_A_NUMBER = new NoValue("an argument is not a number");

		/**
		 * The state is not known
		 */
		public static final NoValue UNKNOWN_STATE = new NoValue("the state is not known");

		/**
		 * No monitor matches
		 */
		public static final NoValue NO_MATCH = new NoValue("no monitor matches");

		/**
		 * An argument is empty
		 */
		public static final NoValue EMPTY_ARGUMENT = new NoValue("an argument is empty");

		/**
		 * No result yet
		 */
		public static final NoValue NO_RESULT_YET = new NoValue(
			"no result: first collect, counter reset or no elapsed time"
		);

		/**
		 * The function needs the monitor
		 */
		public static final NoValue NO_MONITOR = new NoValue("the function needs the monitor");

		/**
		 * A second call of a function that keeps a state
		 */
		public static final NoValue SECOND_STATE_CALL = new NoValue(
			"a second call of a function that keeps a state, with the same id"
		);

		/**
		 * The connector has no such translation table
		 */
		public static final NoValue NO_TRANSLATION_TABLE = new NoValue("the connector has no such translation table");

		/**
		 * The translation table has neither the value nor a default
		 */
		public static final NoValue NO_TRANSLATION = new NoValue(
			"the translation table has neither the value nor a default"
		);

		private NoValue(final String reason) {
			super(reason, null, false, false);
		}
	}

	/**
	 * The text of an argument: a number of an object keeps the digits of the document, as in the AWK code.
	 */
	private String textOf(final Object value) {
		return value instanceof BigDecimal number ? MappingExpression.numberText(number) : toAwkString(value);
	}
}
