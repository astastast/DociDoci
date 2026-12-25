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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import net.sourceforge.docfetcher.model.Cancelable;
import net.sourceforge.docfetcher.model.IndexRegistry;
import net.sourceforge.docfetcher.model.LuceneIndex;
import net.sourceforge.docfetcher.model.index.IndexingQueue.ExistingTasksHandler;
import net.sourceforge.docfetcher.model.index.IndexingQueue.Rejection;
import net.sourceforge.docfetcher.model.index.Task;
import net.sourceforge.docfetcher.model.index.Task.CancelAction;
import net.sourceforge.docfetcher.model.index.Task.CancelHandler;
import net.sourceforge.docfetcher.model.index.Task.IndexAction;
import net.sourceforge.docfetcher.model.index.file.FileIndex;
import net.sourceforge.docfetcher.util.AppUtil;
import net.sourceforge.docfetcher.util.Event;
import net.sourceforge.docfetcher.util.Util;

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

	/** Files with errors must not block later requests for the same folder. */
	@Test(timeout = 60000)
	public void testRebuildAfterErrors() throws Exception {
		IndexRegistry registry = createRegistry();
		File folder = createFolderWithBrokenFile();
		try {
			new IndexingProgressTracker().attachTo(registry.getQueue());
			LuceneIndex index = new FileIndex(registry.getIndexParentDir(), folder);
			assertNull(registry.getQueue().addTask(index, IndexAction.CREATE));
			for (int i = 0; i < 2; i++) {
				waitUntilQueueEmpty(registry);
				assertTrue(index.hasErrorsDeep());
				assertEquals(Arrays.asList(index), registry.getIndexes());
				assertNull(registry.getQueue().addTask(index, IndexAction.REBUILD));
			}
			waitUntilQueueEmpty(registry);
			assertEquals(Arrays.asList(index), registry.getIndexes());
		}
		finally {
			cleanUp(registry, folder);
		}
	}

	/** A rejected rebuild must not remove the index from the registry. */
	@Test(timeout = 60000)
	public void testRejectedRebuildKeepsIndex() throws Exception {
		IndexRegistry registry = createRegistry();
		File folder = createFolderWithBrokenFile();
		try {
			// Like the desktop application, leave the finished task in the queue
			final CountDownLatch finished = new CountDownLatch(1);
			registry.getQueue().addListeners(new ExistingTasksHandler() {
				public void handleExistingTasks(List<Task> tasks) {
				}
			}, new Event.Listener<Task>() {
				public void update(Task task) {
					task.evtFinished.add(new Event.Listener<Boolean>() {
						public void update(Boolean hadErrors) {
							finished.countDown();
						}
					});
					task.setReady();
				}
			}, new Event.Listener<Task>() {
				public void update(Task task) {
				}
			});
			LuceneIndex index = new FileIndex(registry.getIndexParentDir(), folder);
			assertNull(registry.getQueue().addTask(index, IndexAction.CREATE));
			assertTrue(finished.await(30, TimeUnit.SECONDS));
			assertEquals(Rejection.SAME_IN_QUEUE, registry.getQueue().addTask(index, IndexAction.REBUILD));
			assertEquals(Arrays.asList(index), registry.getIndexes());
		}
		finally {
			cleanUp(registry, folder);
		}
	}

	private static IndexRegistry createRegistry() throws Exception {
		AppUtil.Const.autoInit();
		File indexParentDir = Files.createTempDirectory("docfetcher-indexes").toFile();
		IndexRegistry registry = new IndexRegistry(indexParentDir, 10, 1000);
		registry.load(Cancelable.nullCancelable);
		return registry;
	}

	private static File createFolderWithBrokenFile() throws Exception {
		File folder = Files.createTempDirectory("docfetcher-docs").toFile();
		Files.write(new File(folder, "good.txt").toPath(), "word".getBytes("UTF-8"));
		Files.write(new File(folder, "broken.pdf").toPath(), "not a pdf".getBytes("UTF-8"));
		return folder;
	}

	private static void waitUntilQueueEmpty(IndexRegistry registry) throws Exception {
		final List<Task> remaining = new ArrayList<Task>();
		Event.Listener<Task> ignore = new Event.Listener<Task>() {
			public void update(Task task) {
			}
		};
		long end = System.currentTimeMillis() + 15000;
		do {
			Thread.sleep(50);
			remaining.clear();
			registry.getQueue().addListeners(new ExistingTasksHandler() {
				public void handleExistingTasks(List<Task> tasks) {
					remaining.addAll(tasks);
				}
			}, ignore, ignore);
			registry.getQueue().removeListeners(ignore, ignore);
		} while (!remaining.isEmpty() && System.currentTimeMillis() < end);
		assertEquals(new ArrayList<Task>(), remaining);
	}

	private static void cleanUp(IndexRegistry registry, File folder) throws Exception {
		registry.getQueue().shutdown(new CancelHandler() {
			public CancelAction cancel() {
				return CancelAction.KEEP;
			}
		});
		registry.getSearcher().shutdown();
		Util.deleteRecursively(registry.getIndexParentDir());
		Util.deleteRecursively(folder);
	}

}
