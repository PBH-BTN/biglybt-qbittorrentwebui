package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.ui.config.*;
import com.google.gson.*;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;

/** Native value types shared by the description, optimistic locking and PIF writes. */
final class HostParameterValues {
    private static final long MAX_SAFE_INTEGER = 9_007_199_254_740_991L;

    private HostParameterValues() {}

    static String type(Parameter p) {
        if (p instanceof UIParameter) return "swt";
        if (p instanceof BooleanParameter) return "boolean";
        if (p instanceof IntParameter || p instanceof LongParameter || p instanceof DateTimeParameter) return "int";
        if (p instanceof FloatParameter) return "float";
        if (p instanceof IntListParameter || p instanceof StringListParameter) return "select";
        if (p instanceof PasswordParameter) return "password";
        if (p instanceof DirectoryParameter) return "directory";
        if (p instanceof FileParameter) return "file";
        if (p instanceof ColorParameter) return "color";
        if (p instanceof StringParameter) return "string";
        if (p instanceof ActionParameter) return "action";
        if (p instanceof HyperlinkParameter) return "link";
        if (p instanceof InfoParameter) return "info";
        if (p instanceof LabelParameter) return "label";
        return null;
    }

    static JsonPrimitive read(Parameter p) {
        if (p instanceof ColorParameter color) {
            return new JsonPrimitive(String.format(Locale.ROOT, "#%02x%02x%02x",
                    color.getRedValue() & 255, color.getGreenValue() & 255, color.getBlueValue() & 255));
        }
        if (p instanceof InfoParameter info) return new JsonPrimitive(Objects.toString(info.getValue(), ""));
        if (p instanceof PasswordParameter) throw new IllegalArgumentException("Write-only");
        Object current = p.getValueObject();
        if (current instanceof Boolean b) return new JsonPrimitive(b);
        if (current instanceof Number n) {
            if (!Double.isFinite(n.doubleValue()) ||
                    (n instanceof Long && Math.abs(n.doubleValue()) > MAX_SAFE_INTEGER)) throw invalid();
            return new JsonPrimitive(n);
        }
        if (current == null || current instanceof String) return new JsonPrimitive(Objects.toString(current, ""));
        throw invalid();
    }

    static void describeBounds(Parameter p, JsonObject row) {
        if (p instanceof IntParameter n) {
            row.addProperty("min", n.isLimited() ? n.getMinValue() : Integer.MIN_VALUE);
            row.addProperty("max", n.isLimited() ? n.getMaxValue() : Integer.MAX_VALUE);
        } else if (p instanceof LongParameter n) {
            row.addProperty("min", n.isLimited() ? Math.max(-MAX_SAFE_INTEGER, n.getMinValue()) : -MAX_SAFE_INTEGER);
            row.addProperty("max", n.isLimited() ? Math.min(MAX_SAFE_INTEGER, n.getMaxValue()) : MAX_SAFE_INTEGER);
        } else if (p instanceof DateTimeParameter) {
            row.addProperty("min", 0);
            row.addProperty("max", MAX_SAFE_INTEGER);
        } else if (p instanceof FloatParameter n) {
            row.addProperty("min", n.getMinValue());
            if (n.getMaxValue() > -1) row.addProperty("max", n.getMaxValue());
            row.addProperty("digits", n.getNumDigitsAfterDecimal());
            row.addProperty("allowZero", n.isAllowZero());
        } else if (p instanceof StringParameter s) {
            if (s.getTextLimit() > 0) row.addProperty("maxLength", s.getTextLimit());
            if (HostParameterBridge.multiline(p)) row.addProperty("multiline", true); //TODO: Internal usage
        }
    }

    static boolean matches(JsonElement old, JsonPrimitive current) {
        if (old == null || !old.isJsonPrimitive()) throw invalid();
        JsonPrimitive given = old.getAsJsonPrimitive();
        if (current.isNumber()) return decimal(given).compareTo(current.getAsBigDecimal()) == 0;
        return current.equals(given);
    }

    private static BigDecimal decimal(JsonPrimitive input) {
        if (!input.isNumber() || input.getAsString().length() > 100) throw invalid();
        try {
            BigDecimal number = input.getAsBigDecimal();
            if (number.scale() < -128 || number.scale() > 128) throw invalid();
            return number;
        } catch (NumberFormatException e) {
            throw invalid();
        }
    }

