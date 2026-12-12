import { act, fireEvent, render, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { MediaItem } from '../lib/types';
import { PhotosPage } from './PhotosPage';
import { VideosPage } from './VideosPage';

const mocks = vi.hoisted(() => ({
  apiGet: vi.fn(),
  items: [] as unknown[],
  attachVersion: 0,
  mediaRemoved: null as unknown,
  bulkRemoved: null as unknown,
  toast: vi.fn(),
  zeroStats: false,
  failNextStats: false,
  mediaError: null as Error | null,
  mediaLoaded: false,
  retryMedia: vi.fn(),
}));

vi.mock('../lib/api', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../lib/api')>()),
  apiGet: mocks.apiGet,
}));
vi.mock('../hooks/useInfiniteMedia', () => ({
  useInfiniteMedia: () => ({
    items: mocks.items,
    loading: false,
    done: false,
    error: mocks.mediaError,
    hasLoadedPage: mocks.mediaLoaded,
    sentinelRef: vi.fn(),
    removeItem: vi.fn(),
    updateItem: vi.fn(),
    prependItems: vi.fn(),
    retry: mocks.retryMedia,
    refreshHead: vi.fn(async () => {}),
  }),
}));
vi.mock('../hooks/useMediaActions', () => ({
  useMediaActions: (args: { onRemoved?: unknown }) => {
    mocks.mediaRemoved = args.onRemoved;
    return { overlay: null, api: {}, openMenu: vi.fn() };
  },
}));
vi.mock('../hooks/useBulkMedia', () => ({
  useBulkMedia: (args: { onRemovedBatch?: unknown }) => {
    mocks.bulkRemoved = args.onRemovedBatch;
    return {
      bar: null,
      overlay: null,
      active: false,
      isSelected: () => false,
      setAnchor: vi.fn(),
      toggle: vi.fn(),
    };
  },
}));
vi.mock('../hooks/useFileDrop', () => ({ useFileDrop: () => ({ over: false, dropHandlers: {} }) }));
vi.mock('../hooks/useToast', () => ({ useToast: () => [null, mocks.toast] }));
vi.mock('../hooks/useUploadManager', () => ({ useUploadActions: () => ({ enqueue: vi.fn(), attachVersion: mocks.attachVersion }) }));
vi.mock('../hooks/usePageHeader', () => ({ usePageHeader: vi.fn() }));
vi.mock('../components/media/MediaThumb', () => ({ MediaThumb: () => <div data-testid="media-thumb" /> }));
vi.mock('../components/media/Lightbox', () => ({ Lightbox: () => null }));
vi.mock('../components/memories/MemoriesStrip', () => ({ MemoriesStrip: () => null }));
vi.mock('../components/search/MediaSearchResults', () => ({ MediaSearchResults: () => null }));

function makeItems(kind: 'photo' | 'video'): MediaItem[] {
  return Array.from({ length: 60 }, (_, index) => ({
    id: `${kind}-${index}`,
    name: `${kind}-${index}`,
    ext: kind === 'photo' ? 'jpg' : 'mp4',
    kind,
    iconKind: kind === 'photo' ? 'img' : 'vid',
    size: 1_000_000,
    sizeLabel: '1 МБ',
    width: 1920,
    height: 1080,
    previews: [],
    createdAt: '2026-09-01T00:00:00.000Z',
    uploadedAt: '2026-09-01T00:00:00.000Z',
    entriesCount: 1,
    entryNames: [`${kind}-${index}`],
    entryIds: [`entry-${kind}-${index}`],
  }));
}

function statValue(container: HTMLElement, label: string): string | undefined {
  const stat = Array.from(container.querySelectorAll('.stat')).find(
    (node) => node.querySelector('.k')?.textContent === label,
  );
  return stat?.querySelector('.v')?.textContent;
}

