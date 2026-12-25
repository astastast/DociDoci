/*******************************************************************************
 * Copyright (c) 2026 Tran Nam Quang.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *******************************************************************************/

package net.sourceforge.docfetcher.model.search;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public final class FilenameDateTest {

	private static String p(String filename) {
		FilenameDate d = FilenameDate.parse(filename);
		return d == null ? null : d.toString();
	}

	@Test
	public void testYearMonthDay() {
		assertEquals("2023-04-15", p("report 2023-04-15.pdf"));
		assertEquals("2023-04-15", p("report_2023_04_15.pdf"));
		assertEquals("2023-04-15", p("2023.04.15 notes.txt"));
		assertEquals("2023-04-15", p("scan20230415.pdf"));
		assertEquals("2023-04-15 12:34:56", p("IMG_20230415_123456.jpg"));
		assertEquals("2023-04-15 09:30", p("meeting 2023-04-15 09.30.docx"));
		assertEquals("2023-04-15 12:34:56", p("2023-04-15T12:34:56.log"));
	}

	@Test
	public void testDayMonthYear() {
		assertEquals("2023-04-15", p("invoice 15.04.2023.pdf"));
		assertEquals("2023-04-05", p("invoice 5-4-2023.pdf"));
	}

	@Test
	public void testMonthNames() {
		assertEquals("2023-03-15", p("minutes 15 March 2023.docx"));
		assertEquals("2023-03", p("Invoice Mar-2023.pdf"));
		assertEquals("2021-09", p("statement_september_2021.pdf"));
		assertEquals("2020", p("Mayor 2020.pdf")); // "Mayor" is not a month
	}

	@Test
	public void testCoarse() {
		assertEquals("2023-04", p("budget 2023-04.xlsx"));
		assertEquals("2021", p("tax-return-2021.pdf"));
	}

	@Test
	public void testInvalidOrMissing() {
		assertNull(p("readme.txt"));
		assertNull(p(""));
		assertNull(p(null));
		assertNull(p("order 1234567890.pdf"));
		assertEquals("2023-02", p("2023-02-30.txt")); // invalid day falls back to year-month
	}

	@Test
	public void testOrdering() {
		FilenameDate a = FilenameDate.parse("a 2022-12-31.txt");
		FilenameDate b = FilenameDate.parse("b 2023-01-01.txt");
		assertEquals(-1, Integer.signum(a.compareTo(b)));
	}

}