    private static long integer(JsonPrimitive input, long min, long max) {
        try {
            long value = decimal(input).longValueExact();
            if (value < min || value > max || value < -MAX_SAFE_INTEGER || value > MAX_SAFE_INTEGER) throw invalid();
            return value;
        } catch (ArithmeticException e) {
            throw invalid();
        }
    }

    static String string(JsonElement input) {
        if (input == null || !input.isJsonPrimitive() || !input.getAsJsonPrimitive().isString()) throw invalid();
        String value = input.getAsString();
        if (value.length() > 65_536 || value.indexOf('\0') >= 0) throw invalid();
        return value;
    }

    static Object parse(Parameter p, JsonElement input) {
        if (input == null || !input.isJsonPrimitive()) throw invalid();
        JsonPrimitive raw = input.getAsJsonPrimitive();
        if (p instanceof BooleanParameter) {
            if (!raw.isBoolean()) throw invalid();
            return raw.getAsBoolean();
        }
        if (p instanceof IntParameter n) {
            return (int)integer(raw, n.isLimited() ? n.getMinValue() : Integer.MIN_VALUE,
                    n.isLimited() ? n.getMaxValue() : Integer.MAX_VALUE);
        }
        if (p instanceof LongParameter n) {
            return integer(raw, n.isLimited() ? n.getMinValue() : -MAX_SAFE_INTEGER,
                    n.isLimited() ? n.getMaxValue() : MAX_SAFE_INTEGER);
        }
        if (p instanceof DateTimeParameter) return integer(raw, 0, MAX_SAFE_INTEGER);
        if (p instanceof FloatParameter n) {
            BigDecimal number = decimal(raw);
            float value = number.floatValue();
            if (!Float.isFinite(value) || (value == 0 && (!n.isAllowZero() || number.signum() != 0))
                    || number.compareTo(new BigDecimal(Float.toString(n.getMinValue()))) < 0
                    || (n.getMaxValue() > -1 && number.compareTo(new BigDecimal(Float.toString(n.getMaxValue()))) > 0))
                throw invalid();
            return value;
        }
        if (p instanceof IntListParameter choice) {
            int value = (int)integer(raw, Integer.MIN_VALUE, Integer.MAX_VALUE);
            if (Arrays.stream(choice.getValues()).noneMatch(v -> v == value)) throw invalid();
            return value;
        }
        String value = string(raw);
        if (p instanceof StringListParameter choice && !Arrays.asList(choice.getValues()).contains(value)) throw invalid();
        if (p instanceof ColorParameter && !value.matches("#[0-9a-fA-F]{6}")) throw invalid();
        if (p instanceof StringParameter text && text.getTextLimit() > 0 && value.length() > text.getTextLimit()) throw invalid();
        return value;
    }

    static void write(Parameter p, Object value) {
        if (p instanceof BooleanParameter n) n.setValue((Boolean) value);
        else if (p instanceof IntParameter n) n.setValue((Integer) value);
        else if (p instanceof LongParameter n) n.setValue((Long) value);
        else if (p instanceof DateTimeParameter n) n.setValue((Long) value);
        else if (p instanceof FloatParameter n) n.setValue((Float) value);
        else if (p instanceof IntListParameter n) n.setValue((Integer) value);
        else if (p instanceof StringListParameter n) n.setValue((String) value);
        else if (p instanceof PasswordParameter n) n.setValue((String) value);
        else if (p instanceof StringParameter n) n.setValue((String) value);
        else if (p instanceof DirectoryParameter n) n.setValue((String) value);
        else if (p instanceof FileParameter n) HostParameterBridge.setFile(n, (String) value); //TODO: Internal usage
        else if (p instanceof ColorParameter n) {
            int rgb = Integer.parseInt(((String) value).substring(1), 16);
            n.setRGBValue(rgb >>> 16, (rgb >>> 8) & 255, rgb & 255);
        } else throw invalid();
    }

    static ApiError invalid() {
        return new ApiError(400, "Invalid BiglyBT parameter or value");
    }
}
