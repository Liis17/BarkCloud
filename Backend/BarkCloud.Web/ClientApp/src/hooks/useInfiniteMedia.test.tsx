import React from 'react';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { SortChoice } from '../lib/sort';
import type { MediaItem, Page } from '../lib/types';
import { clearInfiniteMediaCache, useInfiniteMedia } from './useInfiniteMedia';

const mocks = vi.hoisted(() => ({ apiGet: vi.fn() }));
vi.mock('../lib/api', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../lib/api')>()),
  apiGet: mocks.apiGet,
}));

const observers: MockIntersectionObserver[] = [];
class MockIntersectionObserver {
  callback: IntersectionObserverCallback;
  active = false;
  disconnect = vi.fn(() => { this.active = false; });

  constructor(callback: IntersectionObserverCallback) {
    this.callback = callback;
    observers.push(this);
  }

  observe = vi.fn(() => { this.active = true; });
  unobserve() {}
  trigger(isIntersecting = true) {
    if (!this.active) return;
    this.callback([{ isIntersecting } as IntersectionObserverEntry], this as unknown as IntersectionObserver);
  }
}

function item(id: string, kind: 'photo' | 'video' = 'photo'): MediaItem {
  return { id, kind } as MediaItem;
}

function page(items: MediaItem[], nextCursorAt?: string, nextCursorId?: string): Page<MediaItem> {
  return { items, nextCursorAt, nextCursorId } as Page<MediaItem>;
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (error: unknown) => void;
  const promise = new Promise<T>((res, rej) => { resolve = res; reject = rej; });
  return { promise, resolve, reject };
}

function Harness({ kind = 'photo', sort }: { kind?: 'photo' | 'video'; sort?: SortChoice }) {
  const media = useInfiniteMedia(kind, sort);
  const refreshHead = (media as typeof media & { refreshHead?: () => Promise<void> }).refreshHead;
  return (
    <>
      <output data-testid="ids">{media.items.map((entry) => entry.id).join(',')}</output>
      <output data-testid="done">{String(media.done)}</output>
      <output data-testid="loaded">{String(media.hasLoadedPage)}</output>
      {media.error && <div role="alert">{media.error.message}</div>}
      <div ref={media.sentinelRef} data-testid="sentinel" />
      <button onClick={media.retry}>Повторить</button>
      <button onClick={media.reload}>Перезагрузить</button>
      <button onClick={() => { void refreshHead?.(); }}>Обновить начало</button>
    </>
  );
}

beforeEach(() => {
  observers.length = 0;
  mocks.apiGet.mockReset();
  clearInfiniteMediaCache();
  vi.stubGlobal('IntersectionObserver', MockIntersectionObserver);
});

afterEach(() => vi.unstubAllGlobals());

