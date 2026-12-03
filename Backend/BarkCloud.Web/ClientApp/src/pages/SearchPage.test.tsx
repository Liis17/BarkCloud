import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation, useNavigate } from 'react-router-dom';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { SearchPage } from './SearchPage';

const first = { kind: 'file', id: 'entry-1', fileId: 'file-1', entryId: 'entry-1', title: 'Отчёт', subtitle: '', previewUrl: '', mediaKind: 'document', favorite: false, matchField: 'alias', matchValue: 'отчёт', createdAt: null, size: 1 };
const second = { ...first, id: 'entry-2', fileId: 'file-2', entryId: 'entry-2', title: 'Второй отчёт' };
const response = (body: unknown) => ({ ok: true, text: async () => JSON.stringify(body) });

const player = vi.hoisted(() => ({ playTrack: vi.fn() }));
vi.mock('../hooks/useAudioPlayer', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../hooks/useAudioPlayer')>()),
  useAudioPlayer: () => player,
}));

afterEach(() => { vi.unstubAllGlobals(); player.playTrack.mockClear(); });

/** fetch-мок: /api/search отдаёт одну секцию, остальное — `other`. Возвращает POST-запросы как [url, body]. */
function mockSearch(section: string, items: unknown[], other: unknown = {}) {
  const fetchMock = vi.fn((url: string, _init?: RequestInit) => Promise.resolve(response(url === '/api/search/filters'
    ? { tags: [] }
    : url.startsWith('/api/search?')
      ? { query: 'от', sections: [{ key: section, items, nextCursor: '', hasMore: false, unavailable: false }] }
      : other)));
  vi.stubGlobal('fetch', fetchMock);
  const posts = () => fetchMock.mock.calls
    .filter(([, init]) => init?.method === 'POST')
    .map(([url, init]) => [url, JSON.parse(String(init?.body))]);
  return { fetchMock, posts };
}

function renderSearch() {
  render(<MemoryRouter initialEntries={['/search?q=от']}><SearchPage /></MemoryRouter>);
}

/** Рендер с маршрутами: уход со страницы поиска виден как away-route, кнопка Probe меняет запрос. */
function NavigateProbe() {
  const navigate = useNavigate();
  return <button data-testid="probe-new-query" onClick={() => navigate('/search?q=но')} />;
}

