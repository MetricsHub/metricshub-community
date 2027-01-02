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
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.metricshub.engine.awk.MappingExpression.Kind;
import org.metricshub.engine.common.helpers.ObjectHelper;
import org.metricshub.engine.common.helpers.ObjectPath.Entry;

/**
 * The AWK variables of the entry that a mapping (<code>forEachEntryOf</code>), a source (<code>forEach</code>) or a
 * <code>toMap</code> is at:
 * <ul>
 * <li>the entry itself, under the name that <code>entryAs</code> gives: <code>disk["serialNumber"]</code>;</li>
 * <li>{@link #ENTRY_KEY}: its name in the map that holds it, or its index in its list, from 0;</li>
 * <li>{@link #ENTRY_PATH}: where it is in the document, such as <code>/nodes[0]/disks[1]</code>: the first column of
 * <code>json2Table</code>;</li>
 * <li>{@link #PARENTS}: what holds it, <code>parents[0]</code> being the closest. A parent does not have the member
 * that leads to the entries.</li>
 * </ul>
 * They hide a source, a connector variable or a constant of the same name. An instance gives them to the AVM of one
 * evaluator, before each expression and for the names that it reads: Jawk copies the whole value of a variable. Not
 * thread-safe.
 */
public final class EntryVariables {

	/**
	 * The name or the index of the entry.
	 */
	public static final String ENTRY_KEY = "entryKey";

	/**
	 * The path of the entry.
	 */
	public static final String ENTRY_PATH = "entryPath";

	/**
	 * The maps that hold the entry.
	 */
	public static final String PARENTS = "parents";

	/**
	 * The variables of AWK and gawk, which have a meaning of their own.
	 */
	private static final Set<String> AWK_VARIABLES = Set.of(
		("ARGC ARGV ARGIND BINMODE CONVFMT ENVIRON ERRNO FIELDWIDTHS FILENAME FNR FPAT FS FUNCTAB IGNORECASE LINT NF NR OFMT " +
			"OFS ORS PREC PROCINFO RLENGTH ROUNDMODE RS RSTART RT SUBSEP SYMTAB TEXTDOMAIN").split(" ")
	);

	/**
	 * An expression that may test the presence of a member. Reading a missing member creates it, as always in AWK, so
	 * such an expression gets the entry as the document has it.
	 */
	private static final Pattern PRESENCE = Pattern.compile("\\b(in|length|isarray|typeof|asorti?)\\b");

	/**
	 * An expression that may change a variable or a member: the next ones get the value of the document again.
	 */
	private static final Pattern CHANGE = Pattern.compile(
		"\\b(g?sub|delete|split|patsplit|match|asorti?|getline)\\b|\\+\\+|--|(?<![=!<>])=(?!=)"
	);

	/**
	 * A text, or a regular expression where no division can be: their words are not AWK code.
	 */
	private static final Pattern LITERAL = Pattern.compile(
		"\"(?:\\\\.|[^\"\\\\])*\"|(?<=[~(,!&|?:]\\s{0,9})/(?:\\\\.|\\[(?:\\\\.|[^]\\\\])*]|[^/\\\\])*/"
	);

	/**
	 * The parent that an expression reads: none for a use of <code>parents</code> without the index of one.
	 */
	private static final Pattern PARENT = Pattern.compile("\\b" + PARENTS + "\\b(?:\\s*\\[\\s*(\\d{1,4})\\s*\\])?");

	private static final Map<String, Object> NO_MEMBER = Map.of();

	private final String entryAs;
	private final AVM avm;
	private final Map<String, Object> bound = new HashMap<>();
	private final Set<String> read = new HashSet<>();
	private final Set<String> known = new HashSet<>();
	private final Map<String, Use> uses = new HashMap<>();
	private Entry entry;

	/**
	 * The parents that the AVM has, and their copies in the AVM.
	 */
	private List<?> parents = List.of();
	private List<Object> parentCopies = List.of();

	/**
	 * The parents that an expression read: their copies may have members that the document does not.
	 */
	private final Set<Object> readParents = Collections.newSetFromMap(new IdentityHashMap<>());