beforeEach(() => {
  mocks.items = [];
  mocks.attachVersion = 0;
  mocks.mediaRemoved = null;
  mocks.bulkRemoved = null;
  mocks.toast.mockReset();
  mocks.zeroStats = false;
  mocks.failNextStats = false;
  mocks.mediaError = null;
  mocks.mediaLoaded = false;
  mocks.retryMedia.mockReset();
  mocks.apiGet.mockImplementation((url: string) => {
    if (url === '/api/albums') return Promise.resolve({ albums: [] });
    if (url.includes('/api/cloud/media/stats?kind=')) {
      if (mocks.failNextStats) {
        mocks.failNextStats = false;
        return Promise.reject(new Error('Статистика временно недоступна'));
      }
      if (mocks.zeroStats) return Promise.resolve({ totalCount: 0, totalSizeBytes: 0 });
      if (url.includes('kind=photo')) return Promise.resolve({ totalCount: 236, totalSizeBytes: 0 });
      if (url.includes('kind=video')) return Promise.resolve({ totalCount: 236, totalSizeBytes: 10 * 1024 * 1024 * 1024 });
    }
    return Promise.resolve({ items: [] });
  });
});

afterEach(() => vi.clearAllMocks());

describe('gallery media statistics', () => {
  it.each([
    ['photo', () => <PhotosPage />, 'Пока нет фотографий'],
    ['video', () => <VideosPage />, 'Пока нет видео'],
  ] as const)('%s first-page errors show retry instead of an empty gallery', async (_kind, page, emptyMessage) => {
    mocks.mediaError = new Error('Медиатека временно недоступна');
    const { getByRole, queryByText } = render(<MemoryRouter>{page()}</MemoryRouter>);

    expect(await getByRole('alert').textContent).toContain('Медиатека временно недоступна');
    expect(queryByText(emptyMessage)).toBeNull();
    fireEvent.click(getByRole('button', { name: 'Повторить' }));
    expect(mocks.retryMedia).toHaveBeenCalledOnce();
  });

  it.each([
    ['photo', () => <PhotosPage />],
    ['video', () => <VideosPage />],
  ] as const)('%s still treats an error as first-page when a head refresh supplied items', async (kind, page) => {
    mocks.items = makeItems(kind);
    mocks.mediaError = new Error('Первая страница недоступна');
    const { container, getByRole } = render(<MemoryRouter>{page()}</MemoryRouter>);

    expect(await getByRole('alert').textContent).toContain('Первая страница недоступна');
    expect(container.querySelector('[data-testid="media-thumb"]')).toBeNull();
    expect(container.querySelector('.infinite-sentinel')).toBeNull();
  });

  it.each([
    ['photo', () => <PhotosPage />],
    ['video', () => <VideosPage />],
  ] as const)('%s pagination errors keep the loaded gallery and show inline retry', async (_kind, page) => {
    mocks.items = makeItems(_kind === 'photo' ? 'photo' : 'video');
    mocks.mediaLoaded = true;
    mocks.mediaError = new Error('Следующая страница недоступна');
    const { container, getByRole } = render(<MemoryRouter>{page()}</MemoryRouter>);

    expect(container.querySelectorAll('[data-testid="media-thumb"]')).toHaveLength(_kind === 'video' ? 61 : 60);
    expect(getByRole('alert').textContent).toContain('Следующая страница недоступна');
    fireEvent.click(getByRole('button', { name: 'Повторить' }));
    expect(mocks.retryMedia).toHaveBeenCalledOnce();
  });

  it.each([
    ['photo', () => <PhotosPage />, 'Пока нет фотографий'],
    ['video', () => <VideosPage />, 'Пока нет видео'],
  ] as const)('%s pagination errors remain retryable after all loaded items are removed', async (_kind, page, emptyMessage) => {
    mocks.mediaLoaded = true;
    mocks.mediaError = new Error('Следующая страница недоступна');
    const { getByRole, queryByText } = render(<MemoryRouter>{page()}</MemoryRouter>);

    expect(await getByRole('alert').textContent).toContain('Следующая страница недоступна');
    expect(queryByText(emptyMessage)).toBeNull();
    fireEvent.click(getByRole('button', { name: 'Повторить' }));
    expect(mocks.retryMedia).toHaveBeenCalledOnce();
  });

  it('shows the full photo count when only the first page is loaded', async () => {
    mocks.items = makeItems('photo');
    const { container } = render(<MemoryRouter><PhotosPage /></MemoryRouter>);

    await waitFor(() => expect(container.querySelector('.photos-toolbar .count')?.textContent).toBe('236'));
    expect(mocks.apiGet).toHaveBeenCalledWith('/api/cloud/media/stats?kind=photo');
  });

  it('shows the full video count and size when only the first page is loaded', async () => {
    mocks.items = makeItems('video');
    const { container } = render(<MemoryRouter><VideosPage /></MemoryRouter>);

    await waitFor(() => {
      expect(container.querySelector('.vid-toolbar .count')?.textContent).toBe('236');
      expect(statValue(container, 'Всего видео')).toBe('236');
      expect(statValue(container, 'Занято видео')).toBe('10 ГБ');
    });
    expect(mocks.apiGet).toHaveBeenCalledWith('/api/cloud/media/stats?kind=video');
  });

  it('refreshes stats after upload and successful single or bulk deletion', async () => {
    mocks.items = makeItems('video');
    const view = render(<MemoryRouter><VideosPage /></MemoryRouter>);
    const statsCalls = () => mocks.apiGet.mock.calls.filter(([url]) => url === '/api/cloud/media/stats?kind=video').length;

    await waitFor(() => expect(statsCalls()).toBe(1));

    mocks.attachVersion = 1;
    view.rerender(<MemoryRouter><VideosPage /></MemoryRouter>);
    await waitFor(() => expect(statsCalls()).toBe(2));

    act(() => (mocks.mediaRemoved as (media: MediaItem) => void)(mocks.items[0] as MediaItem));
    await waitFor(() => expect(statsCalls()).toBe(3));

    act(() => (mocks.bulkRemoved as (ids: string[]) => void)(['video-1']));
    await waitFor(() => expect(statsCalls()).toBe(4));

    mocks.failNextStats = true;
    act(() => (mocks.mediaRemoved as (media: MediaItem) => void)(mocks.items[0] as MediaItem));
    await waitFor(() => expect(statsCalls()).toBe(5));
    expect(statValue(view.container, 'Всего видео')).toBe('236');
    expect(statValue(view.container, 'Занято видео')).toBe('10 ГБ');
  });

  it('shows loaded zero statistics instead of empty-page placeholders', async () => {
    mocks.zeroStats = true;
    const { container } = render(<MemoryRouter><VideosPage /></MemoryRouter>);

    await waitFor(() => {
      expect(container.querySelector('.vid-toolbar .count')?.textContent).toBe('0');
      expect(statValue(container, 'Всего видео')).toBe('0');
      expect(statValue(container, 'Занято видео')).toBe('0 Б');
    });
  });
});

