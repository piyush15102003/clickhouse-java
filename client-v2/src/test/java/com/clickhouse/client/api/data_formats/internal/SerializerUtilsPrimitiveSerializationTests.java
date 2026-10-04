package com.clickhouse.client.api.data_formats.internal;

import com.clickhouse.client.api.data_formats.RowBinaryWithNamesAndTypesFormatReader;
import com.clickhouse.client.api.query.QuerySettings;
import com.clickhouse.data.ClickHouseColumn;
import com.clickhouse.data.format.BinaryStreamUtils;
import org.testng.Assert;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.TimeZone;

public class SerializerUtilsPrimitiveSerializationTests {

    @Test
    public void testSerializeIntegerTargetFromStringValue() throws IOException {
        RowBinaryWithNamesAndTypesFormatReader reader =
                serializeSingleValue("Int32", "123456");

        reader.next();

        Assert.assertEquals(reader.getInteger("value"), Integer.valueOf(123456));
    }

    @Test
    public void testSerializeDecimalTargetFromStringValue() throws IOException {
        RowBinaryWithNamesAndTypesFormatReader reader =
                serializeSingleValue("Decimal64(3)", "123456.789");

        reader.next();

        Assert.assertEquals(reader.getBigDecimal("value"), new BigDecimal("123456.789"));
    }

    @Test
    public void testSerializeDecimalTargetFromGenericNumberValue() throws IOException {
        RowBinaryWithNamesAndTypesFormatReader reader =
                serializeSingleValue("Decimal64(3)", new CustomNumber("987654.321"));

        reader.next();

        Assert.assertEquals(reader.getBigDecimal("value"), new BigDecimal("987654.321"));
    }

    @Test(dataProvider = "floatColumnValues")
    public void testSerializeFloatColumnFromVariousNumberTypes(String type, Object value, double expected)
            throws IOException {
        RowBinaryWithNamesAndTypesFormatReader reader = serializeSingleValue(type, value);

        reader.next();

        Assert.assertEquals(reader.getDouble("value"), expected, 0.0);
    }

    @DataProvider(name = "floatColumnValues")
    private Object[][] floatColumnValues() {
        return new Object[][] {
                // A Double supplied for a Float32 column (and a Float for a Float64 column) used to
                // throw ClassCastException; any Number now narrows through Number#floatValue()/
                // doubleValue(), matching how the Int* branches accept any Number.
                {"Float32", 1.5d, 1.5},
                {"Float32", -2.5d, -2.5},
                {"Float64", 1.5f, 1.5},
                {"Float64", -2.5f, -2.5},

                // Same-type value keeps working unchanged (these already passed before the fix).
                {"Float32", 1.5f, 1.5},
                {"Float64", 2.5d, 2.5},

                // Other Number subtypes are accepted for both float widths.
                {"Float32", 3, 3.0},
                {"Float32", 7L, 7.0},
                {"Float32", (short) 5, 5.0},
                {"Float32", (byte) 2, 2.0},
                {"Float32", BigInteger.valueOf(9), 9.0},
                {"Float32", new BigDecimal("1.5"), 1.5},
                {"Float32", new CustomNumber("2.5"), 2.5},
                {"Float64", 3, 3.0},
                {"Float64", 7L, 7.0},
                {"Float64", (short) 5, 5.0},
                {"Float64", (byte) 2, 2.0},
                {"Float64", BigInteger.valueOf(9), 9.0},
                {"Float64", new BigDecimal("1.25"), 1.25},
                {"Float64", new CustomNumber("2.5"), 2.5},

                // String and Boolean are accepted too, matching the other numeric column branches.
                {"Float32", "1.5", 1.5},
                {"Float32", true, 1.0},
                {"Float32", false, 0.0},
                {"Float64", "1.5", 1.5},
                {"Float64", true, 1.0},
                {"Float64", false, 0.0},

                // Out-of-Float-range values (now reachable through the fix) narrow like a primitive
                // cast: a Double beyond Float range becomes Float32 infinity rather than throwing.
                {"Float32", Double.MAX_VALUE, Double.POSITIVE_INFINITY},
                {"Float32", -Double.MAX_VALUE, Double.NEGATIVE_INFINITY},
        };
    }

    @Test
    public void testSerializeFloatColumnRejectsUnsupportedValue() {
        Assert.assertThrows(IllegalArgumentException.class,
                () -> serializeSingleValue("Float32", new Object()));
        Assert.assertThrows(IllegalArgumentException.class,
                () -> serializeSingleValue("Float64", new Object()));
    }