function renderSearchWithRoutes() {
  render(
    <MemoryRouter initialEntries={['/search?q=от']}>
      <Routes>
        <Route path="/search" element={<><SearchPage /><NavigateProbe /></>} />
        <Route path="*" element={<div data-testid="away-route" />} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('SearchPage', () => {
  describe('переключатель разделов', () => {
    const folder = { ...first, kind: 'folder', id: 'dir-1', fileId: '', entryId: '', title: 'Поездка', mediaKind: '' };
    const sectionsBody = { query: 'от', sections: [
      { key: 'folders', items: [folder], nextCursor: '', hasMore: false, unavailable: false },
      { key: 'files', items: [first], nextCursor: 'c', hasMore: true, unavailable: false },
      { key: 'tracks', items: [], nextCursor: '', hasMore: false, unavailable: false },
    ] };

    function HistoryProbe() {
      const navigate = useNavigate();
      const location = useLocation();
      return <><span data-testid="location">{location.search}</span><button data-testid="probe-back" onClick={() => navigate(-1)} /></>;
    }

    function renderAt(url: string) {
      vi.stubGlobal('fetch', vi.fn(() => Promise.resolve(response(sectionsBody))));
      render(<MemoryRouter initialEntries={[url]}><SearchPage /><HistoryProbe /></MemoryRouter>);
    }

    it('показывает только разделы с результатами и фильтрует выдачу, сохраняя раздел в URL', async () => {
      renderAt('/search?q=от');
      const group = await screen.findByRole('group', { name: 'Раздел поиска' });
      expect(Array.from(group.querySelectorAll('button')).map((b) => b.textContent)).toEqual(['Все', 'Файлы1+', 'Папки1']);

      fireEvent.click(screen.getByRole('button', { name: /^Папки/ }));
      expect(screen.getByTestId('location').textContent).toBe('?q=%D0%BE%D1%82&section=folders');
      expect(screen.getByText('Поездка')).toBeTruthy();
      expect(screen.queryByText('Отчёт')).toBeNull();

      fireEvent.click(screen.getByTestId('probe-back'));
      expect(await screen.findByText('Отчёт')).toBeTruthy();
      expect(screen.getByText('Поездка')).toBeTruthy();
      expect(screen.getByRole('button', { name: 'Все' }).getAttribute('aria-pressed')).toBe('true');
    });

    it('открывает выборку раздела из URL', async () => {
      renderAt('/search?q=от&section=files');
      expect(await screen.findByText('Отчёт')).toBeTruthy();
      expect(screen.queryByText('Поездка')).toBeNull();
    });

    it('раздел из URL без результатов показывает все разделы', async () => {
      renderAt('/search?q=от&section=tracks');
      expect(await screen.findByText('Отчёт')).toBeTruthy();
      expect(screen.getByText('Поездка')).toBeTruthy();
    });
  });

  it('запрашивает следующую страницу только для выбранной группы', async () => {
    const fetchMock = vi.fn((url: string) => Promise.resolve(response(url.includes('section=files')
      ? { query: 'от', sections: [{ key: 'files', items: [second], nextCursor: '', hasMore: false, unavailable: false }] }
      : { query: 'от', sections: [{ key: 'files', items: [first], nextCursor: 'cursor-1', hasMore: true, unavailable: false }] })));
    vi.stubGlobal('fetch', fetchMock);
    render(<MemoryRouter initialEntries={['/search?q=от&tag=tag-a&tag=tag-b&rating=3']}><SearchPage /></MemoryRouter>);

    expect(await screen.findByText('Отчёт')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Показать ещё' }));
    expect(await screen.findByText('Второй отчёт')).toBeTruthy();
    const loadMoreUrl = fetchMock.mock.calls.find(([url]) => url.startsWith('/api/search?') && url.includes('cursor='))?.[0];
    expect(loadMoreUrl).toContain('section=files');
    expect(loadMoreUrl).toContain('cursor=cursor-1');
    const loadMoreParams = new URLSearchParams(loadMoreUrl!.split('?')[1]);
    expect(loadMoreParams.getAll('tag')).toEqual(['tag-a', 'tag-b']);
    expect(loadMoreParams.get('rating')).toBe('3');
  });

  it('ищет без текста по нескольким тегам AND рейтингу и записывает условия в URL', async () => {
    const filterTags = [
      { id: 'tag-a', name: 'Личное', color: '#123456', fileCount: 8 },
      { id: 'tag-b', name: 'Работа', color: '#654321', fileCount: 3 },
    ];
    const fetchMock = vi.fn((url: string) => Promise.resolve(response(url === '/api/search/filters'
      ? { tags: filterTags }
      : { query: '', sections: [{ key: 'files', items: [first], nextCursor: '', hasMore: false, unavailable: false }] })));
    vi.stubGlobal('fetch', fetchMock);
    function Location() {
      const location = useLocation();
      return <span data-testid="location">{location.search}</span>;
    }
    render(<MemoryRouter initialEntries={['/search']}><SearchPage /><Location /></MemoryRouter>);

    expect(await screen.findByRole('button', { name: /Личное\s*8/ })).toBeTruthy();
    expect(screen.getByText('Введите запрос или выберите тег/рейтинг')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: /Личное\s*8/ }));
    fireEvent.click(screen.getByRole('button', { name: /Работа\s*3/ }));
    fireEvent.click(screen.getByRole('button', { name: 'Рейтинг 4 из 5' }));

    expect(await screen.findByText('Отчёт')).toBeTruthy();
    const searchCalls = fetchMock.mock.calls.filter(([url]) => url.startsWith('/api/search?'));
    const lastUrl = new URL(searchCalls[searchCalls.length - 1]![0], 'http://localhost');
    expect(lastUrl.searchParams.getAll('tag')).toEqual(['tag-a', 'tag-b']);
    expect(lastUrl.searchParams.get('rating')).toBe('4');
    const location = new URLSearchParams(screen.getByTestId('location').textContent || '');
    expect(location.getAll('tag')).toEqual(['tag-a', 'tag-b']);
    expect(location.get('rating')).toBe('4');
    expect(location.get('q')).toBeNull();
  });

  it('повторяет загрузку фильтров после ошибки, не включая поиск без выбора', async () => {
    let attempts = 0;
    const fetchMock = vi.fn((url: string) => {
      if (url === '/api/search/filters' && attempts++ === 0) return Promise.reject(new Error('Нет соединения'));
      return Promise.resolve(response(url === '/api/search/filters'
        ? { tags: [{ id: 'tag-a', name: 'Личное', color: '#123456', fileCount: 1 }] }
        : { query: '', sections: [] }));
    });
    vi.stubGlobal('fetch', fetchMock);
    render(<MemoryRouter initialEntries={['/search']}><SearchPage /></MemoryRouter>);

    expect(await screen.findByRole('alert')).toHaveProperty('textContent', expect.stringContaining('Нет соединения'));
    expect(fetchMock.mock.calls.filter(([url]) => url.startsWith('/api/search?'))).toHaveLength(0);
    fireEvent.click(screen.getByRole('button', { name: 'Повторить' }));
    expect(await screen.findByRole('button', { name: /Личное\s*1/ })).toBeTruthy();
  });

  it('отменяет старый текстовый ответ при включении фильтра', async () => {
    const old = {} as { resolve: (r: unknown) => void };
    let oldSignal: AbortSignal | undefined;
    const fetchMock = vi.fn((url: string, init?: RequestInit) => {
      if (url === '/api/search/filters') return Promise.resolve(response({ tags: [{ id: 'tag-a', name: 'Личное', color: '#123456', fileCount: 1 }] }));
      if (!url.includes('tag=')) return new Promise((resolve) => { old.resolve = resolve; oldSignal = init?.signal || undefined; });
      return Promise.resolve(response({ query: 'от', sections: [{ key: 'files', items: [second], nextCursor: '', hasMore: false, unavailable: false }] }));
    });
    vi.stubGlobal('fetch', fetchMock);
    render(<MemoryRouter initialEntries={['/search?q=от']}><SearchPage /></MemoryRouter>);

    const tag = await screen.findByRole('button', { name: /Личное\s*1/ });
    fireEvent.click(tag);
    expect(await screen.findByText('Второй отчёт')).toBeTruthy();
    expect(oldSignal?.aborted).toBe(true);
    await act(async () => {
      old.resolve(response({ query: 'от', sections: [{ key: 'files', items: [first], nextCursor: '', hasMore: false, unavailable: false }] }));
    });
    expect(screen.queryByText('Отчёт')).toBeNull();
    expect(screen.getByText('Второй отчёт')).toBeTruthy();
  });

  it('после сохранения свойств обновляет совпадения и счётчики выбранных фильтров', async () => {
    let saved = false;
    let searches = 0;
    const fetchMock = vi.fn((url: string, init?: RequestInit) => {
      if (url === '/api/search/filters') return Promise.resolve(response({ tags: [
        { id: 'tag-a', name: 'Работа', color: '#123456', fileCount: saved ? 0 : 1 },
      ] }));
      if (url.startsWith('/api/search?')) {
        searches++;
        return Promise.resolve(response({ query: '', sections: [{ key: 'files', items: saved ? [] : [first], nextCursor: '', hasMore: false, unavailable: false }] }));
      }
      if (url.startsWith('/api/files/info')) return Promise.resolve(response({
        id: 'file-1', name: 'document.txt', kind: 'document', rating: 4, searchMetadataAvailable: true,
      }));
      if (url.startsWith('/api/files/activity')) return Promise.resolve(response({ items: [] }));
      if (url === '/api/settings/tags') return Promise.resolve(response({ items: [{ id: 'tag-a', name: 'Работа', color: '#123456' }] }));
      if (url === '/api/files/file-1/search-metadata' && init?.method === 'PUT') {
        saved = true;
        expect(JSON.parse(String(init.body)).rating).toBe(0);
        return Promise.resolve(response({ alias: '', tags: [], rating: 0 }));
      }
      return Promise.resolve(response({}));
    });
    vi.stubGlobal('fetch', fetchMock);
    render(<MemoryRouter initialEntries={['/search?tag=tag-a&rating=4']}><SearchPage /></MemoryRouter>);

    fireEvent.contextMenu(await screen.findByText('Отчёт'));
    fireEvent.click(screen.getByText('Свойства'));
    await screen.findByRole('radio', { name: 'Оценить на 4 из 5' });
    fireEvent.click(screen.getByRole('button', { name: 'Сбросить рейтинг' }));
    fireEvent.click(screen.getByRole('button', { name: 'Сохранить' }));

    expect(await screen.findByText('Ничего не найдено')).toBeTruthy();
    await waitFor(() => expect(searches).toBeGreaterThan(1));
    expect(screen.getByRole('button', { name: /Работа\s*0/ })).toBeTruthy();
    const searchCalls = fetchMock.mock.calls.filter(([url]) => url.startsWith('/api/search?'));
    const lastSearch = searchCalls[searchCalls.length - 1]![0];
    const params = new URLSearchParams(lastSearch.split('?')[1]);
    expect(params.get('tag')).toBe('tag-a');
    expect(params.get('rating')).toBe('4');
  });

  it.each([
    ['ответ', (more: { resolve: (r: unknown) => void }) => more.resolve(response({ query: 'от', sections: [{ key: 'files', items: [second], nextCursor: '', hasMore: false, unavailable: false }] }))],
    ['ошибка', (more: { reject: (e: Error) => void }) => more.reject(new Error('Старая ошибка'))],
  ])('запоздавшая дозагрузка прежнего запроса не меняет новую выдачу (%s)', async (_name, finish) => {
    const more = {} as { resolve: (r: unknown) => void; reject: (e: Error) => void };
    const fetchMock = vi.fn((url: string, _init?: RequestInit) => url.includes('cursor=')
      ? new Promise((resolve, reject) => Object.assign(more, { resolve, reject }))
      : Promise.resolve(response({ query: '', sections: [{ key: 'files', items: [url.includes('q=%D0%BD%D0%BE') ? { ...first, id: 'entry-3', title: 'Новый' } : first], nextCursor: 'cursor-1', hasMore: true, unavailable: false }] })));
    vi.stubGlobal('fetch', fetchMock);
    renderSearchWithRoutes();

    fireEvent.click(await screen.findByRole('button', { name: 'Показать ещё' }));
    fireEvent.click(screen.getByTestId('probe-new-query'));
    expect(await screen.findByText('Новый')).toBeTruthy();
    expect(fetchMock.mock.calls.find(([url]) => url.includes('cursor='))?.[1]?.signal?.aborted).toBe(true);

    await act(async () => { finish(more as never); });

    expect(screen.queryByText('Второй отчёт')).toBeNull();
    expect(screen.queryByText('Старая ошибка')).toBeNull();
    expect(screen.getByRole('button', { name: 'Показать ещё' }).hasAttribute('disabled')).toBe(false);
  });

  describe('контекстное меню', () => {
    it('файл: меню как в «Файлах», удаление идёт по записи, а не по файлу', async () => {
      const { posts } = mockSearch('files', [first]);
      renderSearch();

      fireEvent.contextMenu(await screen.findByText('Отчёт'));
      expect(screen.getByText('Скачать')).toBeTruthy();
      expect(screen.getByText('Копировать ссылку')).toBeTruthy();
      expect(screen.getByText('Переименовать')).toBeTruthy();

      fireEvent.click(screen.getByText('Удалить'));
      fireEvent.click(screen.getByRole('button', { name: 'Удалить' }));

      expect(await screen.findByText('Ничего не найдено')).toBeTruthy();
      expect(posts()).toEqual([['/api/cloud/entry/delete', { entryId: 'entry-1' }]]);
    });

    it('файл: «Скачать» открывает временную ссылку на оригинал', async () => {
      const hrefs: string[] = [];
      const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (this: HTMLAnchorElement) {
        hrefs.push(this.href);
      });
      const { fetchMock } = mockSearch('files', [first], { urls: { 'file-1': 'https://files.test/d/1' } });
      renderSearch();

      fireEvent.contextMenu(await screen.findByText('Отчёт'));
      fireEvent.click(screen.getByText('Скачать'));

      await waitFor(() => expect(hrefs).toEqual(['https://files.test/d/1']));
      expect(fetchMock.mock.calls.map(([url]) => url)).toContain('/api/files/download?ids=file-1');
      click.mockRestore();
    });

    it('файл: переименование обновляет название в выдаче', async () => {
      const { posts } = mockSearch('files', [first]);
      renderSearch();

      fireEvent.contextMenu(await screen.findByText('Отчёт'));
      fireEvent.click(screen.getByText('Переименовать'));
      fireEvent.change(screen.getByDisplayValue('Отчёт'), { target: { value: 'Итоги' } });
      fireEvent.click(screen.getByRole('button', { name: 'Сохранить' }));

      expect(await screen.findByText('Итоги')).toBeTruthy();
      expect(posts()).toEqual([['/api/cloud/entry/rename', { entryId: 'entry-1', name: 'Итоги' }]]);
    });

    it('корзина: «Восстановить» вызывает restore и убирает хит', async () => {
      const trash = { ...first, kind: 'trash', id: 'entry-9', fileId: 'file-9', entryId: 'entry-9', title: 'Старый файл' };
      const { posts } = mockSearch('trash', [trash]);
      renderSearch();

      fireEvent.contextMenu(await screen.findByText('Старый файл'));
      fireEvent.click(screen.getByText('Восстановить'));

      expect(await screen.findByText('Ничего не найдено')).toBeTruthy();
      expect(posts()).toEqual([['/api/cloud/trash/restore', { entryId: 'entry-9' }]]);
    });

    it('торрент: «Возобновить» вызывает resume, после чего в меню «Пауза»', async () => {
      const torrent = { ...first, kind: 'torrent', id: 't1', fileId: '', entryId: '', title: 'Дистрибутив', status: 'paused', progress: 0.4 };
      const { posts } = mockSearch('torrents', [torrent]);
      renderSearch();

      fireEvent.contextMenu(await screen.findByText('Дистрибутив'));
      fireEvent.click(screen.getByText('Возобновить'));
      await waitFor(() => expect(posts()).toEqual([['/api/torrents/t1/resume', {}]]));

      fireEvent.contextMenu(screen.getByText('Дистрибутив'));
      expect(await screen.findByText('Пауза')).toBeTruthy();
    });

    it('папка: меню с действиями над папкой', async () => {
      const folder = { ...first, kind: 'folder', id: 'dir-1', fileId: '', entryId: '', title: 'Проекты' };
      mockSearch('folders', [folder]);
      renderSearch();

      fireEvent.contextMenu(await screen.findByText('Проекты'));
      for (const label of ['Открыть', 'Скачать папку', 'Сделать папку публичной', 'Поделиться с пользователем', 'Переименовать', 'Удалить']) {
        expect(screen.getByText(label)).toBeTruthy();
      }
    });

    it('умная папка: только «Открыть»', async () => {
      const smart = { ...first, kind: 'dynamicFolder', id: 'smart-1', fileId: '', entryId: '', title: 'Недавние' };
      mockSearch('folders', [smart]);
      renderSearch();

      fireEvent.contextMenu(await screen.findByText('Недавние'));
      expect(screen.getByText('Открыть')).toBeTruthy();
      expect(document.querySelectorAll('.ctx-item')).toHaveLength(1);
    });
  });

  describe('открытие медиа поверх поиска', () => {
    const photo = { kind: 'photo', id: 'entry-p1', fileId: 'file-1', entryId: 'entry-p1', title: 'Закат', subtitle: '', previewUrl: 'https://files.test/p/512', jpegViewUrl: 'https://files.test/p/jpeg', mediaKind: 'photo', favorite: false, matchField: 'name', matchValue: 'закат', createdAt: null, size: 1 };

    const lightbox = () => document.querySelector('.lightbox');
    const searchCalls = (fetchMock: ReturnType<typeof mockSearch>['fetchMock']) =>
      fetchMock.mock.calls.filter(([url]) => url.startsWith('/api/search?')).length;

    it('фото: открывается в Lightbox без смены маршрута, закрытие сохраняет результаты', async () => {
      const { fetchMock } = mockSearch('photos', [photo]);
      renderSearchWithRoutes();

      fireEvent.click(await screen.findByRole('button', { name: /Закат/ }));

      await waitFor(() => expect(document.querySelector('.lb-stage img')?.getAttribute('alt')).toBe('Закат'));
      expect(lightbox()).toBeTruthy();
      expect(screen.queryByTestId('away-route')).toBeNull();

      fireEvent.keyDown(window, { key: 'Escape' });

      expect(lightbox()).toBeNull();
      expect(screen.getByText('Закат')).toBeTruthy();
      expect(searchCalls(fetchMock)).toBe(1);
    });

    it('фото: стрелки листают секцию без дублей одного файла', async () => {
      const dup = { ...photo, id: 'entry-p2', entryId: 'entry-p2', title: 'Закат копия' };
      const next = { ...photo, id: 'entry-p3', fileId: 'file-2', entryId: 'entry-p3', title: 'Рассвет' };
      mockSearch('photos', [photo, dup, next]);
      renderSearchWithRoutes();

      fireEvent.click(await screen.findByRole('button', { name: 'Закат' }));
      fireEvent.click(document.querySelector('.lb-nav.right')!);

      // Дубль file-1 пропущен: после «Заката» сразу «Рассвет».
      await waitFor(() => expect(document.querySelector('.lb-stage img')?.getAttribute('alt')).toBe('Рассвет'));
    });

    it('видео: открывается в Lightbox без перехода на вкладку видео', async () => {
      const video = { ...photo, kind: 'video', id: 'entry-v1', fileId: 'file-v', entryId: 'entry-v1', title: 'Клип', mediaKind: 'video' };
      mockSearch('videos', [video], { urls: { 'file-v': 'https://files.test/d/v' } });
      renderSearchWithRoutes();

      fireEvent.click(await screen.findByRole('button', { name: /Клип/ }));

      await waitFor(() => expect(document.querySelector('video')).toBeTruthy());
      expect(lightbox()).toBeTruthy();
      expect(screen.queryByTestId('away-route')).toBeNull();
    });

    it('трек: запускается в мини-плеере без перехода', async () => {
      const track = { ...photo, kind: 'track', id: 'entry-t1', fileId: 'file-t', entryId: 'entry-t1', title: 'Песня', subtitle: 'Исполнитель · Альбом', previewUrl: '', mediaKind: 'audio' };
      mockSearch('tracks', [track]);
      renderSearchWithRoutes();

      fireEvent.click(await screen.findByRole('button', { name: /Песня/ }));

      expect(player.playTrack).toHaveBeenCalledTimes(1);
      expect(player.playTrack).toHaveBeenCalledWith(expect.objectContaining({
        title: 'Песня', artist: 'Исполнитель', album: 'Альбом',
      }));
      expect(player.playTrack.mock.calls[0][0].file.id).toBe('file-t');
      expect(lightbox()).toBeNull();
      expect(screen.queryByTestId('away-route')).toBeNull();
    });

    it('фото: «Открыть» в контекстном меню работает как обычный клик', async () => {
      mockSearch('photos', [photo]);
      renderSearchWithRoutes();

      fireEvent.contextMenu(await screen.findByText('Закат'));
      fireEvent.click(screen.getByText('Открыть'));

      await waitFor(() => expect(lightbox()).toBeTruthy());
      expect(screen.queryByTestId('away-route')).toBeNull();
    });

    it('фото-SVG: остаётся в текстовом вьювере, а не в Lightbox', async () => {
      const svg = { ...photo, title: 'icon.svg' };
      mockSearch('photos', [svg]);
      renderSearchWithRoutes();

      fireEvent.click(await screen.findByRole('button', { name: /icon\.svg/ }));

      await waitFor(() => expect(document.querySelector('.modal-backdrop')).toBeTruthy());
      expect(lightbox()).toBeNull();
      expect(screen.queryByTestId('away-route')).toBeNull();
    });

    it('смена запроса закрывает открытый Lightbox', async () => {
      mockSearch('photos', [photo]);
      renderSearchWithRoutes();

      fireEvent.click(await screen.findByRole('button', { name: /Закат/ }));
      expect(lightbox()).toBeTruthy();

      fireEvent.click(screen.getByTestId('probe-new-query'));

      expect(lightbox()).toBeNull();
      await waitFor(() => expect(screen.getByText('Закат')).toBeTruthy());
    });
  });
});
