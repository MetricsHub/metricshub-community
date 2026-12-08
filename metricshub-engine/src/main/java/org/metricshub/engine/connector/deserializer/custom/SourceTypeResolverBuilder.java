package org.metricshub.engine.connector.deserializer.custom;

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

import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.databind.DatabindContext;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.cfg.MapperConfig;
import com.fasterxml.jackson.databind.exc.InvalidTypeIdException;
import com.fasterxml.jackson.databind.jsontype.NamedType;
import com.fasterxml.jackson.databind.jsontype.PolymorphicTypeValidator;
import com.fasterxml.jackson.databind.jsontype.TypeIdResolver;
import com.fasterxml.jackson.databind.jsontype.impl.StdTypeResolverBuilder;
import java.io.IOException;
import java.util.Collection;
import org.metricshub.engine.connector.model.monitor.task.source.Source;

/**
 * Type resolver of {@link Source}: a source whose {@code type} is unknown fails with a message naming the type, even
 * with a mapper that disables {@code FAIL_ON_INVALID_SUBTYPE} (where Jackson would read the source as {@code null}).
 * The removed {@code type: file} names its replacements.
 */
public class SourceTypeResolverBuilder extends StdTypeResolverBuilder {

	@Override
	protected TypeIdResolver idResolver(
		final MapperConfig<?> config,
		final JavaType baseType,
		final PolymorphicTypeValidator subtypeValidator,
		final Collection<NamedType> subtypes,
		final boolean forSer,
		final boolean forDeser
	) {
		final TypeIdResolver resolver = super.idResolver(config, baseType, subtypeValidator, subtypes, forSer, forDeser);
		return new TypeIdResolver() {
			@Override
			public void init(final JavaType type) {
				resolver.init(type);
			}

			@Override
			public String idFromValue(final Object value) {
				return resolver.idFromValue(value);
			}

			@Override
			public String idFromValueAndType(final Object value, final Class<?> suggestedType) {
				return resolver.idFromValueAndType(value, suggestedType);
			}

			@Override
			public String idFromBaseType() {
				return resolver.idFromBaseType();
			}

			@Override
			public JavaType typeFromId(final DatabindContext context, final String id) throws IOException {
				final JavaType type = resolver.typeFromId(context, id);
				if (type != null || !(context instanceof DeserializationContext deserializationContext)) {
					return type;
				}
				final String message = "file".equalsIgnoreCase(id)
					? "The source type 'file' was removed: use 'listFiles' to list files and 'readFile' to read one."
					: "Unknown source type '%s'. Known source types: %s".formatted(id, resolver.getDescForKnownTypeIds());
				throw InvalidTypeIdException.from(deserializationContext.getParser(), message, baseType, id);
			}

			@Override
			public String getDescForKnownTypeIds() {
				return resolver.getDescForKnownTypeIds();
			}

			@Override
			public JsonTypeInfo.Id getMechanism() {
				return resolver.getMechanism();
			}
		};
	}
}
