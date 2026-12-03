import React from 'react';
import { apiGet } from '../lib/api';
import type { MediaItem, Page } from '../lib/types';

interface Cursor { at: string; id: string }
interface CacheEntry { items: MediaItem[]; cursor: Cursor | null; done: boolean; loaded: boolean }
interface GalleryState {
  kind: 'photo' | 'video';
  items: MediaItem[];
  loading: boolean;
  hasLoadedPage: boolean;
  done: boolean;
  error: Error | null;
}

const cache = new Map<'photo' | 'video', CacheEntry>();

export function clearInfiniteMediaCache() {
  cache.clear();
}

function mergeItems(first: MediaItem[], second: MediaItem[]): MediaItem[] {
  const seen = new Set<string>();
  return [...first, ...second].filter((item) => {
    if (seen.has(item.id)) return false;
    seen.add(item.id);
    return true;
  });
}

/** Бесконечная прокрутка галереи: cursor-пагинация /api/cloud/media + IntersectionObserver. */
export function useInfiniteMedia(kind: 'photo' | 'video') {
  const initial = React.useRef<CacheEntry | null>(null);
  const initialized = React.useRef(false);
  if (!initialized.current) {
    initial.current = cache.get(kind) || null;
    initialized.current = true;
  }

  const [state, setState] = React.useState<GalleryState>(() => ({
    kind,
    items: initial.current?.items || [],
    loading: !initial.current?.loaded,
    hasLoadedPage: initial.current?.loaded || false,
    done: initial.current?.done || false,
    error: null,
  }));
  const currentKindRef = React.useRef(kind);
  currentKindRef.current = kind;
  const itemsRef = React.useRef(initial.current?.items || []);
  const cursorRef = React.useRef<Cursor | null>(initial.current?.cursor || null);
  const doneRef = React.useRef(initial.current?.done || false);
  const loadedRef = React.useRef(initial.current?.loaded || false);
  const errorRef = React.useRef<Error | null>(null);
  const busyRef = React.useRef(false);
  const generationRef = React.useRef(0);
  const requestIdRef = React.useRef(0);
  const requestControllerRef = React.useRef<AbortController | null>(null);
  const headControllerRef = React.useRef<AbortController | null>(null);
  const observerRef = React.useRef<IntersectionObserver | null>(null);
  const sentinelNodeRef = React.useRef<HTMLDivElement | null>(null);

  const loadMore = React.useCallback(async (force = false, generation = generationRef.current) => {
    if (currentKindRef.current !== kind || busyRef.current || doneRef.current || (errorRef.current && !force)) return;
    const requestKind = kind;
    const cursor = cursorRef.current;
    const requestId = ++requestIdRef.current;
    const controller = new AbortController();
    requestControllerRef.current?.abort();
    requestControllerRef.current = controller;
    busyRef.current = true;
    errorRef.current = null;
    setState((previous) => previous.kind === requestKind
      ? { ...previous, loading: true, error: null }
      : previous);

    let url = '/api/cloud/media?kind=' + encodeURIComponent(requestKind) + '&limit=60';
    if (cursor) url += '&cursorAt=' + encodeURIComponent(cursor.at) + '&cursorId=' + encodeURIComponent(cursor.id);
    const isCurrent = () => generation === generationRef.current
      && requestId === requestIdRef.current
      && requestKind === currentKindRef.current
      && !controller.signal.aborted;

    try {
      const data = await apiGet<Page<MediaItem>>(url, { signal: controller.signal });
      if (!isCurrent()) return;

      const nextItems = mergeItems(itemsRef.current, data.items || []);
      const nextCursor = data.nextCursorAt && data.nextCursorId
        ? { at: data.nextCursorAt, id: data.nextCursorId }
        : null;
      itemsRef.current = nextItems;
      cursorRef.current = nextCursor;
      doneRef.current = !nextCursor;
      loadedRef.current = true;
      cache.set(requestKind, { items: nextItems, cursor: nextCursor, done: doneRef.current, loaded: true });
      setState((previous) => previous.kind === requestKind
        ? { ...previous, items: nextItems, done: doneRef.current, hasLoadedPage: true, error: null }
        : previous);
    } catch (cause) {
      if (!isCurrent()) return;
      const error = cause instanceof Error ? cause : new Error(String(cause));
      errorRef.current = error;
      setState((previous) => previous.kind === requestKind ? { ...previous, error } : previous);
    } finally {
      if (isCurrent()) {
        busyRef.current = false;
        requestControllerRef.current = null;
        setState((previous) => previous.kind === requestKind ? { ...previous, loading: false } : previous);
      }
    }
  }, [kind]);

  React.useEffect(() => {
    const generation = ++generationRef.current;
    requestIdRef.current++;
    requestControllerRef.current?.abort();
    headControllerRef.current?.abort();
    busyRef.current = false;

    const restored = cache.get(kind) || null;
    itemsRef.current = restored?.items || [];
    cursorRef.current = restored?.cursor || null;
    doneRef.current = restored?.done || false;
    loadedRef.current = restored?.loaded || false;
    errorRef.current = null;
    setState({
      kind,
      items: itemsRef.current,
      loading: !loadedRef.current,
      hasLoadedPage: loadedRef.current,
      done: doneRef.current,
      error: null,
    });

    if (!loadedRef.current) void loadMore(false, generation);

    return () => {
      generationRef.current++;
      requestIdRef.current++;
      requestControllerRef.current?.abort();
      headControllerRef.current?.abort();
      busyRef.current = false;
      if (loadedRef.current || itemsRef.current.length || cache.has(kind)) {
        cache.set(kind, {
          items: itemsRef.current,
          cursor: cursorRef.current,
          done: doneRef.current,
          loaded: loadedRef.current,
        });
      }
    };
  }, [kind, loadMore]);

  const retry = React.useCallback(() => {
    if (!errorRef.current) return;
    errorRef.current = null;
    void loadMore(true);
  }, [loadMore]);

  const reload = React.useCallback(() => {
    const generation = ++generationRef.current;
    requestIdRef.current++;
    requestControllerRef.current?.abort();
    headControllerRef.current?.abort();
    requestControllerRef.current = null;
    headControllerRef.current = null;
    busyRef.current = false;
    itemsRef.current = [];
    cursorRef.current = null;
    doneRef.current = false;
    loadedRef.current = false;
    errorRef.current = null;
    cache.set(kind, { items: [], cursor: null, done: false, loaded: false });
    setState({ kind, items: [], loading: true, hasLoadedPage: false, done: false, error: null });
    void loadMore(true, generation);
  }, [kind, loadMore]);

  const prependItems = React.useCallback((fresh: MediaItem[]) => {
    if (currentKindRef.current !== kind || fresh.length === 0) return;
    const nextItems = mergeItems(fresh, itemsRef.current);
    itemsRef.current = nextItems;
    cache.set(kind, { items: nextItems, cursor: cursorRef.current, done: doneRef.current, loaded: loadedRef.current });
    setState((previous) => previous.kind === kind ? { ...previous, items: nextItems } : previous);
  }, [kind]);

  const refreshHead = React.useCallback(async (beforeApply?: () => void, isCurrent?: () => boolean): Promise<boolean> => {
    if (currentKindRef.current !== kind) return false;
    const generation = generationRef.current;
    headControllerRef.current?.abort();
    const controller = new AbortController();
    headControllerRef.current = controller;
    try {
      const data = await apiGet<Page<MediaItem>>(
        '/api/cloud/media?kind=' + encodeURIComponent(kind) + '&limit=60',
        { signal: controller.signal },
      );
      if (generation !== generationRef.current || kind !== currentKindRef.current || controller.signal.aborted || isCurrent?.() === false) return false;
      const fresh = data.items || [];
      if (fresh.length === 0) return true;
      beforeApply?.();
      prependItems(fresh);
      return true;
    } catch {
      // A head refresh is opportunistic; page loading and its retry state are independent.
      return false;
    } finally {
      if (headControllerRef.current === controller) headControllerRef.current = null;
    }
  }, [kind, prependItems]);

  const loadMoreRef = React.useRef(loadMore);
  loadMoreRef.current = loadMore;

  const observeSentinel = React.useCallback(() => {
    observerRef.current?.disconnect();
    observerRef.current = null;
    const node = sentinelNodeRef.current;
    if (!node) return;
    const observer = new IntersectionObserver((entries) => {
      if (entries[0]?.isIntersecting) loadMoreRef.current();
    }, { rootMargin: '600px' });
    observer.observe(node);
    observerRef.current = observer;
  }, []);

  const sentinelRef = React.useCallback((node: HTMLDivElement | null) => {
    sentinelNodeRef.current = node;
    observeSentinel();
  }, [observeSentinel]);

  React.useEffect(() => {
    observeSentinel();
    return () => observerRef.current?.disconnect();
  }, [observeSentinel]);

  const updateItems = React.useCallback((update: (items: MediaItem[]) => MediaItem[]) => {
    if (currentKindRef.current !== kind) return;
    const nextItems = update(itemsRef.current);
    itemsRef.current = nextItems;
    cache.set(kind, { items: nextItems, cursor: cursorRef.current, done: doneRef.current, loaded: loadedRef.current });
    setState((previous) => previous.kind === kind ? { ...previous, items: nextItems } : previous);
  }, [kind]);

  const removeItem = React.useCallback((id: string) => updateItems((items) => items.filter((item) => item.id !== id)), [updateItems]);
  const updateItem = React.useCallback((id: string, patch: Partial<MediaItem>) => {
    updateItems((items) => items.map((item) => item.id === id ? { ...item, ...patch } : item));
  }, [updateItems]);

  const activeState = state.kind === kind ? state : null;
  return {
    items: activeState?.items || [],
    loading: activeState?.loading ?? true,
    hasLoadedPage: activeState?.hasLoadedPage || false,
    done: activeState?.done || false,
    error: activeState?.error || null,
    sentinelRef,
    removeItem,
    updateItem,
    reload,
    retry,
    prependItems,
    refreshHead,
  };
}