	/**
	 * What an expression does with the variables that it names.
	 *
	 * @param presence Whether it may test the presence of a member
	 * @param change   Whether it may change a value
	 * @param parents  The indexes of the parents that it reads, <code>null</code> for any of them
	 */
	private record Use(boolean presence, boolean change, Set<Integer> parents) {
		static Use of(final String body) {
			// A character that no AWK code has, in place of each
			final String code = LITERAL.matcher(body).replaceAll("@");
			// A quote that is left opens or ends no text that this class can tell: the expression may do anything
			final boolean unknown = code.indexOf('"') >= 0;
			Set<Integer> indexes = new HashSet<>();
			final Matcher matcher = PARENT.matcher(code);
			while (matcher.find() && indexes != null) {
				if (matcher.group(1) == null) {
					indexes = null;
				} else {
					indexes.add(Integer.valueOf(matcher.group(1)));
				}
			}
			return new Use(
				unknown || PRESENCE.matcher(code).find(),
				unknown || CHANGE.matcher(code).find(),
				unknown ? null : indexes
			);
		}

		boolean reads(final int parent) {
			return parents == null || parents.contains(parent);
		}

		/**
		 * Whether it may read a parent that the entry does not have: the array has it afterwards.
		 */
		boolean readsBeyond(final int size) {
			return parents == null || parents.stream().anyMatch(index -> index >= size);
		}
	}

	/**
	 * The variables of the entries that one AVM evaluates expressions on.
	 *
	 * @param entryAs The name of the entry
	 * @param avm     The AVM
	 */
	public EntryVariables(final String entryAs, final AVM avm) {
		this.entryAs = entryAs;
		this.avm = avm;
	}

	/**
	 * Whether a name is the one of a variable of the entry.
	 *
	 * @param entryAs The name of the entry
	 * @param name    The name
	 * @return <code>true</code> for the entry, its key, its path and its parents
	 */
	public static boolean isEntryName(final String entryAs, final String name) {
		return name.equals(entryAs) || ENTRY_KEY.equals(name) || ENTRY_PATH.equals(name) || PARENTS.equals(name);
	}

	/**
	 * Whether a name cannot be given to the entry: it is the one of another variable of the entry, or of AWK.
	 *
	 * @param name The name
	 * @return <code>true</code> for the key, the path and the parents, and for a variable such as <code>NR</code>
	 */
	public static boolean isReserved(final String name) {
		return isEntryName(null, name) || AWK_VARIABLES.contains(name);
	}

	/**
	 * The variables of an entry, by name: for a script, which has an AVM of its own.
	 *
	 * @param entryAs The name of the entry
	 * @param entry   The entry
	 * @return the variables
	 */
	public static Map<String, Object> of(final String entryAs, final Entry entry) {
		final Map<String, Object> variables = new LinkedHashMap<>();
		variables.put(ENTRY_KEY, entry.key());
		variables.put(ENTRY_PATH, entry.path());
		variables.put(PARENTS, entry.parents());
		variables.put(entryAs, entry.value());
		return variables;
	}

	/**
	 * Goes to an entry.
	 *
	 * @param entry The entry that the next expressions read
	 */
	public void next(final Entry entry) {
		this.entry = entry;
		// The entries of a list have the same parents, which are then copied once
		final boolean sameParents = bound.containsKey(PARENTS) && bound.get(PARENTS) == entry.parents();
		bound.clear();
		read.clear();
		if (sameParents) {
			bound.put(PARENTS, entry.parents());
		} else if (!readParents.isEmpty()) {
			final Set<Object> shared = Collections.newSetFromMap(new IdentityHashMap<>());
			entry.parents().stream().filter(readParents::contains).forEach(shared::add);
			readParents.clear();
			readParents.addAll(shared);
		}
	}