describe('video layout preference', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('рисует видео сеткой «Фото» с длительностью, если выбрана сетка', () => {
    vi.stubGlobal('localStorage', { getItem: (key: string) => (key === 'bark_video_layout' ? 'grid' : null), setItem: vi.fn() });
    mocks.items = makeItems('video').map((item) => ({ ...item, video: { duration: 75 } }));
    const { container } = render(<MemoryRouter><VideosPage /></MemoryRouter>);

    expect(container.querySelector('.vid-grid')).toBeNull();
    const tiles = container.querySelectorAll('.photo-grid .photo');
    expect(tiles).toHaveLength(60);
    expect(tiles[0].querySelector('.vbadge')?.textContent).toContain('1:15');
  });

  it('переключает раскладку кнопкой на странице и запоминает выбор', () => {
    const setItem = vi.fn();
    vi.stubGlobal('localStorage', { getItem: () => null, setItem });
    mocks.items = makeItems('video');
    const { container, getByTitle } = render(<MemoryRouter><VideosPage /></MemoryRouter>);

    fireEvent.click(getByTitle('Сеткой как в «Фото»'));
    expect(container.querySelector('.vid-grid')).toBeNull();
    expect(container.querySelectorAll('.photo-grid .photo')).toHaveLength(60);
    expect(setItem).toHaveBeenCalledWith('bark_video_layout', 'grid');
  });

  it('по умолчанию оставляет карточки', () => {
    vi.stubGlobal('localStorage', { getItem: () => null, setItem: vi.fn() });
    mocks.items = makeItems('video');
    const { container } = render(<MemoryRouter><VideosPage /></MemoryRouter>);

    expect(container.querySelector('.photo-grid')).toBeNull();
    expect(container.querySelectorAll('.vid-grid .vcard')).toHaveLength(60);
  });
});
