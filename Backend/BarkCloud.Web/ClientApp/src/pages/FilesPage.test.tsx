import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation, useNavigate } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { FilesPage } from './FilesPage';

const mocks = vi.hoisted(() => ({
  apiGet: vi.fn(),
  apiPost: vi.fn(),
  enqueue: vi.fn(),
}));

let intersectionCallback: IntersectionObserverCallback | null = null;

vi.mock('../lib/api', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../lib/api')>()),
  apiGet: mocks.apiGet,
  apiPost: mocks.apiPost,
}));
vi.mock('../hooks/useUploadManager', () => ({
  useUploadActions: () => ({ enqueue: mocks.enqueue, attachVersion: 0 }),
}));
vi.mock('../hooks/useAudioPlayer', () => ({
  useAudioPlayer: () => ({ playQueue: vi.fn() }),
}));
vi.mock('../hooks/usePageHeader', () => ({ usePageHeader: vi.fn() }));

afterEach(() => {
  vi.clearAllMocks();
  vi.unstubAllGlobals();
  intersectionCallback = null;
});

beforeEach(() => {
  vi.stubGlobal('IntersectionObserver', vi.fn().mockImplementation((callback: IntersectionObserverCallback) => {
    intersectionCallback = callback;
    return {
      observe: vi.fn(),
      disconnect: vi.fn(),
    } as unknown as IntersectionObserver;
  }));
  mocks.apiGet.mockImplementation((url: string) => {
    if (url.startsWith('/api/cloud/list')) {
      return Promise.resolve({
        dirs: [{ id: 'dir-1', name: 'Документы', updatedAt: '2026-01-01T00:00:00Z' }],
        files: [],
      });
    }
    if (url === '/api/albums') return Promise.resolve({ albums: [] });
    if (url === '/api/dynamic-folders') return Promise.resolve({ folders: [] });
    return Promise.resolve({});
  });
  mocks.apiPost.mockResolvedValue({});
});

function transfer(fileName = 'notes.txt') {
  return {
    types: ['Files'],
    files: [new File(['content'], fileName, { type: 'text/plain' })],
  } as unknown as DataTransfer;
}

function fileEntry(entryId: string, name: string) {
  return {
    entryId,
    fileId: `file-${entryId}`,
    directoryId: '',
    name,
    createdAt: '2026-01-01T00:00:00Z',
    media: null,
  };
}

function triggerDirectoryEnd() {
  intersectionCallback?.([{ isIntersecting: true } as IntersectionObserverEntry], {} as IntersectionObserver);
}

function LocationProbe() {
  const location = useLocation();
  const navigate = useNavigate();
  return <>
    <output data-testid="route-location">{JSON.stringify({ pathname: location.pathname, search: location.search, state: location.state })}</output>
    <button onClick={() => navigate(-1)}>Browser Back</button>
    <button onClick={() => navigate(1)}>Browser Forward</button>
  </>;
}

function renderFilesHistory(initialEntries: Array<string | { pathname: string; search?: string; state?: unknown }>) {
  render(
    <MemoryRouter initialEntries={initialEntries}>
      <LocationProbe />
      <Routes>
        <Route path="/files" element={<FilesPage />} />
        <Route path="/photos" element={<div>Фотографии</div>} />
      </Routes>
    </MemoryRouter>,
  );
}

function currentRoute() {
  return JSON.parse(screen.getByTestId('route-location').textContent || '{}');
}

function mockDirectoryListings(listings: Record<string, unknown>) {
  mocks.apiGet.mockImplementation((url: string) => {
    if (url.startsWith('/api/cloud/list')) {
      const dir = new URL(url, 'http://localhost').searchParams.get('dir') || '';
      return Promise.resolve(listings[dir] || { dirs: [], files: [] });
    }
    if (url === '/api/albums') return Promise.resolve({ albums: [] });
    if (url === '/api/dynamic-folders') return Promise.resolve({ folders: [] });
    return Promise.resolve({});
  });
}