	/**
	 * Gives the variables that an expression reads their values for the current entry. To be called before its
	 * evaluation, after {@link AVM#prepareForEval}.
	 *
	 * @param expression The expression
	 */
	public void prepare(final MappingExpression expression) {
		if (expression.getKind() != Kind.EVAL) {
			return;
		}
		final Use use = uses.computeIfAbsent(expression.getBody(), Use::of);
		for (final String name : expression.getReferencedNames()) {
			if (!isEntryName(entryAs, name)) {
				continue;
			}
			Object value = value(name);
			// A scalar where the expression reads an array, a list of objects that has a text among them for instance, is an
			// empty array: its members have no value
			if (
				!ObjectHelper.isContainer(value) &&
					Boolean.TRUE.equals(expression.getExpression().getGlobalVariableAarrayMap().get(name))
			) {
				value = NO_MEMBER;
			}
			final boolean ofParents = value == entry.parents() && PARENTS.equals(name);
			final boolean stale = use.presence() && (ofParents ? forgetReadParents(use) : read.contains(name));
			if (stale || !bound.containsKey(name) || bound.get(name) != value) {
				assign(name, value);
				bound.put(name, value);
			}
			if (ofParents) {
				for (int i = 0; i < entry.parents().size(); i++) {
					if (use.reads(i)) {
						readParents.add(entry.parents().get(i));
					}
				}
			} else {
				read.add(name);
			}
			if (use.change() || ofParents && use.readsBeyond(entry.parents().size())) {
				bound.remove(name);
			}
			if (use.change() && ofParents) {
				// The others have not changed, and the root may hold a lot more than the entries
				final List<Object> kept = new ArrayList<>(parents);
				for (int i = 0; i < kept.size(); i++) {
					if (use.reads(i)) {
						kept.set(i, null);
					}
				}
				parents = kept;
			}
		}
	}

	/**
	 * Leaves out of the parents that the AVM has those that the expression is about to read, and that another one read:
	 * they are copied again.
	 *
	 * @return whether there is one
	 */
	private boolean forgetReadParents(final Use use) {
		final List<Object> kept = new ArrayList<>(parents);
		final List<Map<String, Object>> values = entry.parents();
		boolean stale = false;
		for (int i = 0; i < values.size(); i++) {
			if (use.reads(i) && readParents.remove(values.get(i))) {
				stale = true;
				final Object parent = values.get(i);
				kept.replaceAll(had -> had == parent ? null : had);
			}
		}
		if (stale) {
			parents = kept;
		}
		return stale;
	}

	private Object value(final String name) {
		// The name given to the entry first, as in of()
		if (name.equals(entryAs)) {
			return entry.value();
		}
		return switch (name) {
			case ENTRY_KEY -> entry.key();
			case ENTRY_PATH -> entry.path();
			default -> entry.parents();
		};
	}

	private void assign(final String name, final Object value) {
		// Jawk keeps the type of a variable: an array stays one, unless the AVM forgets it
		if (known.add(name) || !ObjectHelper.isContainer(value) && avm.getVariable(name) instanceof Map) {
			forget(name);
		}
		if (value == entry.parents() && PARENTS.equals(name)) {
			assignParents();
		} else {
			avm.assignVariable(name, value);
		}
	}

	/**
	 * Makes a variable of the AVM one that has no value, and that takes a scalar as well as an array.
	 */
	private void forget(final String name) {
		final Map<String, Object> memory = avm.snapshotPersistentMemory();
		memory.put(name, "");
		avm.restorePersistentMemory(memory);
		// The connector values, which the AVM starts with, are not restored: what a script made of them is assigned again
		// ponytail: copies the sources among them, for each scalar that follows a container
		memory.keySet().removeAll(avm.snapshotPersistentMemory().keySet());
		memory.forEach(avm::assignVariable);
	}

	/**
	 * Assigns the parents. From one parent to the next, what holds them both is the same: its copy is kept, as it may
	 * hold a lot more than the entries.
	 */
	@SuppressWarnings("unchecked")
	private void assignParents() {
		final List<Map<String, Object>> values = entry.parents();
		final List<Object> changed = new ArrayList<>(values);
		// The last one is the root of the document
		final int shift = parents.size() - values.size();
		for (int i = 0; i < values.size(); i++) {
			if (i + shift >= 0 && parents.get(i + shift) == values.get(i)) {
				changed.set(i, NO_MEMBER);
			}
		}
		avm.assignVariable(PARENTS, changed);
		if (!(avm.getVariable(PARENTS) instanceof Map<?, ?> copy)) {
			avm.assignVariable(PARENTS, values);
			parents = List.of();
			return;
		}
		final List<Object> copies = new ArrayList<>(values.size());
		for (int i = 0; i < values.size(); i++) {
			if (changed.get(i) == NO_MEMBER) {
				((Map<Object, Object>) copy).put((long) i, parentCopies.get(i + shift));
			}
			copies.add(copy.get((long) i));
		}
		parents = values;
		parentCopies = copies;
	}
}
