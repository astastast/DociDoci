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

import static org.junit.Assert.assertEquals;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;

/**
 * @author Tran Nam Quang
 */
public final class ServerTest {

	@Test
	public void testPrimitives() {
		assertEquals("null", Json.write(null));
		assertEquals("true", Json.write(Boolean.TRUE));
		assertEquals("42", Json.write(42));
		assertEquals("42", Json.write(42L));
		assertEquals("\"hi\"", Json.write("hi"));
	}

	@Test
	public void testStringEscaping() {
		assertEquals("\"a\\\"b\"", Json.write("a\"b"));
		assertEquals("\"a\\\\b\"", Json.write("a\\b"));
		assertEquals("\"line1\\nline2\"", Json.write("line1\nline2"));
		assertEquals("\"tab\\there\"", Json.write("tab\there"));
		assertEquals("\"\\u0000\"", Json.write("\u0000"));
	}

	@Test
	public void testObjectAndArray() {
		assertEquals("{\"a\":1,\"b\":\"x\"}",
			Json.write(Json.obj("a", 1, "b", "x")));
		assertEquals("[1,2,3]", Json.write(Arrays.asList(1, 2, 3)));

		List<Object> nested = new ArrayList<Object>();
		nested.add(Json.obj("k", Arrays.asList(true, null)));
		assertEquals("[{\"k\":[true,null]}]", Json.write(nested));
	}

	@Test
	public void testNonFiniteNumbersBecomeNull() {
		assertEquals("null", Json.write(Double.NaN));
		assertEquals("null", Json.write(Double.POSITIVE_INFINITY));
	}

	@Test(expected = IllegalArgumentException.class)
	public void testObjRejectsOddArgs() {
		Json.obj("a", 1, "b");
	}

	@Test
	public void testAutoIndexFolders() {
		assertEquals(0, AutoIndexer.parseFolders(null).size());
		assertEquals(0, AutoIndexer.parseFolders("").size());
		assertEquals(
			Arrays.asList(new File("/docs/a b"), new File("/docs/c")),
			AutoIndexer.parseFolders("/docs/a b" + File.pathSeparator
				+ File.pathSeparator + " /docs/c "));
	}

	@Test
	public void testAutoIndexInterval() {
		assertEquals(AutoIndexer.DEFAULT_INTERVAL, AutoIndexer.parseInterval(null));
		assertEquals(AutoIndexer.DEFAULT_INTERVAL, AutoIndexer.parseInterval("abc"));
		assertEquals(15, AutoIndexer.parseInterval(" 15 "));
		assertEquals(0, AutoIndexer.parseInterval("0"));
		assertEquals(0, AutoIndexer.parseInterval("-5"));
	}

}
