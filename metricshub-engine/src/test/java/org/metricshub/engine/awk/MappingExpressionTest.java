package org.metricshub.engine.awk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.jawk.intermediate.UninitializedObject;
import io.jawk.jrt.GawkBool;
import java.math.BigDecimal;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.awk.MappingExpression.Kind;

class MappingExpressionTest {

	private static void assertInvalid(final String value) {
		final MappingExpression expression = MappingExpression.of(value);
		assertEquals(Kind.INVALID, expression.getKind(), value);
		assertNotNull(expression.getError(), value);
	}

	@Test
	void isExpressionTestsTheFirstCharacter() {
		assertTrue(MappingExpression.isExpression("= $1"));
		assertTrue(MappingExpression.isExpression("=$1"));
		assertFalse(MappingExpression.isExpression(" = $1"));
		assertFalse(MappingExpression.isExpression("a=b"));
		assertFalse(MappingExpression.isExpression(""));
		assertFalse(MappingExpression.isExpression(null));
	}

	@Test
	void fieldFastPath() {
		final MappingExpression field = MappingExpression.of("= $3");
		assertEquals(Kind.FIELD, field.getKind());
		assertEquals(3, field.getFieldIndex());
		assertEquals(" $3", field.getBody());
		assertEquals(Kind.FIELD, MappingExpression.of("= $(3)").getKind());
		assertEquals(3, MappingExpression.of("= $(3)").getFieldIndex());
		assertEquals(Kind.FIELD, MappingExpression.of("=$3").getKind());
		assertEquals(Kind.EVAL, MappingExpression.of("= $0").getKind());
	}

	@Test
	void constantFastPath() {
		assertConstant("= \"enclosure\"", "enclosure");
		assertConstant("= 42", "42");
		assertConstant("= 2 * 3", "6");
		assertConstant("= 010", "10");
		assertConstant("= 1/3", "0.333333333333333");
		assertConstant("= \"\"", "");
	}

	private static void assertConstant(final String value, final String text) {
		final MappingExpression expression = MappingExpression.of(value);
		assertEquals(Kind.CONSTANT, expression.getKind(), value);
		assertEquals(text, expression.getConstantText(), value);
	}

	@Test
	void evalAndReferencedNames() {
		final MappingExpression product = MappingExpression.of("= $1 * BLOCK_SIZE * scale");
		assertEquals(Kind.EVAL, product.getKind());
		assertTrue(product.getReferencedNames().containsAll(Set.of("BLOCK_SIZE", "scale")));

		final MappingExpression split = MappingExpression.of("= split($1, a, \".\") ? a[1] : \"\"");
		assertEquals(Kind.EVAL, split.getKind());
		assertTrue(split.getReferencedNames().contains("a"));
	}

	@Test
	void trailingWhitespaceIsIgnored() {
		// The line feed a YAML block scalar (| or >) keeps
		final MappingExpression field = MappingExpression.of("= $1\n");
		assertEquals(Kind.FIELD, field.getKind());
		assertEquals(1, field.getFieldIndex());
		assertConstant("= \"x\"\n\n", "x");
		assertEquals(Kind.EVAL, MappingExpression.of("= rate($1)\n").getKind());
		assertEquals(Kind.EVAL, MappingExpression.of("= $1 / 10 \n").getKind());
		assertEquals(MappingExpression.of("=").getKind(), MappingExpression.of("=\n").getKind());
	}

	@Test
	void compileErrors() {
		assertInvalid("= $1 +");
		assertInvalid("= x = 5");
		assertInvalid("= foo($1)");
		assertInvalid("= megabit2bit($1)");
		assertInvalid("= megaBit2Bit($1, 2)");
		assertInvalid("= system(\"ls\")");
		// A reference is not AWK
		assertInvalid("= ${source::monitors.m.discovery.sources.x} \" a\"");
		// The power share is a rule of the hardware extension
		assertInvalid("= computePowerShareRatio($1)");
	}

	@Test
	void stateFunctionsAnyArithmetic() {
		// fakeCounter and accumulate keep their total under an id: any arithmetic around them
		for (final String value : new String[] {
			"= rate($1) * 8",
			"= fakeCounter($5) / 1000",
			"= fakeCounter($5, \"energy\") / 1000",
			"= $1 ? accumulate($2) : 0",
			"= fakeCounter(rate($5))",
			"= accumulate($1, \"in\") + accumulate($2, \"out\")" }) {
			assertEquals(Kind.EVAL, MappingExpression.of(value).getKind(), value);
		}
	}

	@Test
	void cacheKeyedByValue() {
		assertSame(MappingExpression.of("= $1 * 2"), MappingExpression.of("= $1 * 2"));
		assertSame(MappingExpression.of("= foo($1)"), MappingExpression.of("= foo($1)"));
	}

