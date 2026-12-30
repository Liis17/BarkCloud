import React from 'react';
import { apiGet } from '../lib/api';
import { cursorQuery, DEFAULT_SORT, sortQuery, type SortChoice } from '../lib/sort';
import type { MediaItem, Page } from '../lib/types';

/** cursor — параметры запроса следующей страницы. */
interface CacheEntry { sort: SortChoice; items: MediaItem[]; cursor: string; done: boolean; loaded: boolean }
interface GalleryState {
  key: string;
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

/** Галерея хранит в кеше один порядок: после загрузок обновляется только открытый список. */
function restore(kind: 'photo' | 'video', sort: SortChoice): CacheEntry | null {
  const entry = cache.get(kind);
  return entry?.sort === sort ? entry : null;
}

function mergeItems(first: MediaItem[], second: MediaItem[]): MediaItem[] {
  const seen = new Set<string>();
  return [...first, ...second].filter((item) => {
    if (seen.has(item.id)) return false;
    seen.add(item.id);
    return true;
  });
}

/** Пауза перед перечитыванием отсортированного списка: пачка загрузок обновляет его один раз. */
const SORTED_REFRESH_DELAY = 1000;

/** Бесконечная прокрутка галереи: cursor-пагинация /api/cloud/media + IntersectionObserver. */
export function useInfiniteMedia(kind: 'photo' | 'video', sort: SortChoice = DEFAULT_SORT) {
  const key = `${kind}:${sort}`;
  const listUrl = '/api/cloud/media?kind=' + encodeURIComponent(kind) + sortQuery(sort);
  const initial = React.useRef<CacheEntry | null>(null);
  const initialized = React.useRef(false);
  if (!initialized.current) {
    initial.current = restore(kind, sort);
    initialized.current = true;
  }

  const [state, setState] = React.useState<GalleryState>(() => ({
    key,
    items: initial.current?.items || [],
    loading: !initial.current?.loaded,
    hasLoadedPage: initial.current?.loaded || false,
    done: initial.current?.done || false,
    error: null,
  }));
  const currentKeyRef = React.useRef(key);
  currentKeyRef.current = key;
  const itemsRef = React.useRef(initial.current?.items || []);
  const cursorRef = React.useRef(initial.current?.cursor || '');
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
    if (currentKeyRef.current !== key || busyRef.current || doneRef.current || (errorRef.current && !force)) return;
    const requestKey = key;
    const cursor = cursorRef.current;
    const requestId = ++requestIdRef.current;
    const controller = new AbortController();
    requestControllerRef.current?.abort();
    requestControllerRef.current = controller;
    busyRef.current = true;
    errorRef.current = null;
    setState((previous) => previous.key === requestKey
      ? { ...previous, loading: true, error: null }
      : previous);

    const url = listUrl + '&limit=60' + cursor;
    const isCurrent = () => generation === generationRef.current
      && requestId === requestIdRef.current
      && requestKey === currentKeyRef.current
      && !controller.signal.aborted;

    try {
      const data = await apiGet<Page<MediaItem>>(url, { signal: controller.signal });
      if (!isCurrent()) return;

      const nextItems = mergeItems(itemsRef.current, data.items || []);
      const nextCursor = cursorQuery(data);
      itemsRef.current = nextItems;
      cursorRef.current = nextCursor;
      doneRef.current = !nextCursor;
      loadedRef.current = true;
      cache.set(kind, { sort, items: nextItems, cursor: nextCursor, done: doneRef.current, loaded: true });
      setState((previous) => previous.key === requestKey
        ? { ...previous, items: nextItems, done: doneRef.current, hasLoadedPage: true, error: null }
        : previous);
    } catch (cause) {
      if (!isCurrent()) return;
      const error = cause instanceof Error ? cause : new Error(String(cause));
      errorRef.current = error;
      setState((previous) => previous.key === requestKey ? { ...previous, error } : previous);
    } finally {
      if (isCurrent()) {
        busyRef.current = false;
        requestControllerRef.current = null;
        setState((previous) => previous.key === requestKey ? { ...previous, loading: false } : previous);
      }
    }
  }, [kind, sort, key, listUrl]);

  React.useEffect(() => {
    const generation = ++generationRef.current;
    requestIdRef.current++;
    requestControllerRef.current?.abort();
    headControllerRef.current?.abort();
    busyRef.current = false;

    const restored = restore(kind, sort);
    itemsRef.current = restored?.items || [];
    cursorRef.current = restored?.cursor || '';
    doneRef.current = restored?.done || false;
    loadedRef.current = restored?.loaded || false;
    errorRef.current = null;
    setState({
      key,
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
          sort,
          items: itemsRef.current,
          cursor: cursorRef.current,
          done: doneRef.current,
          loaded: loadedRef.current,
        });
      }
    };
  }, [kind, sort, key, loadMore]);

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
    cursorRef.current = '';
    doneRef.current = false;
    loadedRef.current = false;
    errorRef.current = null;
    cache.set(kind, { sort, items: [], cursor: '', done: false, loaded: false });
    setState({ key, items: [], loading: true, hasLoadedPage: false, done: false, error: null });
    void loadMore(true, generation);
  }, [kind, sort, key, loadMore]);

  const prependItems = React.useCallback((fresh: MediaItem[]) => {
    if (currentKeyRef.current !== key || fresh.length === 0) return;
    const nextItems = mergeItems(fresh, itemsRef.current);
    itemsRef.current = nextItems;
    cache.set(kind, { sort, items: nextItems, cursor: cursorRef.current, done: doneRef.current, loaded: loadedRef.current });
    setState((previous) => previous.key === key ? { ...previous, items: nextItems } : previous);
  }, [kind, sort, key]);

  const refreshHead = React.useCallback(async (beforeApply?: () => void, isCurrent?: () => boolean): Promise<boolean> => {
    if (currentKeyRef.current !== key) return false;
    const generation = generationRef.current;
    headControllerRef.current?.abort();
    const controller = new AbortController();
    headControllerRef.current = controller;
    const isStale = () => generation !== generationRef.current || key !== currentKeyRef.current
      || controller.signal.aborted || isCurrent?.() === false;
    try {
      if (sort !== DEFAULT_SORT) {
        await new Promise((resolve) => setTimeout(resolve, SORTED_REFRESH_DELAY));
        if (isStale()) return false;
        // Новый файл может встать в любое место списка: перечитываем столько же, сколько уже загружено.
        const before = itemsRef.current;
        let items: MediaItem[] = [];
        let cursor = '';
        do {
          const data = await apiGet<Page<MediaItem>>(listUrl + '&limit=200' + cursor, { signal: controller.signal });
          if (isStale()) return false;
          items = mergeItems(items, data.items || []);
          cursor = cursorQuery(data);
        } while (cursor && items.length < itemsRef.current.length);

        // Удалённое из списка за время чтения не возвращаем.
        const kept = new Set(itemsRef.current.map((item) => item.id));
        const removed = new Set(before.filter((item) => !kept.has(item.id)).map((item) => item.id));
        items = items.filter((item) => !removed.has(item.id));

        // Страница по прежнему курсору больше не подходит: продолжаем с нового.
        const resume = busyRef.current || doneRef.current;
        requestIdRef.current++;
        requestControllerRef.current?.abort();
        requestControllerRef.current = null;
        busyRef.current = false;
        beforeApply?.();
        itemsRef.current = items;
        cursorRef.current = cursor;
        doneRef.current = !cursor;
        loadedRef.current = true;
        errorRef.current = null;
        cache.set(kind, { sort, items, cursor, done: !cursor, loaded: true });
        setState({ key, items, loading: false, hasLoadedPage: true, done: !cursor, error: null });
        if (resume) void loadMore();
        return true;
      }
      const data = await apiGet<Page<MediaItem>>(listUrl + '&limit=60', { signal: controller.signal });
      if (isStale()) return false;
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
  }, [kind, sort, key, listUrl, loadMore, prependItems]);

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
    if (currentKeyRef.current !== key) return;
    const nextItems = update(itemsRef.current);
    itemsRef.current = nextItems;
    cache.set(kind, { sort, items: nextItems, cursor: cursorRef.current, done: doneRef.current, loaded: loadedRef.current });
    setState((previous) => previous.key === key ? { ...previous, items: nextItems } : previous);
  }, [kind, sort, key]);

  const removeItem = React.useCallback((id: string) => updateItems((items) => items.filter((item) => item.id !== id)), [updateItems]);
  const updateItem = React.useCallback((id: string, patch: Partial<MediaItem>) => {
    updateItems((items) => items.map((item) => item.id === id ? { ...item, ...patch } : item));
  }, [updateItems]);

  const activeState = state.key === key ? state : null;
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
