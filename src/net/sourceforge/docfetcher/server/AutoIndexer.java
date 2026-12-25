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

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

import net.sourceforge.docfetcher.model.IndexRegistry;
import net.sourceforge.docfetcher.model.LuceneIndex;
import net.sourceforge.docfetcher.model.index.IndexingQueue.Rejection;
import net.sourceforge.docfetcher.model.index.Task.IndexAction;
import net.sourceforge.docfetcher.model.index.file.FileIndex;
import net.sourceforge.docfetcher.util.Util;
import net.sourceforge.docfetcher.util.annotations.NotNull;
import net.sourceforge.docfetcher.util.annotations.Nullable;

/**
 * Keeps the indexes of a fixed set of folders up to date without user
 * interaction, for unattended installations such as the Docker image. It is
 * configured with two environment variables:
 * <ul>
 * <li>{@code DOCFETCHER_AUTO_INDEX}: the folders, separated by the platform's
 * path separator (':' on Linux). Unset or empty turns the feature off.</li>
 * <li>{@code DOCFETCHER_UPDATE_INTERVAL}: minutes between two updates, default
 * {@value #DEFAULT_INTERVAL}. 0 means: only update when the server starts.</li>
 * </ul>
 * Polling is used instead of file system events because the latter don't work
 * for network mounts (NFS, SMB), which are common for this kind of setup.
 *
 * @author Tran Nam Quang
 */
final class AutoIndexer {

	static final String ENV_FOLDERS = "DOCFETCHER_AUTO_INDEX";
	static final String ENV_INTERVAL = "DOCFETCHER_UPDATE_INTERVAL";
	static final int DEFAULT_INTERVAL = 60;

	private final IndexRegistry registry;
	private final List<File> folders;
	private final int intervalMinutes;

	private final ScheduledExecutorService executor =
		Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
			public Thread newThread(Runnable r) {
				Thread thread = new Thread(r, "docfetcher-auto-indexer");
				thread.setDaemon(true);
				return thread;
			}
		});

	AutoIndexer(@NotNull IndexRegistry registry, @NotNull List<File> folders, int intervalMinutes) {
		this.registry = registry;
		this.folders = folders;
		this.intervalMinutes = intervalMinutes;
	}

	void start() {
		if (folders.isEmpty())
			return;
		Util.println("Auto-indexing " + folders + (intervalMinutes > 0
			? ", updating every " + intervalMinutes + " min"
			: ", updating on startup only"));
		Runnable task = new Runnable() {
			public void run() {
				for (File folder : folders) {
					// An exception must not escape, it would silently cancel
					// all future runs.
					try {
						createOrUpdate(folder);
					}
					catch (Exception e) {
						Util.printErr("Auto-indexing failed: " + folder);
						Util.printErr(e);
					}
				}
			}
		};
		if (intervalMinutes > 0)
			executor.scheduleWithFixedDelay(task, 0, intervalMinutes, TimeUnit.MINUTES);
		else
			executor.execute(task);
	}

	void stop() {
		executor.shutdownNow();
	}

	private void createOrUpdate(@NotNull File folder) {
		/*
		 * An empty folder most likely means that the disk or network share
		 * behind it isn't mounted right now. Updating anyway would remove all
		 * documents from the index.
		 */
		String[] children = folder.list();
		if (children == null || children.length == 0) {
			Util.printErr("Auto-indexing skipped, folder is missing, unreadable or empty: " + folder);
			return;
		}

		LuceneIndex index = findIndex(folder);
		Rejection rejection = index != null
			? registry.getQueue().addTask(index, IndexAction.UPDATE)
			: registry.getQueue().addTask(
				new FileIndex(registry.getIndexParentDir(), folder), IndexAction.CREATE);

		// The other rejections just mean that the work is already queued
		if (rejection == Rejection.OVERLAP_WITH_REGISTRY || rejection == Rejection.OVERLAP_WITH_QUEUE)
			Util.printErr("Auto-indexing skipped, folder overlaps with another index: " + folder);
	}

	@Nullable
	private LuceneIndex findIndex(@NotNull File folder) {
		File canonical = Util.getCanonicalFile(folder);
		for (LuceneIndex index : registry.getIndexes())
			if (!index.isEmailIndex() && index.getCanonicalRootFile().equals(canonical))
				return index;
		return null;
	}

	@NotNull
	static List<File> parseFolders(@Nullable String value) {
		List<File> folders = new ArrayList<File>();
		if (value != null)
			for (String part : value.split(File.pathSeparator))
				if (!part.trim().isEmpty())
					folders.add(new File(part.trim()));
		return folders;
	}

	static int parseInterval(@Nullable String value) {
		if (value == null || value.trim().isEmpty())
			return DEFAULT_INTERVAL;
		try {
			return Math.max(0, Integer.parseInt(value.trim()));
		}
		catch (NumberFormatException e) {
			Util.printErr("Ignoring invalid " + ENV_INTERVAL + ": " + value);
			return DEFAULT_INTERVAL;
		}
	}

}
