import { contextBridge, ipcRenderer } from 'electron';
import {
  BRIDGE_CHANNEL,
  errorResponse,
  isBridgeRequest,
  type BridgeEvent,
  type BridgeEventMessage,
} from '@nightingale/shared/bridge';

/**
 * The desktop app's half of the bridge's relay transport, the one the
 * Firefox extension's content script (web/extension/entrypoints/relay.content.ts)
 * provides: the page's window messages go to the main process over IPC, and
 * the answers and pushes come back as window messages. The page's own code
 * (detectExtension, relayBridge) is unchanged.
 *
 * It runs in an isolated world, so the page can't reach ipcRenderer.
 */

/**
 * Tells the site it's the desktop app (web/app/src/config.ts), so it doesn't
 * ask for the extension, and gives its Settings page the app's own settings
 * (web/app/src/desktop.ts).
 */
contextBridge.exposeInMainWorld('nightingaleDesktop', {
  platform: process.platform,
  settings: {
    get: () => ipcRenderer.invoke('nightingale-desktop:settings'),
    set: (change: unknown) => ipcRenderer.invoke('nightingale-desktop:set-settings', change),
  },
  paths: {
    root: () => ipcRenderer.invoke('nightingale-app:get-root'),
  },
  downloads: {
    save: (name: string, extension: string, bytes: Uint8Array) =>
      ipcRenderer.invoke('nightingale-downloads:save', name, extension, bytes),
    reveal: (path: string | null) => ipcRenderer.invoke('nightingale-downloads:reveal', path),
  },
  config: {
    get: () => ipcRenderer.invoke('nightingale-config:get'),
    set: (patch: unknown) => ipcRenderer.invoke('nightingale-config:set', patch),
  },
  playback: {
    get: () => ipcRenderer.invoke('nightingale-playback:get'),
    set: (state: unknown) => ipcRenderer.invoke('nightingale-playback:set', state),
    saveNow: (state: unknown) => ipcRenderer.send('nightingale-playback:save-now', state),
    updateThumbar: (state: {
      hasTrack: boolean;
      playing: boolean;
      hasNext: boolean;
      shuffle: boolean;
      repeat: 'off' | 'all' | 'one';
    }) => ipcRenderer.send('nightingale-playback:thumbar', state),
    onThumbarAction: (callback: (action: 'toggleShuffle' | 'previous' | 'togglePlay' | 'next' | 'cycleRepeat') => void) => {
      const handler = (_event: unknown, action: 'toggleShuffle' | 'previous' | 'togglePlay' | 'next' | 'cycleRepeat') =>
        callback(action);
      ipcRenderer.on('nightingale-playback:thumbar-action', handler);
      return () => ipcRenderer.removeListener('nightingale-playback:thumbar-action', handler);
    },
  },
  windowControls: {
    minimize: () => ipcRenderer.send('window:minimize'),
    maximize: () => ipcRenderer.send('window:maximize'),
    close: () => ipcRenderer.send('window:close'),
  },
  window: {
    state: () => ipcRenderer.invoke('nightingale-window:state'),
    setFullScreen: (on: boolean) => ipcRenderer.invoke('nightingale-window:set-fullscreen', on),
    onStateChange: (callback: (state: { maximized: boolean; fullscreen: boolean }) => void) => {
      const handler = (_event: unknown, value: { maximized: boolean; fullscreen: boolean }) => callback(value);
      ipcRenderer.on('nightingale-desktop:window-state', handler);
      return () => ipcRenderer.removeListener('nightingale-desktop:window-state', handler);
    },
  },
});

window.addEventListener('message', (event: MessageEvent) => {
  if (event.source !== window || event.origin !== location.origin) return;
  if (!isBridgeRequest(event.data)) return;
  const request = event.data;
  ipcRenderer
    .invoke('nightingale-bridge:call', request)
    .then((response: unknown) => {
      if (response) window.postMessage(response, location.origin);
    })
    .catch((error: unknown) => window.postMessage(errorResponse(request.id, 'internal', String(error)), location.origin));
});

ipcRenderer.on('nightingale-bridge:event', (_event, payload: BridgeEvent) => {
  const message: BridgeEventMessage = { channel: BRIDGE_CHANNEL, direction: 'event', payload };
  window.postMessage(message, location.origin);
});