describe('FilesPage folder history', () => {
  it('supports browser Back and Forward across folders and the previous page', async () => {
    mockDirectoryListings({
      '': { dirs: [{ id: 'dir-a', name: 'Папка А', updatedAt: '2026-01-01T00:00:00Z' }], files: [] },
      'dir-a': { dirs: [{ id: 'dir-b', name: 'Папка Б', updatedAt: '2026-01-01T00:00:00Z' }], files: [] },
      'dir-b': { dirs: [], files: [fileEntry('entry-b', 'Файл B')] },
    });
    renderFilesHistory(['/photos', '/files']);

    fireEvent.click(await screen.findByText('Папка А'));
    fireEvent.click(await screen.findByText('Папка Б'));
    expect(await screen.findByText('Файл B')).toBeTruthy();

    fireEvent.click(screen.getByRole('button', { name: 'Browser Back' }));
    expect(await screen.findByText('Папка Б')).toBeTruthy();
    expect(screen.queryByText('Файл B')).toBeNull();

    fireEvent.click(screen.getByRole('button', { name: 'Browser Back' }));
    expect(await screen.findByText('Папка А')).toBeTruthy();
    expect(screen.queryByText('Папка Б')).toBeNull();

    fireEvent.click(screen.getByRole('button', { name: 'Browser Back' }));
    expect(await screen.findByText('Фотографии')).toBeTruthy();

    fireEvent.click(screen.getByRole('button', { name: 'Browser Forward' }));
    expect(await screen.findByText('Папка А')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Browser Forward' }));
    expect(await screen.findByText('Папка Б')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Browser Forward' }));
    expect(await screen.findByText('Файл B')).toBeTruthy();
  });

  it('pushes breadcrumb navigation into browser history', async () => {
    mockDirectoryListings({
      '': { dirs: [{ id: 'dir-a', name: 'Папка А', updatedAt: '2026-01-01T00:00:00Z' }], files: [] },
      'dir-a': { dirs: [{ id: 'dir-b', name: 'Папка Б', updatedAt: '2026-01-01T00:00:00Z' }], files: [] },
      'dir-b': { dirs: [], files: [fileEntry('entry-b', 'Файл B')] },
    });
    renderFilesHistory(['/files']);

    fireEvent.click(await screen.findByText('Папка А'));
    fireEvent.click(await screen.findByText('Папка Б'));
    expect(await screen.findByText('Файл B')).toBeTruthy();

    fireEvent.click(screen.getByText('Папка А'));
    expect(await screen.findByText('Папка Б')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Browser Back' }));
    expect(await screen.findByText('Файл B')).toBeTruthy();
  });

  it('does not add a history entry when the root breadcrumb is already current', async () => {
    mockDirectoryListings({ '': { dirs: [], files: [] } });
    renderFilesHistory(['/photos', '/files']);

    await screen.findByText('Папка пуста');
    fireEvent.click(document.querySelector('.files-bar .breadcrumb > a')!);
    fireEvent.click(screen.getByRole('button', { name: 'Browser Back' }));

    expect(await screen.findByText('Фотографии')).toBeTruthy();
  });

  it('keeps a direct directory query as the parent entry when opening a child', async () => {
    mockDirectoryListings({
      'dir-d': { dirs: [{ id: 'dir-child', name: 'Дочерняя', updatedAt: '2026-01-01T00:00:00Z' }], files: [] },
      'dir-child': { dirs: [], files: [] },
    });
    renderFilesHistory(['/files?dir=dir-d']);

    fireEvent.click(await screen.findByText('Дочерняя'));
    expect(currentRoute()).toEqual({
      pathname: '/files',
      search: '',
      state: { stack: [{ id: 'dir-d', name: 'Папка' }, { id: 'dir-child', name: 'Дочерняя' }] },
    });
    expect(mocks.apiGet).toHaveBeenCalledWith('/api/cloud/list?dir=dir-child&limit=50&savedView=true');

    fireEvent.click(screen.getByRole('button', { name: 'Browser Back' }));
    expect(await screen.findByText('Папка')).toBeTruthy();
    expect(currentRoute()).toMatchObject({ pathname: '/files', search: '?dir=dir-d' });
    expect(mocks.apiGet).toHaveBeenCalledWith('/api/cloud/list?dir=dir-d&limit=50&savedView=true');
  });

  it('uses incoming stack and initial selection without copying selectEntryId into child navigation', async () => {
    mockDirectoryListings({
      'dir-a': {
        dirs: [{ id: 'dir-b', name: 'Папка Б', updatedAt: '2026-01-01T00:00:00Z' }],
        files: [fileEntry('entry-selected', 'Выбранный файл')],
      },
      'dir-b': { dirs: [], files: [fileEntry('entry-b', 'Файл B')] },
    });
    renderFilesHistory([{
      pathname: '/files',
      state: { stack: [{ id: 'dir-a', name: 'Папка А' }], selectEntryId: 'entry-selected' },
    }]);

    const selectedRow = (await screen.findAllByText('Выбранный файл'))[0].closest('tr')!;
    await waitFor(() => expect(selectedRow.className).toContain('selected'));
    fireEvent.click(screen.getByText('Папка Б'));
    expect(await screen.findByText('Файл B')).toBeTruthy();
    expect(currentRoute().state).toEqual({
      stack: [{ id: 'dir-a', name: 'Папка А' }, { id: 'dir-b', name: 'Папка Б' }],
    });
    expect(currentRoute().state).not.toHaveProperty('selectEntryId');
  });
});

describe('FilesPage drag-and-drop', () => {
  it('shows the current folder and uploads a drop there', async () => {
    const { container } = render(
      <MemoryRouter initialEntries={[{ pathname: '/files', state: { stack: [{ id: 'current-1', name: 'Текущая' }] } }]}>
        <FilesPage />
      </MemoryRouter>,
    );
    const root = container.querySelector('.files-shell')!;
    const dataTransfer = transfer();

    fireEvent.dragEnter(root, { dataTransfer });
    expect(await screen.findByText('Файлы будут загружены в папку «Текущая»')).toBeTruthy();
    fireEvent.drop(root, { dataTransfer });

    expect(mocks.enqueue).toHaveBeenCalledWith(expect.any(Array), { dir: 'current-1' });
  });

  it('uses a hovered folder as the target without opening it', async () => {
    render(<MemoryRouter initialEntries={['/files']}><FilesPage /></MemoryRouter>);
    const folderName = await screen.findByText('Документы');
    const row = folderName.closest('tr')!;
    const dataTransfer = transfer('report.pdf');

    fireEvent.dragEnter(row, { dataTransfer });
    await waitFor(() => expect(row.className).toContain('drop-target'));
    expect(await screen.findByText('Файлы будут загружены в папку «Документы»')).toBeTruthy();
    fireEvent.drop(row, { dataTransfer });

    expect(mocks.enqueue).toHaveBeenCalledWith(expect.any(Array), { dir: 'dir-1' });
    expect(mocks.apiGet.mock.calls.some(([url]) => url === '/api/cloud/list?dir=dir-1')).toBe(false);
  });
});

describe('FilesPage directory pagination', () => {
  it('loads the next page with the cursor and keeps already selected files', async () => {
    const first = fileEntry('entry-1', 'a.txt');
    const second = fileEntry('entry-2', 'b.txt');
    const listUrls: string[] = [];
    mocks.apiGet.mockImplementation((url: string) => {
      if (url.startsWith('/api/cloud/list')) {
        listUrls.push(url);
        return Promise.resolve(url.includes('cursorName=')
          ? { dirs: [], files: [second], nextCursorName: null, nextCursorId: '' }
          : { dirs: [], files: [first], nextCursorName: 'a.txt', nextCursorId: 'entry-1' });
      }
      if (url === '/api/albums') return Promise.resolve({ albums: [] });
      if (url === '/api/dynamic-folders') return Promise.resolve({ folders: [] });
      return Promise.resolve({});
    });

    render(<MemoryRouter initialEntries={['/files']}><FilesPage /></MemoryRouter>);

    const firstRow = (await screen.findByText('a.txt')).closest('tr')!;
    fireEvent.click(firstRow);
    await act(async () => triggerDirectoryEnd());

    expect(await screen.findByText('b.txt')).toBeTruthy();
    expect(firstRow.className).toContain('selected');
    expect(listUrls).toContain('/api/cloud/list?dir=&limit=50&cursorName=a.txt&cursorId=entry-1');
    expect(screen.queryByRole('button', { name: 'Показать ещё' })).toBeNull();
  });

  it('показывает пункт «Свойства» в контекстном меню папки', async () => {
    render(<MemoryRouter initialEntries={['/files']}><FilesPage /></MemoryRouter>);

    const folderRow = (await screen.findByText('Документы')).closest('tr')!;
    fireEvent.contextMenu(folderRow);

    expect(await screen.findByText('Свойства')).toBeTruthy();
  });

  it('resets the folder cursor after navigating into a subdirectory', async () => {
    const listUrls: string[] = [];
    mocks.apiGet.mockImplementation((url: string) => {
      if (url.startsWith('/api/cloud/list')) {
        listUrls.push(url);
        if (url.includes('dir=dir-1')) return Promise.resolve({ dirs: [], files: [fileEntry('entry-2', 'inside.txt')] });
        return Promise.resolve({
          dirs: [{ id: 'dir-1', name: 'Документы', updatedAt: '2026-01-01T00:00:00Z' }],
          files: [fileEntry('entry-1', 'root.txt')],
          nextCursorName: 'root.txt',
          nextCursorId: 'entry-1',
        });
      }
      if (url === '/api/albums') return Promise.resolve({ albums: [] });
      if (url === '/api/dynamic-folders') return Promise.resolve({ folders: [] });
      return Promise.resolve({});
    });

    render(<MemoryRouter initialEntries={['/files']}><FilesPage /></MemoryRouter>);
    fireEvent.click(await screen.findByText('Документы'));

    expect(await screen.findByText('inside.txt')).toBeTruthy();
    expect(listUrls).toContain('/api/cloud/list?dir=dir-1&limit=50&savedView=true');
    expect(screen.queryByRole('button', { name: 'Показать ещё' })).toBeNull();
  });
});

describe('FilesPage folder move', () => {
  it('перемещает папку через пункт меню «Переместить»', async () => {
    mockDirectoryListings({
      '': {
        dirs: [
          { id: 'dir-1', parentId: '', name: 'Документы', updatedAt: '2026-01-01T00:00:00Z' },
          { id: 'dir-2', parentId: '', name: 'Архив', updatedAt: '2026-01-01T00:00:00Z' },
        ],
        files: [],
      },
    });
    const go = vi.spyOn(window.history, 'go').mockImplementation(() => {
      window.dispatchEvent(new PopStateEvent('popstate', { state: window.history.state }));
    });
    render(<MemoryRouter initialEntries={['/files']}><FilesPage /></MemoryRouter>);

    fireEvent.contextMenu((await screen.findByText('Документы')).closest('tr')!);
    fireEvent.click(await screen.findByText('Переместить'));

    const dialog = await screen.findByRole('dialog');
    const archive = await within(dialog).findByText('Архив');
    expect((within(dialog).getByText('Документы').closest('button') as HTMLButtonElement).disabled).toBe(true);
    fireEvent.click(archive);
    fireEvent.click(await within(dialog).findByText('Переместить сюда'));

    await waitFor(() => expect(mocks.apiPost).toHaveBeenCalledWith('/api/cloud/dir/move', { id: 'dir-1', parentId: 'dir-2' }));
    go.mockRestore();
  });

  it('перемещает один файл через пункт меню «Переместить» без выделения', async () => {
    mockDirectoryListings({
      '': {
        dirs: [{ id: 'dir-2', parentId: '', name: 'Архив', updatedAt: '2026-01-01T00:00:00Z' }],
        files: [fileEntry('entry-1', 'отчёт.pdf')],
      },
    });
    const go = vi.spyOn(window.history, 'go').mockImplementation(() => {
      window.dispatchEvent(new PopStateEvent('popstate', { state: window.history.state }));
    });
    render(<MemoryRouter initialEntries={['/files']}><FilesPage /></MemoryRouter>);

    fireEvent.contextMenu((await screen.findByText('отчёт.pdf')).closest('tr')!);
    fireEvent.click(await screen.findByText('Переместить'));

    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText('Переместить «отчёт.pdf»')).toBeTruthy();
    expect(within(dialog).getByText('Файл уже здесь')).toBeTruthy();
    fireEvent.click(await within(dialog).findByText('Архив'));
    fireEvent.click(await within(dialog).findByText('Переместить сюда'));

    await waitFor(() => expect(mocks.apiPost).toHaveBeenCalledWith('/api/cloud/entry/move', { entryId: 'entry-1', dir: 'dir-2' }));
    expect(mocks.apiPost).toHaveBeenCalledTimes(1);
    go.mockRestore();
  });
});

describe('FilesPage bulk selection with folders', () => {
  it('выделяет папку вместе с файлом и переносит обоих', async () => {
    mockDirectoryListings({
      '': {
        dirs: [
          { id: 'dir-1', parentId: '', name: 'Документы', updatedAt: '2026-01-01T00:00:00Z' },
          { id: 'dir-2', parentId: '', name: 'Архив', updatedAt: '2026-01-01T00:00:00Z' },
        ],
        files: [fileEntry('entry-1', 'root.txt')],
      },
    });
    const go = vi.spyOn(window.history, 'go').mockImplementation(() => {
      window.dispatchEvent(new PopStateEvent('popstate', { state: window.history.state }));
    });
    render(<MemoryRouter initialEntries={['/files']}><FilesPage /></MemoryRouter>);

    fireEvent.click((await screen.findByText('Документы')).closest('tr')!.querySelector('input')!);
    fireEvent.click(screen.getByText('root.txt').closest('tr')!.querySelector('input')!);
    expect(screen.getByText('Выбрано: 2')).toBeTruthy();
    expect((screen.getByRole('button', { name: /Скачать архивом/ }) as HTMLButtonElement).disabled).toBe(true);

    fireEvent.click(screen.getByRole('button', { name: /Переместить/ }));
    const dialog = await screen.findByRole('dialog');
    expect((within(dialog).getByText('Документы').closest('button') as HTMLButtonElement).disabled).toBe(true);
    fireEvent.click(await within(dialog).findByText('Архив'));
    fireEvent.click(await within(dialog).findByText('Переместить сюда'));

    await waitFor(() => expect(mocks.apiPost).toHaveBeenCalledWith('/api/cloud/dir/move', { id: 'dir-1', parentId: 'dir-2' }));
    expect(mocks.apiPost).toHaveBeenCalledWith('/api/cloud/entry/move', { entryId: 'entry-1', dir: 'dir-2' });
    go.mockRestore();
  });
});

describe('FilesPage grid view', () => {
  const stored = new Map<string, string>();
  beforeEach(() => {
    stored.clear();
    vi.stubGlobal('localStorage', {
      getItem: (key: string) => stored.get(key) ?? null,
      setItem: (key: string, value: string) => stored.set(key, value),
    });
  });

  it('переключается на сетку, запоминает выбор и показывает иконку типа у файла без превью', async () => {
    mockDirectoryListings({
      '': {
        dirs: [{ id: 'dir-1', name: 'Документы', updatedAt: '2026-01-01T00:00:00Z' }],
        files: [{ ...fileEntry('entry-1', 'таблица.xlsx'), media: { id: 'f1', name: 'таблица.xlsx', ext: 'XLSX', kind: 'document', iconKind: 'doc', size: 1, sizeLabel: '1 Б', width: 0, height: 0, previews: [], createdAt: null, uploadedAt: null } }],
      },
    });
    const view = render(<MemoryRouter initialEntries={['/files']}><FilesPage /></MemoryRouter>);
    await screen.findByText('таблица.xlsx');
    expect(view.container.querySelector('.ftable')).not.toBeNull();

    fireEvent.click(screen.getByTitle('Сеткой'));
    expect(view.container.querySelector('.ftable')).toBeNull();
    const tile = screen.getByText('таблица.xlsx').closest('.file-tile')!;
    expect(tile.querySelector('.file-type-icon .folder-glyph svg')).not.toBeNull();
    expect(within(tile as HTMLElement).getByText('XLSX')).toBeTruthy();
    expect(stored.get('bark_files_view')).toBe('grid');

    view.unmount();
    const again = render(<MemoryRouter initialEntries={['/files']}><FilesPage /></MemoryRouter>);
    await screen.findByText('таблица.xlsx');
    expect(again.container.querySelector('.files-grid')).not.toBeNull();
  });

  it('показывает квадратное превью фото вместо иконки типа', async () => {
    stored.set('bark_files_view', 'grid');
    mockDirectoryListings({
      '': {
        dirs: [],
        files: [{ ...fileEntry('entry-2', 'кот.jpg'), media: { id: 'f2', name: 'кот.jpg', ext: 'JPG', kind: 'photo', iconKind: 'img', size: 1, sizeLabel: '1 Б', width: 400, height: 300, previews: [{ url: '/p/320', w: 320 }], createdAt: null, uploadedAt: null } }],
      },
    });
    render(<MemoryRouter initialEntries={['/files']}><FilesPage /></MemoryRouter>);
    const tile = (await screen.findByText('кот.jpg')).closest('.file-tile')!;

    expect(tile.querySelector('.tile-media > .thumb img')).not.toBeNull();
    expect(tile.querySelector('.file-type-icon')).toBeNull();
  });

  it('принимает файлы, брошенные на плитку папки', async () => {
    stored.set('bark_files_view', 'grid');
    render(<MemoryRouter initialEntries={['/files']}><FilesPage /></MemoryRouter>);
    const tile = (await screen.findByText('Документы')).closest('.file-tile')!;
    const dataTransfer = transfer('report.pdf');

    fireEvent.dragEnter(tile, { dataTransfer });
    await waitFor(() => expect(tile.className).toContain('drop-target'));
    fireEvent.drop(tile, { dataTransfer });

    expect(mocks.enqueue).toHaveBeenCalledWith(expect.any(Array), { dir: 'dir-1' });
  });
});

describe('FilesPage keyboard', () => {
  beforeEach(() => {
    mockDirectoryListings({
      '': { dirs: [{ id: 'dir-1', name: 'Документы', updatedAt: '2026-01-01T00:00:00Z' }], files: [fileEntry('entry-1', 'отчёт.pdf'), fileEntry('entry-2', 'план.txt')] },
      'dir-1': { dirs: [], files: [] },
    });
  });

  const rowOf = (text: string) => screen.getByText(text).closest('tr') as HTMLElement;

  it('строки доступны с Tab по одной и перемещаются стрелками, Enter открывает папку', async () => {
    render(<MemoryRouter initialEntries={['/files']}><FilesPage /></MemoryRouter>);
    await screen.findByText('отчёт.pdf');
    expect(rowOf('Документы').tabIndex).toBe(0);
    expect(rowOf('отчёт.pdf').tabIndex).toBe(-1);

    rowOf('Документы').focus();
    fireEvent.keyDown(rowOf('Документы'), { key: 'ArrowDown' });
    expect(document.activeElement).toBe(rowOf('отчёт.pdf'));
    expect(rowOf('отчёт.pdf').tabIndex).toBe(0);
    fireEvent.keyDown(rowOf('отчёт.pdf'), { key: 'End' });
    expect(document.activeElement).toBe(rowOf('план.txt'));
    fireEvent.keyDown(rowOf('план.txt'), { key: ' ' });
    expect((within(rowOf('план.txt')).getByRole('checkbox') as HTMLInputElement).checked).toBe(true);

    fireEvent.keyDown(rowOf('план.txt'), { key: 'Home' });
    fireEvent.keyDown(rowOf('Документы'), { key: 'Enter' });
    await waitFor(() => expect(mocks.apiGet).toHaveBeenCalledWith(expect.stringContaining('dir=dir-1')));
  });

  it('Del удаляет строку в фокусе после подтверждения, F2 переименовывает', async () => {
    render(<MemoryRouter initialEntries={['/files']}><FilesPage /></MemoryRouter>);
    await screen.findByText('отчёт.pdf');

    rowOf('отчёт.pdf').focus();
    fireEvent.keyDown(rowOf('отчёт.pdf'), { key: 'F2' });
    expect((screen.getByLabelText('Новое имя') as HTMLInputElement).value).toBe('отчёт.pdf');
    // Под открытым диалогом клавиши страницы не работают.
    fireEvent.keyDown(screen.getByLabelText('Новое имя'), { key: 'Delete' });
    fireEvent.keyDown(document.body, { key: 'Delete' });
    expect(screen.queryByText('Удалить в корзину?')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Отмена' }));

    rowOf('отчёт.pdf').focus();
    fireEvent.keyDown(rowOf('отчёт.pdf'), { key: 'Delete' });
    expect(screen.getByText('«отчёт.pdf» будет перемещён в корзину.')).toBeTruthy();
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Удалить' }));
    await waitFor(() => expect(mocks.apiPost).toHaveBeenCalledWith('/api/cloud/entry/delete', { entryId: 'entry-1' }));
  });

  it('Ctrl+A выбирает всё, Del предлагает удалить выбранное', async () => {
    render(<MemoryRouter initialEntries={['/files']}><FilesPage /></MemoryRouter>);
    await screen.findByText('отчёт.pdf');

    fireEvent.keyDown(document.body, { key: 'ф', code: 'KeyA', ctrlKey: true });
    for (const name of ['Документы', 'отчёт.pdf', 'план.txt'])
      expect((within(rowOf(name)).getByRole('checkbox') as HTMLInputElement).checked).toBe(true);

    fireEvent.keyDown(document.body, { key: 'Delete' });
    expect(screen.getByText('Выбранное (3) будет перемещено в корзину.')).toBeTruthy();
  });
});

describe('FilesPage drag-to-move', () => {
  function dragData() {
    const data = new Map<string, string>();
    return {
      get types() { return Array.from(data.keys()); },
      setData: (type: string, value: string) => data.set(type, value),
      getData: (type: string) => data.get(type) || '',
      files: [] as File[],
      effectAllowed: 'all',
      dropEffect: 'none',
    } as unknown as DataTransfer;
  }
  const rowOf = (text: string) => screen.getByText(text).closest('tr') as HTMLElement;

  beforeEach(() => {
    mockDirectoryListings({
      '': {
        dirs: [{ id: 'dir-1', name: 'Документы', updatedAt: '2026-01-01T00:00:00Z' }, { id: 'dir-2', name: 'Архив', updatedAt: '2026-01-01T00:00:00Z' }],
        files: [fileEntry('entry-1', 'отчёт.pdf'), fileEntry('entry-2', 'план.txt')],
      },
    });
  });

  it('перемещает файл, брошенный на папку, без загрузки', async () => {
    render(<MemoryRouter initialEntries={['/files']}><FilesPage /></MemoryRouter>);
    await screen.findByText('отчёт.pdf');
    const dataTransfer = dragData();

    fireEvent.dragStart(rowOf('отчёт.pdf'), { dataTransfer });
    fireEvent.dragEnter(rowOf('Документы'), { dataTransfer });
    await waitFor(() => expect(rowOf('Документы').className).toContain('drop-target'));
    fireEvent.drop(rowOf('Документы'), { dataTransfer });

    await waitFor(() => expect(mocks.apiPost).toHaveBeenCalledWith('/api/cloud/entry/move', { entryId: 'entry-1', dir: 'dir-1' }));
    expect(mocks.apiPost).toHaveBeenCalledTimes(1);
    expect(mocks.enqueue).not.toHaveBeenCalled();
  });

  it('тянет весь выбор и не бросает папку саму в себя', async () => {
    render(<MemoryRouter initialEntries={['/files']}><FilesPage /></MemoryRouter>);
    await screen.findByText('отчёт.pdf');
    fireEvent.click(within(rowOf('Архив')).getByRole('checkbox'));
    fireEvent.click(within(rowOf('план.txt')).getByRole('checkbox'));

    const self = dragData();
    fireEvent.dragStart(rowOf('Архив'), { dataTransfer: self });
    fireEvent.drop(rowOf('Архив'), { dataTransfer: self });
    expect(mocks.apiPost).not.toHaveBeenCalled();

    const dataTransfer = dragData();
    fireEvent.dragStart(rowOf('план.txt'), { dataTransfer });
    fireEvent.drop(rowOf('Документы'), { dataTransfer });
    await waitFor(() => expect(mocks.apiPost).toHaveBeenCalledTimes(2));
    expect(mocks.apiPost).toHaveBeenCalledWith('/api/cloud/dir/move', { id: 'dir-2', parentId: 'dir-1' });
    expect(mocks.apiPost).toHaveBeenCalledWith('/api/cloud/entry/move', { entryId: 'entry-2', dir: 'dir-1' });
  });

  it('показывает прогресс, пока перетащенные записи перемещаются', async () => {
    let finish: () => void = () => {};
    mocks.apiPost.mockImplementationOnce(() => new Promise((resolve) => { finish = () => resolve({}); }));
    render(<MemoryRouter initialEntries={['/files']}><FilesPage /></MemoryRouter>);
    await screen.findByText('отчёт.pdf');
    fireEvent.click(within(rowOf('отчёт.pdf')).getByRole('checkbox'));
    fireEvent.click(within(rowOf('план.txt')).getByRole('checkbox'));

    const dataTransfer = dragData();
    fireEvent.dragStart(rowOf('план.txt'), { dataTransfer });
    fireEvent.drop(rowOf('Документы'), { dataTransfer });

    const bar = await screen.findByRole('progressbar');
    expect(bar.getAttribute('aria-valuemax')).toBe('2');
    expect(screen.getByRole('dialog')).toBeTruthy();
    await act(async () => finish());
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(mocks.apiPost).toHaveBeenCalledTimes(2);
  });

  it('перемещает в корень через хлебные крошки', async () => {
    mockDirectoryListings({ 'dir-1': { dirs: [], files: [fileEntry('entry-9', 'внутри.txt')] } });
    renderFilesHistory([{ pathname: '/files', state: { stack: [{ id: 'dir-1', name: 'Документы' }] } }]);
    await screen.findByText('внутри.txt');
    const dataTransfer = dragData();
    fireEvent.dragStart(rowOf('внутри.txt'), { dataTransfer });
    fireEvent.drop(screen.getByTitle('Корень облака'), { dataTransfer });
    await waitFor(() => expect(mocks.apiPost).toHaveBeenCalledWith('/api/cloud/entry/move', { entryId: 'entry-9', dir: '' }));
  });
});

describe('FilesPage paste upload', () => {
  function paste(target: EventTarget, files: File[]) {
    const event = new Event('paste', { bubbles: true, cancelable: true });
    Object.defineProperty(event, 'clipboardData', { value: { files } });
    target.dispatchEvent(event);
    return event;
  }

  it('загружает файлы из буфера в текущую папку, но не перехватывает вставку в поле', async () => {
    render(<MemoryRouter initialEntries={[{ pathname: '/files', state: { stack: [{ id: 'dir-1', name: 'Документы' }] } }]}><FilesPage /></MemoryRouter>);
    await waitFor(() => expect(mocks.apiGet).toHaveBeenCalledWith(expect.stringContaining('dir=dir-1')));
    const shot = new File(['png'], 'image.png', { type: 'image/png' });

    const input = document.body.appendChild(document.createElement('input'));
    expect(paste(input, [shot]).defaultPrevented).toBe(false);
    input.remove();
    expect(mocks.enqueue).not.toHaveBeenCalled();

    expect(paste(document.body, [shot]).defaultPrevented).toBe(true);
    expect(mocks.enqueue).toHaveBeenCalledWith([shot], { dir: 'dir-1' });
  });
});

describe('FilesPage saved folder view', () => {
  type View = { mode: 'list' | 'grid' | null; sort: 'name' | 'uploaded' | 'taken' | 'type' | null; desc: boolean };
  const folder = { id: 'dir-1', name: 'Документы', createdAt: '2026-01-01T00:00:00Z', updatedAt: '2026-01-02T00:00:00Z' };
  let views: Record<string, View>;
  let listUrls: string[];

  /** Сервер, который помнит вид каждой папки и отдаёт вторую страницу по курсору. */
  function mockServer(more?: (url: string) => Promise<unknown>) {
    listUrls = [];
    mocks.apiGet.mockImplementation((url: string) => {
      if (url.startsWith('/api/cloud/list')) {
        listUrls.push(url);
        const params = new URLSearchParams(url.split('?')[1]);
        if (params.get('cursor')) return more!(url);
        const dir = params.get('dir') || '';
        const view = views[dir] || { mode: null, sort: null, desc: false };
        return Promise.resolve({
          dirs: dir ? [] : [folder],
          files: [{ ...fileEntry('e-' + dir, `${dir || 'root'}-${view.sort || 'name'}.txt`), takenAt: view.sort === 'taken' ? '2020-05-06T23:30:00Z' : null }],
          nextCursor: more ? 'курсор+1' : null,
          view,
        });
      }
      if (url === '/api/albums') return Promise.resolve({ albums: [] });
      if (url === '/api/dynamic-folders') return Promise.resolve({ folders: [] });
      return Promise.resolve({});
    });
    mocks.apiPost.mockImplementation((_url: string, { id, ...view }: View & { id: string }) => {
      views[id] = view;
      return Promise.resolve(view);
    });
  }

  function pickSort(label: string) {
    fireEvent.click(screen.getByRole('combobox', { name: 'Сортировка' }));
    fireEvent.click(screen.getByRole('option', { name: label }));
  }

  beforeEach(() => { views = {}; });

  it('хранит вид и сортировку отдельно для каждой папки', async () => {
    mockServer();
    const { container } = render(<MemoryRouter initialEntries={['/files']}><FilesPage /></MemoryRouter>);
    await screen.findByText('root-name.txt');

    fireEvent.click(screen.getByTitle('Сеткой'));
    await waitFor(() => expect(mocks.apiPost).toHaveBeenCalledWith('/api/cloud/dir/view', { id: '', mode: 'grid', sort: null, desc: false }));
    expect(container.querySelector('.files-grid')).not.toBeNull();
    await waitFor(() => expect((screen.getByTitle('Сеткой') as HTMLButtonElement).disabled).toBe(false));

    pickSort('По типу');
    expect(await screen.findByText('root-type.txt')).toBeTruthy();
    expect(views['']).toEqual({ mode: 'grid', sort: 'type', desc: false });

    fireEvent.click(screen.getByText('Документы'));
    expect(await screen.findByText('dir-1-name.txt')).toBeTruthy();
    expect(container.querySelector('.ftable')).not.toBeNull();
    expect(screen.getByRole('combobox', { name: 'Сортировка' }).textContent).toContain('По имени');
  });

  it('для даты создания выбирает порядок от новых к старым и показывает её в колонке', async () => {
    mockServer();
    render(<MemoryRouter initialEntries={['/files']}><FilesPage /></MemoryRouter>);
    await screen.findByText('root-name.txt');

    pickSort('По дате создания');
    expect(await screen.findByText('root-taken.txt')).toBeTruthy();
    expect(views['']).toEqual({ mode: null, sort: 'taken', desc: true });
    expect(screen.getByRole('columnheader', { name: 'Создан' })).toBeTruthy();
    expect(screen.getByText(/6 мая 2020/)).toBeTruthy();

    fireEvent.click(screen.getByTitle('По убыванию'));
    await waitFor(() => expect(views['']).toEqual({ mode: null, sort: 'taken', desc: false }));
  });

  it('листает по курсору сортировки и отбрасывает страницу прежнего порядка', async () => {
    let resolveMore!: (value: unknown) => void;
    views[''] = { mode: 'list', sort: 'uploaded', desc: true };
    mockServer(() => new Promise((resolve) => { resolveMore = resolve; }));
    render(<MemoryRouter initialEntries={['/files']}><FilesPage /></MemoryRouter>);
    await screen.findByText('root-uploaded.txt');

    await act(async () => triggerDirectoryEnd());
    expect(listUrls[listUrls.length - 1]).toBe('/api/cloud/list?dir=&limit=50&cursor=' + encodeURIComponent('курсор+1'));

    pickSort('По типу');
    await screen.findByText('root-type.txt');
    await act(async () => resolveMore({ dirs: [], files: [fileEntry('old', 'stale.txt')] }));
    expect(screen.queryByText('stale.txt')).toBeNull();
  });

  it('возвращает прежний вид, если сохранить не удалось', async () => {
    mockServer();
    mocks.apiPost.mockRejectedValue(new Error('Нет связи'));
    const { container } = render(<MemoryRouter initialEntries={['/files']}><FilesPage /></MemoryRouter>);
    await screen.findByText('root-name.txt');

    fireEvent.click(screen.getByTitle('Сеткой'));
    await waitFor(() => expect(container.querySelector('.ftable')).not.toBeNull());
    expect(container.querySelector('.files-grid')).toBeNull();
  });
});

describe('FilesPage: меню выделенного', () => {
  const albums = [{ id: 'album-1', name: 'Лето' }];
  const photo = (id: string) => ({ ...fileEntry(id, `${id}.jpg`), media: { id: `file-${id}`, name: `${id}.jpg`, kind: 'photo', previews: [] } });
  const row = (name: string) => screen.getByText(name).closest('tr')!;

  async function renderSelected() {
    mockDirectoryListings({ '': { dirs: [], files: [photo('a'), photo('b'), photo('c')] } });
    const base = mocks.apiGet.getMockImplementation()!;
    mocks.apiGet.mockImplementation((url: string) => (url === '/api/albums' ? Promise.resolve({ albums }) : base(url)));
    renderFilesHistory(['/files']);
    await screen.findByText('a.jpg');
    fireEvent.click(row('a.jpg'), { shiftKey: true });
    fireEvent.click(row('b.jpg'), { shiftKey: true });
  }
  const menuLabels = () => Array.from(document.querySelectorAll('.ctx-menu > .ctx-item, .ctx-menu > * > .ctx-item'), (item) => item.textContent?.trim());

  it('оставляет только групповые пункты и удаляет всё выделенное', async () => {
    await renderSelected();
    fireEvent.contextMenu(row('b.jpg'));
    expect(menuLabels()).toEqual(['Скачать', 'Переместить', 'Добавить в альбом', 'Удалить']);

    fireEvent.click(document.querySelector('.ctx-item.danger')!);
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText('Выбранное (2) будет перемещено в корзину.')).toBeTruthy();
  });

  it('перемещает всё выделенное', async () => {
    await renderSelected();
    fireEvent.contextMenu(row('a.jpg'));
    fireEvent.click(Array.from(document.querySelectorAll('.ctx-item')).find((item) => item.textContent?.trim() === 'Переместить')!);
    const dialog = await screen.findByRole('dialog');
    expect(dialog.textContent).toContain('2');
    expect(dialog.textContent).not.toContain('«a.jpg»');
  });

  it('у невыделенного файла показывает обычное меню', async () => {
    await renderSelected();
    fireEvent.contextMenu(row('c.jpg'));
    expect(menuLabels()).toContain('Переименовать');
    expect(menuLabels()).toContain('Свойства');
  });
});
