package org.metricshub.engine.strategy.source.file;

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

import org.metricshub.engine.common.helpers.FileHelper.PathPattern;

/**
 * What {@link FileTransport#list} looks for: the regular files that match a path pattern.
 *
 * @param pattern       The path pattern; <code>*</code> and <code>?</code> match within one segment
 * @param recursive     Whether the last segment is matched in the directories below too, without descending into
 *                      links, junctions or reparse points
 * @param maxDepth      With <code>recursive</code>, the depth of the deepest file, 1 being the files of the directory
 *                      the last segment is matched in
 * @param modifiedSince Only the files modified at or after this time, in seconds since the epoch; null for all
 */
public record FileQuery(PathPattern pattern, boolean recursive, int maxDepth, Long modifiedSince) {}