    @Test(dataProvider = "invalidStringValues", expectedExceptions = IllegalArgumentException.class)
    public void testSerializeStringRejectsInvalidValue(String type, String value) throws IOException {
        serializeSingleValue(type, value);
    }

    @DataProvider(name = "invalidStringValues")
    private Object[][] invalidStringValues() {
        return new Object[][] {
                {"UInt64", "-1"},
                {"UInt64", "18446744073709551616"},
                {"UUID", "not-a-uuid"},
                {"UUID", ""},
        };
    }

    @Test
    public void testSerializeBFloat16RoundTripAllValues() throws IOException {
        // Exhaustively round-trip every one of the 2^16 BFloat16 bit patterns. For pattern b the
        // canonical float32 is intBitsToFloat(b << 16); the client writes its high 16 bits and reads
        // them back widened. Every non-NaN pattern - including +/-0, subnormals and +/-Infinity -
        // must round-trip bit-for-bit. NaN inputs collapse to a single NaN because Float#floatToIntBits
        // normalizes the payload on write, so they are only required to read back as a NaN.
        final int count = 1 << 16;
        Object[] inputs = new Object[count];
        for (int b = 0; b < count; b++) {
            inputs[b] = Float.intBitsToFloat(b << 16);
        }

        RowBinaryWithNamesAndTypesFormatReader reader = serializeColumn("BFloat16", inputs);

        for (int b = 0; b < count; b++) {
            Assert.assertNotNull(reader.next(), "missing row for BFloat16 pattern " + hex(b));
            float actual = reader.getFloat("value");
            if (Float.isNaN((Float) inputs[b])) {
                Assert.assertTrue(Float.isNaN(actual), "BFloat16 pattern " + hex(b) + " must read back as NaN");
            } else {
                Assert.assertEquals(Float.floatToRawIntBits(actual), b << 16,
                        "BFloat16 pattern " + hex(b) + " did not round-trip");
            }
        }
        Assert.assertNull(reader.next(), "unexpected extra row after all 65,536 BFloat16 patterns");
    }

    private static String hex(int bFloat16Bits) {
        return String.format("0x%04X", bFloat16Bits);
    }

    @Test(dataProvider = "outOfRangeIntegerValues", expectedExceptions = IllegalArgumentException.class)
    public void testSerializeIntegerColumnRejectsOutOfRangeValue(String type, Object value) throws IOException {
        serializeSingleValue(type, value);
    }

    @DataProvider(name = "outOfRangeIntegerValues")
    private Object[][] outOfRangeIntegerValues() {
        return new Object[][] {
                // one past each bound
                {"Int8", 128L}, {"Int8", -129L},
                {"Int16", 32768L}, {"Int16", -32769L},
                {"Int32", 2147483648L}, {"Int32", -2147483649L},
                {"UInt8", 256L}, {"UInt8", -1L},
                {"UInt16", 65536L}, {"UInt16", -1L},
                {"UInt32", 4294967296L}, {"UInt32", -1L},

                // values whose low bits land back inside the target range
                {"Int8", 4294967296L},   // 2^32
                {"Int16", 4294967296L},
                {"Int32", 8589934592L},  // 2^33
                {"UInt8", 4294967296L},
                {"UInt16", 4294967296L},

                // beyond long range
                {"Int64", new BigInteger("9223372036854775808")},
                {"Int64", new BigInteger("-9223372036854775809")},
                {"Int64", new BigInteger("18446744073709551616")}, // 2^64
                {"Int32", new BigInteger("18446744073709551616")},

                // Numbers that are not a BigInteger
                {"UInt64", new BigDecimal("18446744073709551616")},
                {"UInt64", new CustomNumber("18446744073709551616")},
                {"Int64", new BigDecimal("9223372036854775808")},
                {"Int32", new CustomNumber("8589934592")},
        };
    }

    @Test(dataProvider = "nonFiniteValuesForIntegerColumns", expectedExceptions = IllegalArgumentException.class)
    public void testSerializeIntegerColumnRejectsNonFiniteValue(String type, Object value) throws IOException {
        serializeSingleValue(type, value);
    }

