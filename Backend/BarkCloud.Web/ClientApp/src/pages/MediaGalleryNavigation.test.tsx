import React from 'react';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useNavigate } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { MediaItem, Page } from '../lib/types';
import { PhotosPage } from './PhotosPage';
import { VideosPage } from './VideosPage';

const mocks = vi.hoisted(() => ({ apiGet: vi.fn(), attachVersion: 0, toast: vi.fn() }));
vi.mock('../lib/api', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../lib/api')>()),
  apiGet: mocks.apiGet,
}));
vi.mock('../hooks/useUploadManager', () => ({
  useUploadActions: () => ({ enqueue: vi.fn(), attachVersion: mocks.attachVersion }),
}));
vi.mock('../hooks/useMediaStats', () => ({ useMediaStats: () => ({ stats: null, refresh: vi.fn() }) }));
vi.mock('../hooks/useMediaActions', () => ({ useMediaActions: () => ({ overlay: null, api: {}, openMenu: vi.fn() }) }));
vi.mock('../hooks/useBulkMedia', () => ({
  useBulkMedia: () => ({ bar: null, overlay: null, active: false, isSelected: () => false, setAnchor: vi.fn(), toggle: vi.fn() }),
}));
vi.mock('../hooks/useFileDrop', () => ({ useFileDrop: () => ({ over: false, dropHandlers: {} }) }));
vi.mock('../hooks/useToast', () => ({ useToast: () => [null, mocks.toast] }));
vi.mock('../hooks/usePageHeader', () => ({ usePageHeader: vi.fn() }));
vi.mock('../components/media/MediaThumb', () => ({ MediaThumb: () => <div /> }));
vi.mock('../components/media/Lightbox', () => ({ Lightbox: () => null }));
vi.mock('../components/memories/MemoriesStrip', () => ({ MemoriesStrip: () => null }));
vi.mock('../components/search/MediaSearchResults', () => ({ MediaSearchResults: () => <div data-testid="media-search" /> }));

const observers: MockIntersectionObserver[] = [];
class MockIntersectionObserver {
  callback: IntersectionObserverCallback;
  constructor(callback: IntersectionObserverCallback) { this.callback = callback; observers.push(this); }
  observe() {}
  disconnect() {}
  trigger() { this.callback([{ isIntersecting: true } as IntersectionObserverEntry], this as unknown as IntersectionObserver); }
}

function media(id: string, kind: 'photo' | 'video' = 'photo'): MediaItem {
  return {
    id, name: id, ext: kind === 'photo' ? 'jpg' : 'mp4', kind,
    iconKind: kind === 'photo' ? 'img' : 'vid', size: 1, sizeLabel: '1 Б', width: 100, height: 100,
    previews: [], createdAt: '2026-01-01T00:00:00.000Z', uploadedAt: '2026-01-01T00:00:00.000Z',
    entriesCount: 1, entryNames: [id], entryIds: [`entry-${id}`],
  };
}

function page(items: MediaItem[], nextCursorAt?: string, nextCursorId?: string): Page<MediaItem> {
  return { items, nextCursorAt, nextCursorId } as Page<MediaItem>;
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((res) => { resolve = res; });
  return { promise, resolve };
}

function Nav() {
  const navigate = useNavigate();
  return (
    <nav>
      <button onClick={() => navigate('/photos')}>Фото</button>
      <button onClick={() => navigate('/videos')}>Видео</button>
      <button onClick={() => navigate('/files')}>Вне галереи</button>
      <button onClick={() => navigate('/photos?q=поиск')}>Поиск фото</button>
      <button onClick={() => navigate('/photos?open=loaded-photo-1')}>Открыть фото</button>
      <button onClick={() => navigate(-1)}>Назад</button>
      <button onClick={() => navigate(1)}>Вперёд</button>
    </nav>
  );
}

function TestApp() {
  const [version, setVersion] = React.useState(mocks.attachVersion);
  mocks.attachVersion = version;
  return (
    <MemoryRouter initialEntries={['/photos']}>
      <button onClick={() => setVersion((current) => current + 1)}>Файл прикреплён</button>
      <div className="content">
        <Nav />
        <Routes>
          <Route path="/photos" element={<PhotosPage />} />
          <Route path="/videos" element={<VideosPage />} />
          <Route path="/files" element={<div>Файлы</div>} />
        </Routes>
      </div>
    </MemoryRouter>
  );
}

beforeEach(() => {
  observers.length = 0;
  mocks.apiGet.mockReset();
  vi.stubGlobal('IntersectionObserver', MockIntersectionObserver);
});
afterEach(() => vi.unstubAllGlobals());

