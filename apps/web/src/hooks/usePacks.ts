"use client";

import { useEffect, useState } from "react";
import init, { PackStore } from "@unsigned/transliterator-wasm";
import { ensurePack, loadAddedPacks, packIndex, typingInputMethods, type PackIndexEntry } from "@/lib/packs";

let storePromise: Promise<PackStore> | null = null;

function getStore(): Promise<PackStore> {
  if (!storePromise) {
    storePromise = init({ module_or_path: "/transliterator_wasm_bg.wasm" }).then(async () => {
      const store = new PackStore();
      await loadAddedPacks(store);
      return store;
    });
    storePromise.catch(() => {
      storePromise = null;
    });
  }
  return storePromise;
}

/**
 * The page's pack store and the typing input methods it can offer. `ready` turns true once the
 * selected input method and its transliteration and dictionary are loaded. Call `packsChanged`
 * after adding or removing packs.
 */
export function usePacks(inputMethodId: string | null) {
  const [store, setStore] = useState<PackStore | null>(null);
  const [defaultInputMethod, setDefaultInputMethod] = useState<string | null>(null);
  const [inputMethods, setInputMethods] = useState<PackIndexEntry[]>([]);
  const [readyId, setReadyId] = useState<string | null>(null);
  const [indexFailed, setIndexFailed] = useState(false);
  const [failedId, setFailedId] = useState<string | null>(null);
  const [revision, setRevision] = useState(0);

  useEffect(() => {
    let cancelled = false;
    getStore().then(async (s) => ({ s, ims: await typingInputMethods(s), index: await packIndex() }))
      .then(({ s, ims, index }) => {
        if (cancelled) return;
        setDefaultInputMethod(index.default_input_method);
        setStore(s);
        setInputMethods(ims);
      })
      .catch((err) => {
        if (!cancelled) setIndexFailed(true);
        console.error("Failed to load packs:", err);
      });
    return () => {
      cancelled = true;
    };
  }, [revision]);

  useEffect(() => {
    if (!store || !inputMethodId) return;
    let cancelled = false;
    ensurePack(store, inputMethodId)
      .then(() => !cancelled && setReadyId(inputMethodId))
      .catch((err) => {
        if (!cancelled) setFailedId(inputMethodId);
        console.error(`Failed to load ${inputMethodId}:`, err);
      });
    return () => {
      cancelled = true;
    };
  }, [store, inputMethodId]);

  return {
    store, inputMethods, defaultInputMethod,
    packsChanged: () => setRevision((r) => r + 1),
    ready: store !== null && readyId === inputMethodId,
    error: indexFailed || (inputMethodId !== null && failedId === inputMethodId) || (store !== null && !inputMethods.length),
  };
}