    @DataProvider(name = "nonFiniteValuesForIntegerColumns")
    private Object[][] nonFiniteValuesForIntegerColumns() {
        return new Object[][] {
                {"Int32", Double.NaN},
                {"Int32", Double.POSITIVE_INFINITY},
                {"Int32", Double.NEGATIVE_INFINITY},
                {"Int64", Float.NaN},
                {"Int64", Float.POSITIVE_INFINITY},
                {"UInt64", Double.NaN},
        };
    }

    @Test(dataProvider = "integerBoundaryValues")
    public void testSerializeIntegerColumnAcceptsBoundaryValues(String type, Object value, String expected)
            throws IOException {
        RowBinaryWithNamesAndTypesFormatReader reader = serializeSingleValue(type, value);

        reader.next();

        Assert.assertEquals(reader.getBigInteger("value"), new BigInteger(expected));
    }

    @DataProvider(name = "integerBoundaryValues")
    private Object[][] integerBoundaryValues() {
        // the exact bounds must still be accepted
        return new Object[][] {
                {"Int8", (int) Byte.MAX_VALUE, "127"},
                {"Int8", (int) Byte.MIN_VALUE, "-128"},
                {"Int16", (int) Short.MAX_VALUE, "32767"},
                {"Int16", (int) Short.MIN_VALUE, "-32768"},
                {"Int32", Integer.MAX_VALUE, "2147483647"},
                {"Int32", Integer.MIN_VALUE, "-2147483648"},
                {"Int32", (long) Integer.MAX_VALUE, "2147483647"},
                {"Int32", BigInteger.valueOf(Integer.MIN_VALUE), "-2147483648"},
                {"Int64", Long.MAX_VALUE, "9223372036854775807"},
                {"Int64", Long.MIN_VALUE, "-9223372036854775808"},
                {"Int64", new BigInteger("9223372036854775807"), "9223372036854775807"},
                {"UInt8", 255, "255"},
                {"UInt16", 65535, "65535"},
                {"UInt32", 4294967295L, "4294967295"},
                {"UInt64", 0, "0"},
                {"UInt64", new BigInteger("18446744073709551615"), "18446744073709551615"},
        };
    }

    @Test(dataProvider = "fractionalValuesForIntegerColumns")
    public void testSerializeIntegerColumnStillTruncatesFraction(String type, Object value, long expected)
            throws IOException {
        RowBinaryWithNamesAndTypesFormatReader reader = serializeSingleValue(type, value);

        reader.next();

        Assert.assertEquals(reader.getLong("value"), expected);
    }

    @DataProvider(name = "fractionalValuesForIntegerColumns")
    private Object[][] fractionalValuesForIntegerColumns() {
        // only the magnitude is checked; a fraction is still truncated toward zero
        return new Object[][] {
                {"Int32", 3.7d, 3L},
                {"Int32", -3.7d, -3L},
                {"Int32", new BigDecimal("3.9"), 3L},
                {"Int32", new BigDecimal("-3.9"), -3L},
                {"Int64", 2.5f, 2L},
                {"Int64", new CustomNumber("7.9"), 7L},
        };
    }

    private RowBinaryWithNamesAndTypesFormatReader serializeSingleValue(String type, Object value)
            throws IOException {
        return serializeColumn(type, new Object[]{value});
    }

    private RowBinaryWithNamesAndTypesFormatReader serializeColumn(String type, Object[] values)
            throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        BinaryStreamUtils.writeVarInt(out, 1);
        BinaryStreamUtils.writeString(out, "value");
        BinaryStreamUtils.writeString(out, type);
        ClickHouseColumn column = ClickHouseColumn.of("value", type);
        for (Object value : values) {
            SerializerUtils.serializeData(out, value, column);
        }

        return new RowBinaryWithNamesAndTypesFormatReader(
                new ByteArrayInputStream(out.toByteArray()),
                new QuerySettings().setUseTimeZone(TimeZone.getTimeZone("UTC").toZoneId().getId()),
                new BinaryStreamReader.CachingByteBufferAllocator());
    }

    private static final class CustomNumber extends Number {
        private final BigDecimal value;

        private CustomNumber(String value) {
            this.value = new BigDecimal(value);
        }

        @Override
        public int intValue() {
            return value.intValue();
        }

        @Override
        public long longValue() {
            return value.longValue();
        }

        @Override
        public float floatValue() {
            return value.floatValue();
        }

        @Override
        public double doubleValue() {
            return value.doubleValue();
        }

        @Override
        public String toString() {
            return value.toPlainString();
        }
    }
}
