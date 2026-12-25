/*******************************************************************************
 * Copyright (c) 2018 Tran Nam Quang
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 *    Tran Nam Quang - removed some external dependencies; minor tweaks
 *******************************************************************************/

package net.sourceforge.docfetcher.gui;

import java.io.File;

import jxgrabkey.HotkeyConflictException;
import jxgrabkey.JXGrabKey;
import net.sourceforge.docfetcher.enums.SystemConf;
import net.sourceforge.docfetcher.util.Event;
import net.sourceforge.docfetcher.util.Util;

/**
 * @author Tran Nam Quang
 */
public final class HotkeyHandler {
	
	private static final int HOTKEY_ID = 1;
	
	public final Event<Void> evtHotkeyPressed = new Event<Void> ();
	
	private final HotkeyListenerImpl impl = new HotkeyListenerImpl();
	
	/*
	 * The native library is only loaded when the hotkey is registered, so it
	 * must not be used before that.
	 */
	private volatile boolean wasRegistered = false;
	
	public boolean registerHotkey(int mask, int key) {
		if (!wasRegistered) {
			impl.init(this);
			wasRegistered = true;
		}
		return impl.registerHotkey(HOTKEY_ID, mask, key);
	}
	
	public void unregisterHotkey() {
		if (wasRegistered) {
			impl.unregisterHotkey(HOTKEY_ID);
		}
	}
	
	public void shutdown() {
		if (wasRegistered) {
			impl.unregisterHotkey(HOTKEY_ID);
			impl.shutdown();
		}
	}

	void onHotKey(int hotkey_id) {
		if (hotkey_id != HOTKEY_ID)
			return;
		evtHotkeyPressed.fire(null);
	}
	
}

final class HotkeyListenerImpl {
	public void init(final HotkeyHandler listener) {
		boolean isDev = SystemConf.Bool.IsDevelopmentVersion.get();
		int arch = Util.IS_64_BIT_JVM ? 64 : 32;
		
		String libPath = isDev ? "lib/jxgrabkey" : "lib";
		libPath = String.format("%s/libJXGrabKey%d.so", libPath, arch);
		System.load(Util.getAbsPath(new File(libPath)));
		
		JXGrabKey.getInstance().addHotkeyListener(new jxgrabkey.HotkeyListener(){
			public void onHotkey(int hotkey_id) {
				listener.onHotKey(hotkey_id);
			}
        });
	}

	public boolean registerHotkey(int id, int mask, int key) {
		try {
			JXGrabKey.getInstance().registerAwtHotkey(id,
					KeyCodeTranslator.translateSWTModifiers(mask),
					KeyCodeTranslator.translateSWTKey(key));
			return true;
		}
		catch (HotkeyConflictException e) {
			return false;
		}
	}
	
	public void unregisterHotkey(int id) {
		JXGrabKey.getInstance().unregisterHotKey(id);
	}

	public void shutdown() {
        JXGrabKey.getInstance().cleanUp();
	}
}