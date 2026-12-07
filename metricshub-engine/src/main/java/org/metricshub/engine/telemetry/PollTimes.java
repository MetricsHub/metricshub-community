package org.metricshub.engine.telemetry;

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

/**
 * The strategy times of the polls of an incremental source, in milliseconds. A poll is a strategy time: the entries of
 * an <code>executeForEachEntryOf</code> and the instances of a mono-instance collect that read the source at the same
 * strategy time make one poll.
 *
 * @param first    The first poll: a readFile file without cursor then starts at its end
 * @param previous The poll before the current one, null during the first poll
 * @param current  The current poll
 */
public record PollTimes(long first, Long previous, long current) {
	/**
	 * The poll times once a poll at the given time begins.
	 *
	 * @param polls The poll times so far, null before the first poll
	 * @param time  The strategy time of the poll
	 * @return the poll times, unchanged when the poll already began
	 */
	public static PollTimes begin(final PollTimes polls, final long time) {
		if (polls == null) {
			return new PollTimes(time, null, time);
		}
		return polls.current == time ? polls : new PollTimes(polls.first, polls.current, time);
	}

	/**
	 * @return whether the current poll is the first one
	 */
	public boolean isFirst() {
		return first == current;
	}
}
