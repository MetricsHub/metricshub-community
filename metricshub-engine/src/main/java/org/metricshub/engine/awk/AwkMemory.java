package org.metricshub.engine.awk;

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

import io.jawk.backend.AVM;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.UncheckedIOException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

/**
 * The global variables that a <code>persistent</code> AWK script (an awk source, an awk compute, the prepare script
 * of a mapping) keeps from one successful run to the next, for one host, one connector and one script location
 * (see {@link org.metricshub.engine.telemetry.ConnectorNamespace#getAwkMemory(String, String, String)}).
 * <p>
 * The globals are kept serialized in the run state of the connector: a deep copy, which no run changes. Jawk's
 * snapshot is shallow, an array is the one the run goes on changing. Each run that succeeds replaces the bytes with
 * new ones, so that a rollback of the run state puts back the bytes before the poll only when no later run replaced
 * them.
 * <p>
 * The variables the engine injects (the <code>variables</code> of the script, the sources it reads, the connector
 * values) are never stored, and never restored: they are given again on every run, a source is not held between two
 * polls, and the type of a global never conflicts with the value injected under its name.
 */
public final class AwkMemory {

	/**
	 * Serializes the runs on this memory: the entries of an <code>executeForEachEntryOf</code> may run in parallel.
	 */
	private final ReentrantLock lock = new ReentrantLock();

	/**
	 * The run state of the connector, where the serialized globals of the last run that succeeded are kept.
	 */
	private final Map<String, Object> runState;

	/**
	 * The key of the globals in the run state.
	 */
	private final String key;

	/**
	 * Creates the memory of a script, whose globals are kept in the given run state under the given key.
	 *
	 * @param runState the run state of the connector
	 * @param key      the key of the globals in the run state
	 */
	public AwkMemory(final Map<String, Object> runState, final String key) {
		this.runState = runState;
		this.key = key;
	}

	/**
	 * Locks this memory for a run, until {@link #unlock()}.
	 *
	 * @throws InterruptedException when the thread is interrupted while it waits: the job is cut short
	 */
	void lockInterruptibly() throws InterruptedException {
		lock.lockInterruptibly();
	}

	/**
	 * Unlocks this memory at the end of a run.
	 */
	void unlock() {
		lock.unlock();
	}

	/**
	 * Gives the AVM the globals of the last run that succeeded, those the engine injects excepted.
	 *
	 * @param avm      a new AVM, which runs the script next
	 * @param injected the names of the variables the engine injects in this run
	 */
	public void restore(final AVM avm, final Set<String> injected) {
		if (!(runState.get(key) instanceof byte[] bytes)) {
			return;
		}
		final Map<String, Object> snapshot = deserialize(bytes);
		snapshot.keySet().removeAll(injected);
		avm.restorePersistentMemory(snapshot);
	}

	/**
	 * Keeps the globals that the AVM has after a run that succeeded, those the engine injects excepted.
	 *
	 * @param avm      the AVM that ran the script
	 * @param injected the names of the variables the engine injected in this run
	 */
	public void store(final AVM avm, final Set<String> injected) {
		final Map<String, Object> snapshot = avm.snapshotPersistentMemory();
		snapshot.keySet().removeAll(injected);
		// ponytail: the whole state is serialized on every run, and its size is the script's business (it deletes the
		// keys that are gone); keep a live AVM per script, with copy-on-rollback, if large states make it measurable
		runState.put(key, serialize(snapshot));
	}

	private static byte[] serialize(final Map<String, Object> snapshot) {
		final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
			out.writeObject(snapshot);
		} catch (IOException e) {
			throw new UncheckedIOException("Cannot keep the AWK globals: " + e.getMessage(), e);
		}
		return bytes.toByteArray();
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> deserialize(final byte[] bytes) {
		try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes))) {
			return (Map<String, Object>) in.readObject();
		} catch (IOException | ClassNotFoundException e) {
			throw new IllegalStateException("Cannot read the AWK globals: " + e.getMessage(), e);
		}
	}
}
