import React from 'react';
import type { MediaItem } from '../lib/types';

const scrollPositions = new Map<'photo' | 'video', number>();

/** Новый порядок галереи показываем с начала. */
export function resetMediaGalleryScroll(kind: 'photo' | 'video') {
  scrollPositions.set(kind, 0);
  const container = document.querySelector<HTMLElement>('.content');
  if (container) container.scrollTop = 0;
}

export function useMediaGalleryScroll(kind: 'photo' | 'video', active: boolean, items: MediaItem[]) {
  const pendingAnchorRef = React.useRef<{ id: string; top: number } | null>(null);
  const activeRef = React.useRef(active);
  activeRef.current = active;

  const preserveVisibleItem = React.useCallback(() => {
    if (!activeRef.current) return;
    const container = document.querySelector<HTMLElement>('.content');
    if (!container) return;
    const containerTop = container.getBoundingClientRect().top;
    const visible = Array.from(container.querySelectorAll<HTMLElement>('.photo[data-media-id], .vcard[data-media-id]'))
      .find((element) => element.getBoundingClientRect().bottom > containerTop);
    if (visible?.dataset.mediaId) {
      pendingAnchorRef.current = { id: visible.dataset.mediaId, top: visible.getBoundingClientRect().top };
    }
  }, []);

  React.useLayoutEffect(() => {
    const container = document.querySelector<HTMLElement>('.content');
    if (!container) return;
    if (!active) {
      container.scrollTop = 0;
      return;
    }

    container.scrollTop = scrollPositions.get(kind) || 0;
    const save = () => scrollPositions.set(kind, container.scrollTop);
    container.addEventListener('scroll', save, { passive: true });
    return () => {
      scrollPositions.set(kind, container.scrollTop);
      container.removeEventListener('scroll', save);
    };
  }, [kind, active]);

  React.useLayoutEffect(() => {
    const anchor = pendingAnchorRef.current;
    if (!anchor) return;
    pendingAnchorRef.current = null;
    const container = document.querySelector<HTMLElement>('.content');
    const element = Array.from(document.querySelectorAll<HTMLElement>('.photo[data-media-id], .vcard[data-media-id]'))
      .find((candidate) => candidate.dataset.mediaId === anchor.id);
    if (container && element) container.scrollTop += element.getBoundingClientRect().top - anchor.top;
  }, [items]);

  return preserveVisibleItem;
}