describe('useInfiniteMedia', () => {
  it('keeps a first-page error retryable and does not let the observer retry it', async () => {
    mocks.apiGet
      .mockRejectedValueOnce(new Error('Первая страница недоступна'))
      .mockResolvedValueOnce(page([item('photo-1')]));
    render(<Harness />);

    expect((await screen.findByRole('alert')).textContent).toContain('Первая страница недоступна');
    expect(screen.getByTestId('loaded').textContent).toBe('false');
    act(() => observers[observers.length - 1].trigger());
    expect(mocks.apiGet).toHaveBeenCalledTimes(1);

    fireEvent.click(screen.getByRole('button', { name: 'Повторить' }));
    await waitFor(() => expect(screen.getByTestId('ids').textContent).toContain('photo-1'));
    expect(screen.getByTestId('loaded').textContent).toBe('true');
    expect(mocks.apiGet).toHaveBeenCalledTimes(2);
    expect(mocks.apiGet.mock.calls[0][0]).toBe(mocks.apiGet.mock.calls[1][0]);
  });

  it('retains loaded items after a pagination error and retries the same cursor without duplicates', async () => {
    mocks.apiGet
      .mockResolvedValueOnce(page([item('photo-1')], 'cursor-time', 'photo-1'))
      .mockRejectedValueOnce(new Error('Следующая страница недоступна'))
      .mockResolvedValueOnce(page([item('photo-1'), item('photo-2')]));
    render(<Harness />);
    await waitFor(() => expect(screen.getByTestId('ids').textContent).toContain('photo-1'));

    act(() => observers[observers.length - 1].trigger());
    expect((await screen.findByRole('alert')).textContent).toContain('Следующая страница недоступна');
    expect(screen.getByTestId('ids').textContent).toContain('photo-1');
    const failedRequest = mocks.apiGet.mock.calls[1][0] as string;
    expect(failedRequest).toContain('cursorAt=cursor-time');
    expect(failedRequest).toContain('cursorId=photo-1');

    act(() => observers[observers.length - 1].trigger());
    expect(mocks.apiGet).toHaveBeenCalledTimes(2);
    fireEvent.click(screen.getByRole('button', { name: 'Повторить' }));
    await waitFor(() => expect(screen.getByTestId('ids').textContent).toContain('photo-1,photo-2'));
    expect(mocks.apiGet.mock.calls[2][0]).toBe(failedRequest);
    expect(screen.getByTestId('done').textContent).toBe('true');
  });

  it('treats a successful empty page as the end of the list', async () => {
    mocks.apiGet.mockResolvedValueOnce(page([]));
    render(<Harness />);
    await waitFor(() => expect(screen.getByTestId('done').textContent).toBe('true'));
    expect(screen.queryByRole('alert')).toBeNull();
    act(() => observers[observers.length - 1].trigger());
    expect(mocks.apiGet).toHaveBeenCalledOnce();
  });

  it('does not start concurrent pagination requests for repeated observer notifications', async () => {
    const nextPage = deferred<Page<MediaItem>>();
    mocks.apiGet.mockResolvedValueOnce(page([item('photo-1')], 'next-time', 'photo-1')).mockImplementationOnce(() => nextPage.promise);
    render(<Harness />);
    await waitFor(() => expect(screen.getByTestId('ids').textContent).toContain('photo-1'));

    act(() => {
      observers[observers.length - 1].trigger();
      observers[observers.length - 1].trigger();
    });
    expect(mocks.apiGet).toHaveBeenCalledTimes(2);
    await act(async () => nextPage.resolve(page([item('photo-2')])));
    await waitFor(() => expect(screen.getByTestId('ids').textContent).toContain('photo-2'));
  });

  it('restores more than one page with its cursor and end state, isolated by media kind', async () => {
    const firstPage = Array.from({ length: 60 }, (_, index) => item(`photo-${index}`));
    mocks.apiGet.mockImplementation((url: string) => {
      if (url.includes('kind=video')) return Promise.resolve(page([item('video-1', 'video')]));
      if (url.includes('cursorAt=')) return Promise.resolve(page([item('photo-tail')]));
      return Promise.resolve(page(firstPage, 'photo-cursor', 'photo-59'));
    });
    const photoView = render(<Harness />);
    await waitFor(() => expect(screen.getByTestId('ids').textContent?.split(',')).toHaveLength(60));
    act(() => observers[observers.length - 1].trigger());
    await waitFor(() => expect(screen.getByTestId('ids').textContent?.split(',')).toHaveLength(61));
    expect(screen.getByTestId('done').textContent).toBe('true');
    photoView.unmount();

    render(<Harness />);
    expect(screen.getByTestId('ids').textContent?.split(',')).toHaveLength(61);
    expect(screen.getByTestId('done').textContent).toBe('true');
    expect(mocks.apiGet.mock.calls.filter(([url]) => String(url).includes('kind=photo'))).toHaveLength(2);

    render(<Harness kind="video" />);
    await waitFor(() => expect(screen.getAllByTestId('ids')[screen.getAllByTestId('ids').length - 1].textContent).toContain('video-1'));
    expect(mocks.apiGet.mock.calls.some(([url]) => String(url).includes('kind=video'))).toBe(true);
  });

  it('reconnects the cached gallery sentinel after StrictMode effect replay', async () => {
    mocks.apiGet
      .mockResolvedValueOnce(page([item('cached-photo')], 'cached-cursor', 'cached-photo'))
      .mockResolvedValueOnce(page([item('next-photo')]));
    const firstView = render(<Harness />);
    await waitFor(() => expect(screen.getByTestId('ids').textContent).toBe('cached-photo'));
    firstView.unmount();
    const callCount = mocks.apiGet.mock.calls.length;

    render(<React.StrictMode><Harness /></React.StrictMode>);
    const activeObserver = [...observers].reverse().find((observer) => observer.active);
    expect(activeObserver).toBeTruthy();
    act(() => activeObserver!.trigger());

    await waitFor(() => expect(mocks.apiGet).toHaveBeenCalledTimes(callCount + 1));
    expect(mocks.apiGet.mock.calls[callCount][0]).toContain('cursorAt=cached-cursor');
    await waitFor(() => expect(screen.getByTestId('ids').textContent).toBe('cached-photo,next-photo'));
  });

  it('ignores an old kind response after switching galleries', async () => {
    const oldPage = deferred<Page<MediaItem>>();
    const videoPage = deferred<Page<MediaItem>>();
    mocks.apiGet.mockImplementationOnce(() => oldPage.promise).mockImplementationOnce(() => videoPage.promise);
    function Switcher() {
      const [kind, setKind] = React.useState<'photo' | 'video'>('photo');
      return <><Harness kind={kind} /><button onClick={() => setKind('video')}>Видео</button></>;
    }
    render(<Switcher />);
    await waitFor(() => expect(mocks.apiGet).toHaveBeenCalledTimes(1));
    const oldSignal = mocks.apiGet.mock.calls[0][1].signal as AbortSignal;

    fireEvent.click(screen.getByRole('button', { name: 'Видео' }));
    await waitFor(() => expect(mocks.apiGet).toHaveBeenCalledTimes(2));
    expect(oldSignal.aborted).toBe(true);
    await act(async () => {
      oldPage.resolve(page([item('stale-photo')]));
      videoPage.resolve(page([item('current-video', 'video')]));
    });
    await waitFor(() => expect(screen.getByTestId('ids').textContent).toContain('current-video'));
    expect(screen.getByTestId('ids').textContent).not.toContain('stale-photo');
  });

  it('aborts StrictMode effect replay and accepts only its active response', async () => {
    const stalePage = deferred<Page<MediaItem>>();
    mocks.apiGet.mockImplementationOnce(() => stalePage.promise).mockResolvedValueOnce(page([item('current-video', 'video')]));
    render(<React.StrictMode><Harness kind="video" /></React.StrictMode>);

    await waitFor(() => expect(mocks.apiGet).toHaveBeenCalledTimes(2));
    expect((mocks.apiGet.mock.calls[0][1].signal as AbortSignal).aborted).toBe(true);
    await waitFor(() => expect(screen.getByTestId('ids').textContent).toContain('current-video'));
    await act(async () => stalePage.resolve(page([item('stale-photo')])));
    expect(screen.getByTestId('ids').textContent).toContain('current-video');
  });

  it('keeps a fresh head item when it resolves before the delayed first page and continues from that page cursor', async () => {
    const firstPage = deferred<Page<MediaItem>>();
    const head = deferred<Page<MediaItem>>();
    mocks.apiGet
      .mockImplementationOnce(() => firstPage.promise)
      .mockImplementationOnce(() => head.promise)
      .mockResolvedValueOnce(page([item('tail-item')]));
    render(<Harness />);
    await waitFor(() => expect(mocks.apiGet).toHaveBeenCalledTimes(1));
    fireEvent.click(screen.getByRole('button', { name: 'Обновить начало' }));
    await waitFor(() => expect(mocks.apiGet).toHaveBeenCalledTimes(2));

    await act(async () => head.resolve(page([item('uploaded-item')])));
    expect(screen.getByTestId('ids').textContent).toContain('uploaded-item');
    await act(async () => firstPage.resolve(page([item('loaded-1'), item('loaded-2')], 'tail-cursor', 'loaded-2')));
    await waitFor(() => expect(screen.getByTestId('ids').textContent).toContain('uploaded-item,loaded-1,loaded-2'));

    act(() => observers[observers.length - 1].trigger());
    await waitFor(() => expect(mocks.apiGet).toHaveBeenCalledTimes(3));
    expect(mocks.apiGet.mock.calls[2][0]).toContain('cursorAt=tail-cursor');
    await waitFor(() => expect(screen.getByTestId('ids').textContent).toContain('tail-item'));
  });

  it('does not treat a head refresh as a loaded first page when the first request fails', async () => {
    const firstPage = deferred<Page<MediaItem>>();
    const head = deferred<Page<MediaItem>>();
    mocks.apiGet
      .mockImplementationOnce(() => firstPage.promise)
      .mockImplementationOnce(() => head.promise)
      .mockResolvedValueOnce(page([item('loaded-page-item')]));
    render(<Harness />);

    await waitFor(() => expect(mocks.apiGet).toHaveBeenCalledTimes(1));
    fireEvent.click(screen.getByRole('button', { name: 'Обновить начало' }));
    await waitFor(() => expect(mocks.apiGet).toHaveBeenCalledTimes(2));
    await act(async () => head.resolve(page([item('uploaded-head-item')])));
    expect(screen.getByTestId('ids').textContent).toContain('uploaded-head-item');
    expect(screen.getByTestId('loaded').textContent).toBe('false');

    await act(async () => firstPage.reject(new Error('Первая страница недоступна')));
    expect((await screen.findByRole('alert')).textContent).toContain('Первая страница недоступна');
    expect(screen.getByTestId('loaded').textContent).toBe('false');
    fireEvent.click(screen.getByRole('button', { name: 'Повторить' }));
    await waitFor(() => expect(screen.getByTestId('loaded').textContent).toBe('true'));
    expect(screen.getByTestId('ids').textContent).toBe('uploaded-head-item,loaded-page-item');
  });

  it('aborts the previous page request on explicit reload and ignores its late response', async () => {
    const stalePage = deferred<Page<MediaItem>>();
    mocks.apiGet.mockImplementationOnce(() => stalePage.promise).mockResolvedValueOnce(page([item('fresh-photo')]));
    render(<Harness />);
    await waitFor(() => expect(mocks.apiGet).toHaveBeenCalledTimes(1));
    const oldSignal = mocks.apiGet.mock.calls[0][1].signal as AbortSignal;
    fireEvent.click(screen.getByRole('button', { name: 'Перезагрузить' }));
    await waitFor(() => expect(mocks.apiGet).toHaveBeenCalledTimes(2));
    expect(oldSignal.aborted).toBe(true);
    await waitFor(() => expect(screen.getByTestId('ids').textContent).toContain('fresh-photo'));
    await act(async () => stalePage.resolve(page([item('stale-photo')])));
    expect(screen.getByTestId('ids').textContent).toContain('fresh-photo');
  });

  it('aborts an explicit reload on unmount and does not restore its late page or cursor', async () => {
    const reloadedPage = deferred<Page<MediaItem>>();
    mocks.apiGet
      .mockResolvedValueOnce(page([item('before-reload')]))
      .mockImplementationOnce(() => reloadedPage.promise)
      .mockResolvedValueOnce(page([item('fresh-after-remount')], 'fresh-cursor', 'fresh-after-remount'))
      .mockResolvedValueOnce(page([item('fresh-tail')]));
    const view = render(<Harness />);
    await waitFor(() => expect(screen.getByTestId('ids').textContent).toContain('before-reload'));

    fireEvent.click(screen.getByRole('button', { name: 'Перезагрузить' }));
    await waitFor(() => expect(mocks.apiGet).toHaveBeenCalledTimes(2));
    const reloadSignal = mocks.apiGet.mock.calls[1][1].signal as AbortSignal;
    view.unmount();
    await act(async () => reloadedPage.resolve(page([item('stale-after-unmount')], 'stale-cursor', 'stale-after-unmount')));

    render(<Harness />);
    await waitFor(() => expect(mocks.apiGet).toHaveBeenCalledTimes(3));
    expect(reloadSignal.aborted).toBe(true);
    await waitFor(() => expect(screen.getByTestId('ids').textContent).toContain('fresh-after-remount'));
    expect(screen.getByTestId('ids').textContent).not.toContain('stale-after-unmount');

    act(() => observers[observers.length - 1].trigger());
    await waitFor(() => expect(mocks.apiGet).toHaveBeenCalledTimes(4));
    expect(mocks.apiGet.mock.calls[3][0]).toContain('cursorAt=fresh-cursor');
    expect(mocks.apiGet.mock.calls[3][0]).not.toContain('stale-cursor');
  });

  it('aborts a first-page request when the gallery unmounts', async () => {
    const pending = deferred<Page<MediaItem>>();
    mocks.apiGet.mockImplementationOnce(() => pending.promise);
    const view = render(<Harness />);
    await waitFor(() => expect(mocks.apiGet).toHaveBeenCalledTimes(1));
    const signal = mocks.apiGet.mock.calls[0][1].signal as AbortSignal;

    view.unmount();
    expect(signal.aborted).toBe(true);
    await act(async () => pending.resolve(page([item('stale-after-unmount')])));
  });
});

