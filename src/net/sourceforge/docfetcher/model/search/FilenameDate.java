/*******************************************************************************
 * Copyright (c) 2026 Tran Nam Quang.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *******************************************************************************/

package net.sourceforge.docfetcher.model.search;

import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import net.sourceforge.docfetcher.util.annotations.NotNull;
import net.sourceforge.docfetcher.util.annotations.Nullable;

/**
 * A date (and optionally a time) extracted from a file name, e.g.
 * {@code IMG_20230415_123456.jpg}, {@code report 2023-04-15.pdf},
 * {@code invoice 15.04.2023.pdf}, {@code minutes March 2023.docx} or
 * {@code tax-return-2021.pdf}.
 * <p>
 * Patterns are tried from most to least specific; the first one that yields a
 * valid date wins. Only years 1900-2099 are recognized. Numeric dates with the
 * year last are read day-first (D.M.Y).
 */
public final class FilenameDate implements Comparable<FilenameDate> {

	public enum Precision { YEAR, MONTH, DAY, MINUTE, SECOND }

	private static final String YEAR = "(19\\d\\d|20\\d\\d)";
	private static final String MONTH_NAME =
		"(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?" +
		"|sep(?:t|tember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)(?![a-z])\\.?";

	/** Y-M-D with optional time: 2023-04-15, 20230415, 2023_04_15 12.30, 20230415_123456 */
	private static final Pattern YMD = Pattern.compile(
		"(?<!\\d)" + YEAR + "([-_. ]?)(0[1-9]|1[0-2])\\2(0[1-9]|[12]\\d|3[01])" +
		"(?:[T _-]?([01]\\d|2[0-3])[-_.:h]?([0-5]\\d)(?:[-_.:m]?([0-5]\\d))?)?(?!\\d)");

	/** D-M-Y with a separator: 15.04.2023, 5-4-2023 */
	private static final Pattern DMY = Pattern.compile(
		"(?<!\\d)(0?[1-9]|[12]\\d|3[01])([-_. ])(0?[1-9]|1[0-2])\\2" + YEAR + "(?!\\d)");

	/** Optional day, month name, year: "15 March 2023", "Mar-2023", "march_2023" */
	private static final Pattern NAMED = Pattern.compile(
		"(?<!\\d)(?:(0?[1-9]|[12]\\d|3[01])[-_. ]*)?(?<![a-z])" + MONTH_NAME +
		"[-_., ]*" + YEAR + "(?!\\d)",
		Pattern.CASE_INSENSITIVE);

	/** Year and month: 2023-04, 2023_04 */
	private static final Pattern YM = Pattern.compile(
		"(?<!\\d)" + YEAR + "[-_.](0[1-9]|1[0-2])(?!\\d)");

	/** A lone year: 2023 */
	private static final Pattern Y = Pattern.compile("(?<!\\d)" + YEAR + "(?!\\d)");

	private static final String MONTHS = "janfebmaraprmayjunjulaugsepoctnovdec";

	@NotNull public final LocalDateTime value;
	@NotNull public final Precision precision;

	private FilenameDate(@NotNull LocalDateTime value, @NotNull Precision precision) {
		this.value = value;
		this.precision = precision;
	}

	/** Returns the date found in the given file name, or null if there is none. */
	@Nullable
	public static FilenameDate parse(@Nullable String filename) {
		if (filename == null || filename.isEmpty())
			return null;
		FilenameDate d;
		if ((d = parseYmd(filename)) != null) return d;
		if ((d = parseDmy(filename)) != null) return d;
		if ((d = parseNamed(filename)) != null) return d;
		if ((d = parseYm(filename)) != null) return d;
		Matcher m = Y.matcher(filename);
		if (m.find())
			return of(Precision.YEAR, i(m.group(1)), 1, 1, 0, 0, 0);
		return null;
	}

	@Nullable
	private static FilenameDate parseYmd(String s) {
		Matcher m = YMD.matcher(s);
		while (m.find()) {
			int y = i(m.group(1)), mo = i(m.group(3)), d = i(m.group(4));
			FilenameDate r;
			if (m.group(5) == null)
				r = of(Precision.DAY, y, mo, d, 0, 0, 0);
			else if (m.group(7) == null)
				r = of(Precision.MINUTE, y, mo, d, i(m.group(5)), i(m.group(6)), 0);
			else
				r = of(Precision.SECOND, y, mo, d, i(m.group(5)), i(m.group(6)), i(m.group(7)));
			if (r != null) return r;
		}
		return null;
	}

	@Nullable
	private static FilenameDate parseDmy(String s) {
		Matcher m = DMY.matcher(s);
		while (m.find()) {
			FilenameDate r = of(Precision.DAY, i(m.group(4)), i(m.group(3)), i(m.group(1)), 0, 0, 0);
			if (r != null) return r;
		}
		return null;
	}

	@Nullable
	private static FilenameDate parseNamed(String s) {
		Matcher m = NAMED.matcher(s);
		while (m.find()) {
			int mo = MONTHS.indexOf(m.group(2).substring(0, 3).toLowerCase(Locale.ROOT)) / 3 + 1;
			int y = i(m.group(3));
			FilenameDate r = m.group(1) == null
				? of(Precision.MONTH, y, mo, 1, 0, 0, 0)
				: of(Precision.DAY, y, mo, i(m.group(1)), 0, 0, 0);
			if (r != null) return r;
		}
		return null;
	}

	@Nullable
	private static FilenameDate parseYm(String s) {
		Matcher m = YM.matcher(s);
		if (m.find())
			return of(Precision.MONTH, i(m.group(1)), i(m.group(2)), 1, 0, 0, 0);
		return null;
	}

	@Nullable
	private static FilenameDate of(Precision p, int y, int mo, int d, int h, int mi, int sec) {
		try {
			return new FilenameDate(LocalDateTime.of(y, mo, d, h, mi, sec), p);
		}
		catch (DateTimeException e) {
			return null; // e.g. 2023-02-30
		}
	}

	private static int i(String s) {
		return Integer.parseInt(s);
	}

	/** Formats the date only as precisely as it was found in the file name. */
	@Override
	public String toString() {
		LocalDateTime v = value;
		switch (precision) {
		case YEAR: return String.format("%04d", v.getYear());
		case MONTH: return String.format("%04d-%02d", v.getYear(), v.getMonthValue());
		case DAY: return v.toLocalDate().toString();
		case MINUTE: return String.format("%s %02d:%02d", v.toLocalDate(), v.getHour(), v.getMinute());
		default: return String.format("%s %02d:%02d:%02d", v.toLocalDate(), v.getHour(), v.getMinute(), v.getSecond());
		}
	}

	@Override
	public int compareTo(FilenameDate o) {
		return value.compareTo(o.value);
	}

}