	@Test
	void toTextAsPrint() {
		assertNull(MappingExpression.toText(null));
		assertEquals("abc", MappingExpression.toText("abc"));
		assertEquals("125000000", MappingExpression.toText(125000000.0));
		assertEquals("7.10", MappingExpression.toText(new BigDecimal("7.10")));
		assertEquals("2.36666666666667", MappingExpression.toText(new BigDecimal("2.366666666666666666666666666666667")));
		assertEquals("1735689600.123456789", MappingExpression.toText(new BigDecimal("1735689600.123456789")));
		assertEquals("12345678901234567890", MappingExpression.toText(new BigDecimal("12345678901234567890")));
		assertEquals("0.5", MappingExpression.toText(0.5));
		assertEquals("12345678.9", MappingExpression.toText(12345678.9));
		assertEquals("1e-05", MappingExpression.toText(1.0E-5));
		assertEquals("0", MappingExpression.toText(-0.0));
		assertEquals("1000000000000000019884624838656", MappingExpression.toText(1e30));
		// Not a finite number: no value
		assertNull(MappingExpression.toText(Double.NaN));
		assertNull(MappingExpression.toText(Double.POSITIVE_INFINITY));
		assertNull(MappingExpression.toText(Double.NEGATIVE_INFINITY));
		assertNull(MappingExpression.toText(Float.POSITIVE_INFINITY));
		assertEquals("3", MappingExpression.toText(3.0f));
		assertEquals("1", MappingExpression.toText(Integer.valueOf(1)));
		assertEquals("42", MappingExpression.toText(Long.valueOf(42)));
		assertEquals("1", MappingExpression.toText(new GawkBool(true)));
		assertEquals("", MappingExpression.toText(new UninitializedObject()));
	}

	@Test
	void fromLegacy() {
		// texts and expressions are left as they are
		assertEquals("enclosure", MappingExpression.fromLegacy("enclosure"));
		assertEquals("${source::vendor}", MappingExpression.fromLegacy("${source::vendor}"));
		assertEquals("= $1 * 2", MappingExpression.fromLegacy("= $1 * 2"));
		assertEquals("$$1", MappingExpression.fromLegacy("$$1"));
		assertNull(MappingExpression.fromLegacy(null));

		// columns
		assertEquals("= $3", MappingExpression.fromLegacy("$3"));
		assertEquals("= $3", MappingExpression.fromLegacy(" $03 "));
		assertEquals("= \"\"", MappingExpression.fromLegacy("$0"));
		assertEquals("= \"\"", MappingExpression.fromLegacy("$00"));
		assertEquals("= $99999999999", MappingExpression.fromLegacy("$99999999999"));
		assertEquals("= \"cpu \" $1", MappingExpression.fromLegacy("cpu $1"));
		assertEquals("= $3 \"/\" $16", MappingExpression.fromLegacy("$3/$16"));
		assertEquals("= \"a \\\"b\\\" \" $2", MappingExpression.fromLegacy("a \"b\" $2"));
		assertEquals("= \"disk \" $1 \"\\nname\\t\" $2", MappingExpression.fromLegacy("disk $1\nname\t$2"));

		// AWK
		assertEquals(
			"= sprintf(\"%s (%s)\", $1, $2)",
			MappingExpression.fromLegacy("${awk::sprintf(\"%s (%s)\", $1, $2)}")
		);
		assertNull(MappingExpression.fromLegacy("${awk::sprintf(\"%s\", \"${source::model}\")}"));
		assertNull(MappingExpression.fromLegacy("x ${awk::$1}"));

		// functions: the name as AWK writes it, columns and quoted texts as arguments
		assertEquals("= rate($3)", MappingExpression.fromLegacy("rate($3)"));
		assertEquals("= megaBit2Byte($4)", MappingExpression.fromLegacy("megabit2byte( $4 )"));
		assertEquals("= legacyFullDuplex(\"full\")", MappingExpression.fromLegacy("legacyFullDuplex(\"full\")"));
		assertEquals(
			"= lookup(\"disk_controller\", \"id\", \"controller_number\", $3)",
			MappingExpression.fromLegacy("lookup(\"disk_controller\", id, \"controller_number\", $3)")
		);
		assertNull(MappingExpression.fromLegacy("rate($3) * 8"));
		assertNull(MappingExpression.fromLegacy("rate($3) + rate($4)"));
		assertNull(MappingExpression.fromLegacy("Refresh rate(Hz)"));
		assertNull(MappingExpression.fromLegacy("lookup(a, b, $1)"));

		// no exact expression
		assertNull(MappingExpression.fromLegacy("$2 $index"));
		assertNull(MappingExpression.fromLegacy("Disk $index"));
		assertNull(MappingExpression.fromLegacy("${source::model} $1"));

		// every expression compiles
		for (final String legacy : new String[] {
			"$3",
			"cpu $1",
			"a \"b\" $2",
			"disk $1\nname\t$2",
			"rate($3)",
			"lookup(t, a, b, $1)" }) {
			assertNotEquals(Kind.INVALID, MappingExpression.of(MappingExpression.fromLegacy(legacy)).getKind(), legacy);
		}
	}
}