describe('useInfiniteMedia sorting', () => {
  const sorted = (items: MediaItem[], nextCursor?: string) => ({ ...page(items), nextCursor }) as Page<MediaItem>;

  it('листает по курсору сортировки и не показывает кеш другого порядка', async () => {
    mocks.apiGet
      .mockResolvedValueOnce(page([item('new')]))
      .mockResolvedValueOnce(sorted([item('old-1')], 'c+1'))
      .mockResolvedValueOnce(sorted([item('old-2')]));
    const view = render(<Harness />);
    await waitFor(() => expect(screen.getByTestId('ids').textContent).toBe('new'));

    view.rerender(<Harness sort="taken-asc" />);
    expect(screen.getByTestId('ids').textContent).toBe('');
    await waitFor(() => expect(screen.getByTestId('ids').textContent).toBe('old-1'));
    act(() => observers[observers.length - 1].trigger());
    await waitFor(() => expect(screen.getByTestId('ids').textContent).toBe('old-1,old-2'));

    expect(mocks.apiGet.mock.calls.map(([url]) => url)).toEqual([
      '/api/cloud/media?kind=photo&limit=60',
      '/api/cloud/media?kind=photo&sort=taken&desc=false&limit=60',
      '/api/cloud/media?kind=photo&sort=taken&desc=false&limit=60&cursor=c%2B1',
    ]);
  });

  it('после загрузки ставит новый файл на его место в отсортированном списке', async () => {
    mocks.apiGet
      .mockResolvedValueOnce(sorted([item('a'), item('c')]))
      .mockResolvedValueOnce(sorted([item('a'), item('b'), item('c')]));
    render(<Harness sort="taken-desc" />);
    await waitFor(() => expect(screen.getByTestId('ids').textContent).toBe('a,c'));

    fireEvent.click(screen.getByRole('button', { name: 'Обновить начало' }));
    await waitFor(() => expect(screen.getByTestId('ids').textContent).toBe('a,b,c'), { timeout: 3000 });
    expect(screen.getByTestId('done').textContent).toBe('true');
  });

  it('обновляет список один раз после серии загрузок и продолжает с нового курсора', async () => {
    const stalePage = deferred<Page<MediaItem>>();
    mocks.apiGet
      .mockResolvedValueOnce(sorted([item('a'), item('c')], 'old'))
      .mockReturnValueOnce(stalePage.promise)
      .mockResolvedValueOnce(sorted([item('a')], 'p2'))
      .mockResolvedValueOnce(sorted([item('b'), item('c')], 'new'))
      .mockResolvedValueOnce(sorted([item('d')]));
    render(<Harness sort="taken-desc" />);
    await waitFor(() => expect(screen.getByTestId('ids').textContent).toBe('a,c'));

    act(() => observers[observers.length - 1].trigger());
    for (let i = 0; i < 3; i++) fireEvent.click(screen.getByRole('button', { name: 'Обновить начало' }));
    await waitFor(() => expect(screen.getByTestId('ids').textContent).toBe('a,b,c,d'), { timeout: 3000 });
    await act(async () => stalePage.resolve(sorted([item('stale')])));

    expect(screen.getByTestId('ids').textContent).toBe('a,b,c,d');
    expect(mocks.apiGet.mock.calls.map(([url]) => new URLSearchParams(url.split('?')[1]).get('cursor')))
      .toEqual([null, 'old', null, 'p2', 'new']);
  });
});
