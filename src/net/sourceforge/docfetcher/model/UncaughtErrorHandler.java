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

package net.sourceforge.docfetcher.model;

import java.io.File;

import net.sourceforge.docfetcher.util.Util;
import net.sourceforge.docfetcher.util.annotations.NotNull;
import net.sourceforge.docfetcher.util.annotations.Nullable;

/**
 * A pluggable sink for non-fatal errors raised deep inside the model layer
 * (mainly the parsing and indexing code), where referencing the GUI directly
 * would be inappropriate.
 * <p>
 * The desktop application installs a handler that shows the stacktrace window;
 * the headless server installs one that only logs. If no handler is installed,
 * the error is printed to {@code System.err}.
 *
 * @author Tran Nam Quang
 */
public final class UncaughtErrorHandler {

	public interface Handler {
		void handle(@NotNull Throwable throwable, @Nullable File file);
	}

	@NotNull
	private static volatile Handler handler = new Handler() {
		public void handle(Throwable throwable, File file) {
			if (file != null)
				Util.printErr("Error while processing file: " + file);
			Util.printErr(throwable);
		}
	};

	private UncaughtErrorHandler() {
	}

	public static void setHandler(@NotNull Handler handler) {
		UncaughtErrorHandler.handler = Util.checkNotNull(handler);
	}

	public static void handle(@NotNull Throwable throwable, @Nullable File file) {
		try {
			handler.handle(throwable, file);
		}
		catch (Throwable t) {
			// A failing error handler must never mask the original error
			Util.printErr(t);
		}
	}

}
