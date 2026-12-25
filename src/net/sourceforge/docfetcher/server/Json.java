/*******************************************************************************
 * Copyright (c) 2011 Tran Nam Quang.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 *    Tran Nam Quang - initial API and implementation
 *******************************************************************************/

package net.sourceforge.docfetcher.server;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A minimal JSON serializer, just enough for the server's REST responses. It
 * turns a graph of {@link Map}, {@link Iterable}, {@link String}, {@link Number},
 * {@link Boolean} and {@code null} into a JSON string. There is deliberately no
 * parser: request bodies are read as {@code application/x-www-form-urlencoded}.
 *
 * @author Tran Nam Quang
 */
public final class Json {

	private Json() {
	}

	/** Builds an insertion-ordered map from alternating key/value arguments. */
	public static Map<String, Object> obj(Object... keyValuePairs) {
		if (keyValuePairs.length % 2 != 0)
			throw new IllegalArgumentException("Expected an even number of arguments");
		Map<String, Object> map = new LinkedHashMap<>();
		for (int i = 0; i < keyValuePairs.length; i += 2)
			map.put(String.valueOf(keyValuePairs[i]), keyValuePairs[i + 1]);
		return map;
	}

	public static String write(Object value) {
		StringBuilder sb = new StringBuilder(256);
		writeValue(sb, value);
		return sb.toString();
	}

	private static void writeValue(StringBuilder sb, Object v) {
		if (v == null) {
			sb.append("null");
		}
		else if (v instanceof String) {
			writeString(sb, (String) v);
		}
		else if (v instanceof Boolean || v instanceof Integer || v instanceof Long
				|| v instanceof Short || v instanceof Byte) {
			sb.append(v.toString());
		}
		else if (v instanceof Number) {
			double d = ((Number) v).doubleValue();
			if (Double.isNaN(d) || Double.isInfinite(d))
				sb.append("null");
			else
				sb.append(v.toString());
		}
		else if (v instanceof Map) {
			sb.append('{');
			boolean first = true;
			for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
				if (!first)
					sb.append(',');
				first = false;
				writeString(sb, String.valueOf(e.getKey()));
				sb.append(':');
				writeValue(sb, e.getValue());
			}
			sb.append('}');
		}
		else if (v instanceof Iterable) {
			sb.append('[');
			boolean first = true;
			for (Object e : (Iterable<?>) v) {
				if (!first)
					sb.append(',');
				first = false;
				writeValue(sb, e);
			}
			sb.append(']');
		}
		else if (v instanceof Object[]) {
			sb.append('[');
			Object[] array = (Object[]) v;
			for (int i = 0; i < array.length; i++) {
				if (i > 0)
					sb.append(',');
				writeValue(sb, array[i]);
			}
			sb.append(']');
		}
		else {
			writeString(sb, v.toString());
		}
	}

	private static void writeString(StringBuilder sb, String s) {
		sb.append('"');
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			switch (c) {
			case '"':  sb.append("\\\""); break;
			case '\\': sb.append("\\\\"); break;
			case '\n': sb.append("\\n"); break;
			case '\r': sb.append("\\r"); break;
			case '\t': sb.append("\\t"); break;
			case '\b': sb.append("\\b"); break;
			case '\f': sb.append("\\f"); break;
			default:
				if (c < 0x20)
					sb.append(String.format("\\u%04x", (int) c));
				else
					sb.append(c);
			}
		}
		sb.append('"');
	}

}