describe('media gallery state', () => {
  it('keeps an uploaded head item and the paged tail when the head resolves before the first page', async () => {
    const first = deferred<Page<MediaItem>>();
    const refreshedHead = deferred<Page<MediaItem>>();
    const tail = deferred<Page<MediaItem>>();
    const mediaCalls: string[] = [];
    mocks.apiGet.mockImplementation((url: string) => {
      if (url.startsWith('/api/cloud/media?')) {
        mediaCalls.push(url);
        if (mediaCalls.length === 1) return first.promise;
        if (mediaCalls.length === 2) return refreshedHead.promise;
        return tail.promise;
      }
      if (url === '/api/albums') return Promise.resolve({ albums: [] });
      return Promise.resolve({});
    });
    render(<TestApp />);

    await waitFor(() => expect(mediaCalls).toHaveLength(1));
    expect(mediaCalls).toHaveLength(1);
    fireEvent.click(screen.getByRole('button', { name: 'Файл прикреплён' }));
    await waitFor(() => expect(mediaCalls).toHaveLength(2));
    await act(async () => refreshedHead.resolve(page([media('uploaded-photo')])));
    await waitFor(() => expect(document.querySelector('[data-media-id="uploaded-photo"]')).not.toBeNull());
    await act(async () => first.resolve(page([media('loaded-photo-1'), media('loaded-photo-2')], 'tail-time', 'loaded-photo-2')));
    await waitFor(() => {
      expect(document.querySelector('[data-media-id="uploaded-photo"]')).not.toBeNull();
      expect(document.querySelector('[data-media-id="loaded-photo-2"]')).not.toBeNull();
    });

    act(() => observers[observers.length - 1].trigger());
    await waitFor(() => expect(mediaCalls).toHaveLength(3));
    expect(mediaCalls[2]).toContain('cursorAt=tail-time');
    await act(async () => tail.resolve(page([media('loaded-tail')])));
    await waitFor(() => expect(document.querySelector('[data-media-id="loaded-tail"]')).not.toBeNull());
  });

  it('restores the actual content scroll per kind and skips gallery restoration for search and deep links', async () => {
    mocks.apiGet.mockImplementation((url: string) => {
      if (url === '/api/albums') return Promise.resolve({ albums: [] });
      if (url.includes('kind=video')) return Promise.resolve(page([media('video-1', 'video')]));
      if (url.includes('kind=photo')) return Promise.resolve(page([media('loaded-photo-1'), media('loaded-photo-2')]));
      return Promise.resolve({});
    });
    render(<TestApp />);
    const content = document.querySelector('.content') as HTMLDivElement;
    await waitFor(() => expect(document.querySelector('[data-media-id="loaded-photo-1"]')).not.toBeNull());

    content.scrollTop = 345;
    fireEvent.scroll(content);
    fireEvent.click(screen.getByRole('button', { name: 'Видео' }));
    await waitFor(() => expect(document.querySelector('[data-media-id="video-1"]')).not.toBeNull());
    content.scrollTop = 120;
    fireEvent.scroll(content);
    fireEvent.click(screen.getByRole('button', { name: 'Назад' }));
    await waitFor(() => expect(document.querySelector('[data-media-id="loaded-photo-1"]')).not.toBeNull());
    expect(content.scrollTop).toBe(345);
    fireEvent.click(screen.getByRole('button', { name: 'Вперёд' }));
    await waitFor(() => expect(document.querySelector('[data-media-id="video-1"]')).not.toBeNull());
    expect(content.scrollTop).toBe(120);

    fireEvent.click(screen.getByRole('button', { name: 'Фото' }));
    content.scrollTop = 345;
    fireEvent.scroll(content);
    fireEvent.click(screen.getByRole('button', { name: 'Поиск фото' }));
    await waitFor(() => expect(screen.getByTestId('media-search')).toBeTruthy());
    expect(content.scrollTop).toBe(0);
    fireEvent.click(screen.getByRole('button', { name: 'Назад' }));
    await waitFor(() => expect(document.querySelector('[data-media-id="loaded-photo-1"]')).not.toBeNull());
    expect(content.scrollTop).toBe(345);

    fireEvent.click(screen.getByRole('button', { name: 'Открыть фото' }));
    await waitFor(() => expect(content.scrollTop).toBe(0));
  });

  it('preserves the visible media anchor when an upload adds files ahead of it', async () => {
    const calls: string[] = [];
    mocks.apiGet.mockImplementation((url: string) => {
      if (url === '/api/albums') return Promise.resolve({ albums: [] });
      if (url.startsWith('/api/cloud/media?')) {
        calls.push(url);
        if (mocks.attachVersion === 0 && calls.length === 1)
          return Promise.resolve(page([media('loaded-photo-1'), media('loaded-photo-2')]));
        return Promise.resolve(page([media('scroll-upload-' + mocks.attachVersion)]));
      }
      return Promise.resolve({});
    });
    render(<TestApp />);
    const content = document.querySelector('.content') as HTMLDivElement;
    await waitFor(() => expect(document.querySelector('[data-media-id="loaded-photo-2"]')).not.toBeNull());
    const anchor = document.querySelector('[data-media-id="loaded-photo-2"]') as HTMLElement;
    content.scrollTop = 300;
    fireEvent.scroll(content);
    const uploadedId = 'scroll-upload-' + (mocks.attachVersion + 1);
    let moved = false;
    vi.spyOn(anchor, 'getBoundingClientRect').mockImplementation(() => ({
      x: 0, y: moved && document.querySelector(`[data-media-id="${uploadedId}"]`) ? 320 : 100,
      top: moved && document.querySelector(`[data-media-id="${uploadedId}"]`) ? 320 : 100,
      left: 0, right: 100, bottom: 200, width: 100, height: 100, toJSON: () => ({}),
    }));
    moved = true;

    fireEvent.click(screen.getByRole('button', { name: 'Файл прикреплён' }));
    await waitFor(() => expect(document.querySelector(`[data-media-id="${uploadedId}"]`)).not.toBeNull());
    expect(content.scrollTop).toBe(520);
  });
});
