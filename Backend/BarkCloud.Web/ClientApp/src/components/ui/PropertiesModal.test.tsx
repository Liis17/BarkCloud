import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { apiGet, apiPost, apiPut } from '../../lib/api';
import { PropertiesModal } from './PropertiesModal';

vi.mock('../../lib/api', () => ({ apiGet: vi.fn(), apiPost: vi.fn(), apiPut: vi.fn() }));
const info = { id: 'file-1', name: 'document.txt', kind: 'document', searchAlias: 'отпуск', tags: ['личное'] };
beforeEach(() => {
  vi.mocked(apiGet).mockImplementation(async (path) => {
    if (path === '/api/settings/tags') return { items: [
      { id: '1', name: 'личное', color: '#123456' },
      { id: '2', name: 'архив', color: '#654321' },
      { id: '3', name: 'работа', color: '#ABCDEF' },
    ] };
    return path.startsWith('/api/files/info') ? info : { items: [] };
  });
});
afterEach(() => vi.resetAllMocks());

describe('PropertiesModal', () => {
  it('держит скелетоны на месте поздних блоков, пока данные грузятся', async () => {
    let resolveInfo: (value: unknown) => void = () => {};
    vi.mocked(apiGet).mockImplementation((path) => {
      if (path.startsWith('/api/files/info')) return new Promise((resolve) => { resolveInfo = resolve; });
      if (path === '/api/settings/tags') return Promise.resolve({ items: [] });
      return Promise.resolve({ items: [] });
    });
    render(<PropertiesModal fileId="file-1" />);
    expect(screen.getByRole('status', { name: 'Загрузка свойств' })).toBeTruthy();
    expect(screen.queryByLabelText('Имя для поиска')).toBeNull();

    resolveInfo(info);
    expect(await screen.findByLabelText('Имя для поиска')).toBeTruthy();
    expect(screen.queryByRole('status', { name: 'Загрузка свойств' })).toBeNull();
    expect(document.querySelector('.skel')).toBeNull();
    // Теги запрашивает эффект после отрисовки: без ожидания он срабатывал уже после сброса моков.
    await waitFor(() => expect(apiGet).toHaveBeenCalledWith('/api/settings/tags'));
  });

  it('показывает имя один раз, однострочное поле и цветные бейджи', async () => {
    render(<PropertiesModal fileId="file-1" />);
    expect(await screen.findByDisplayValue('отпуск')).toBeTruthy();
    expect(screen.getAllByText('document.txt')).toHaveLength(1);
    await waitFor(() => expect(screen.getByText('личное').closest('.tag-chip')?.getAttribute('style')).toContain('#123456'));
    expect(screen.getByLabelText('Имя для поиска').tagName).toBe('INPUT');
  });

  it('показывает поиск первым, исключает выбранные теги и сохраняет выбор', async () => {
    vi.mocked(apiPut).mockResolvedValueOnce({ alias: 'документ', tags: ['личное', 'архив'] });
    render(<PropertiesModal fileId="file-1" />);
    fireEvent.click(await screen.findByRole('button', { name: 'Добавить тег' }));
    const search = screen.getByRole('searchbox', { name: 'Поиск тегов' });
    expect(search.closest('.tag-picker-menu')?.querySelector('input, button')).toBe(search);
    const options = screen.getByLabelText('Доступные теги');
    expect(within(options).queryByRole('button', { name: 'личное' })).toBeNull();
    fireEvent.change(search, { target: { value: 'АРХ' } });
    expect(within(options).queryByRole('button', { name: 'работа' })).toBeNull();
    fireEvent.click(await within(options).findByRole('button', { name: 'архив' }));
    expect(screen.queryByRole('searchbox')).toBeNull();
    fireEvent.change(screen.getByLabelText('Имя для поиска'), { target: { value: 'документ' } });
    fireEvent.click(screen.getByRole('button', { name: 'Сохранить' }));
    expect(await screen.findByText('Сохранено')).toBeTruthy();
    expect(apiPut).toHaveBeenCalledWith('/api/files/file-1/search-metadata', { alias: 'документ', tags: ['личное', 'архив'], rating: 0 });
  });

  it('снимает тег, очищает алиас и сохраняет введённые данные при ошибке', async () => {
    vi.mocked(apiPut).mockRejectedValueOnce(new Error('Нет соединения'));
    render(<PropertiesModal fileId="file-1" />);
    fireEvent.click(await screen.findByRole('button', { name: 'Снять тег личное' }));
    fireEvent.change(screen.getByLabelText('Имя для поиска'), { target: { value: '' } });
    fireEvent.click(screen.getByRole('button', { name: 'Сохранить' }));
    expect(await screen.findByText('Нет соединения')).toBeTruthy();
    expect(apiPut).toHaveBeenCalledWith('/api/files/file-1/search-metadata', { alias: '', tags: [], rating: 0 });
  });

  it('Escape закрывает только выбор тегов и возвращает фокус на плюс', async () => {
    const onClose = vi.fn();
    render(<PropertiesModal fileId="file-1" onClose={onClose} />);
    const plus = await screen.findByRole('button', { name: 'Добавить тег' });
    fireEvent.click(plus);
    fireEvent.keyDown(screen.getByRole('searchbox'), { key: 'Escape' });
    expect(screen.queryByRole('searchbox')).toBeNull();
    expect(document.activeElement).toBe(plus);
    expect(onClose).not.toHaveBeenCalled();
  });

  it('создаёт тег в верхней модалке, сохраняет его выбор вместе с рейтингом и сбрасывает оценку', async () => {
    vi.mocked(apiGet).mockImplementation(async (path) => {
      if (path === '/api/settings/tags') return { items: [] };
      return { ...info, rating: 4, tags: [], searchMetadataAvailable: true };
    });
    vi.mocked(apiPost).mockResolvedValueOnce({ id: 'new-tag', name: 'Архив', color: '#123456' });
    vi.mocked(apiPut).mockResolvedValueOnce({ alias: 'отчёт', tags: ['Архив'], rating: 0 });
    render(<PropertiesModal fileId="file-1" />);

    expect((await screen.findByRole('radio', { name: 'Оценить на 4 из 5' })).getAttribute('aria-checked')).toBe('true');
    fireEvent.click(screen.getByRole('button', { name: 'Сбросить рейтинг' }));
    fireEvent.click(screen.getByRole('button', { name: 'Добавить тег' }));
    fireEvent.click(screen.getByRole('button', { name: 'Создать тег' }));
    expect(screen.getAllByRole('dialog')).toHaveLength(2);
    const tagDialog = screen.getByRole('dialog', { name: 'Создать тег' });
    fireEvent.change(within(tagDialog).getByLabelText('Название тега'), { target: { value: 'Архив' } });
    fireEvent.click(within(tagDialog).getByRole('button', { name: 'Сохранить' }));

    expect(await screen.findByRole('button', { name: 'Снять тег Архив' })).toBeTruthy();
    expect(screen.queryByRole('dialog', { name: 'Создать тег' })).toBeNull();
    fireEvent.change(screen.getByLabelText('Имя для поиска'), { target: { value: 'отчёт' } });
    fireEvent.click(screen.getByRole('button', { name: 'Сохранить' }));
    await screen.findByText('Сохранено');
    expect(apiPost).toHaveBeenCalledWith('/api/settings/tags/save', { id: '', name: 'Архив', color: '#6750A4' });
    expect(apiPut).toHaveBeenCalledWith('/api/files/file-1/search-metadata', { alias: 'отчёт', tags: ['Архив'], rating: 0 });
  });

  it('ограничивает Tab верхней модалкой и по Escape возвращает фокус, оставляя свойства открытыми', async () => {
    render(<PropertiesModal fileId="file-1" />);
    fireEvent.click(await screen.findByRole('button', { name: 'Добавить тег' }));
    const create = screen.getByRole('button', { name: 'Создать тег' });
    create.focus();
    fireEvent.click(create);
    const tagDialog = screen.getByRole('dialog', { name: 'Создать тег' });
    fireEvent.pointerDown(within(tagDialog).getByLabelText('Название тега'));
    const close = within(tagDialog).getByRole('button', { name: 'Закрыть' });
    const save = within(tagDialog).getByRole('button', { name: 'Сохранить' });
    fireEvent.change(within(tagDialog).getByLabelText('Название тега'), { target: { value: 'Черновик' } });
    save.focus();
    fireEvent.keyDown(window, { key: 'Tab' });
    expect(document.activeElement).toBe(close);
    fireEvent.keyDown(window, { key: 'Escape' });
    expect(screen.queryByRole('dialog', { name: 'Создать тег' })).toBeNull();
    expect(screen.getByRole('dialog', { name: 'Свойства' })).toBeTruthy();
    expect(document.activeElement).toBe(create);
  });

  it('при ошибке загрузки не даёт сохранить fallback и позволяет повторить чтение', async () => {
    let infoCalls = 0;
    vi.mocked(apiGet).mockImplementation(async (path) => {
      if (path === '/api/settings/tags') return { items: [] };
      if (path.startsWith('/api/files/info')) return { ...info, searchMetadataAvailable: false };
      if (path.endsWith('/search-metadata') && infoCalls++ === 0) throw new Error('Files недоступен');
      return { alias: 'сохранённый', tags: ['личное'], rating: 3 };
    });
    vi.mocked(apiPut).mockResolvedValue({ alias: 'сохранённый', tags: ['личное'], rating: 0 });
    render(<PropertiesModal fileId="file-1" />);
    expect(await screen.findByRole('alert')).toHaveProperty('textContent', expect.stringContaining('Не удалось загрузить поисковые свойства'));
    fireEvent.click(screen.getByRole('button', { name: 'Повторить' }));
    expect(await screen.findByRole('alert')).toHaveProperty('textContent', expect.stringContaining('Files недоступен'));
    expect((screen.getByRole('button', { name: 'Сохранить' }) as HTMLButtonElement).disabled).toBe(true);
    fireEvent.click(screen.getByRole('button', { name: 'Повторить' }));
    expect(await screen.findByDisplayValue('сохранённый')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Сбросить рейтинг' }));
    fireEvent.click(screen.getByRole('button', { name: 'Сохранить' }));
    await screen.findByText('Сохранено');
    expect(apiPut).toHaveBeenCalledWith('/api/files/file-1/search-metadata', { alias: 'сохранённый', tags: ['личное'], rating: 0 });
  });

  it('показывает в истории, откуда и куда переместили файл, и текущую папку', async () => {
    const event = (id: string, kind: string, summary: string, details: unknown) =>
      ({ id, kind, summary, detailsJson: JSON.stringify(details), createdAt: '2027-01-01T10:00:00Z' });
    vi.mocked(apiGet).mockImplementation(async (path) => {
      if (path === '/api/settings/tags') return { items: [] };
      if (path.startsWith('/api/files/info')) return info;
      return { items: [
        event('1', 'moved', 'Перемещён в другую папку', { oldDirectoryPath: null, newDirectoryPath: '/Поездки/Сочи' }),
        event('2', 'moved', 'Перемещён в другую папку', { oldDirectoryPath: '/Фото', newDirectoryPath: null }),
        event('3', 'attached', 'Добавлен в папку как «a.jpg»', { directoryPath: '/' }),
        // Сервер без путей: остаётся прежний текст события.
        event('4', 'moved', 'Перемещён в другую папку', { oldDirectoryId: 'a', newDirectoryId: 'b' }),
      ] };
    });
    render(<PropertiesModal fileId="file-1" />);

    const rows = (await screen.findAllByRole('listitem')).map((item) =>
      [item.querySelector('b')?.textContent, ...Array.from(item.querySelectorAll('dt, dd'), (cell) => cell.textContent)]);
    expect(rows).toEqual([
      ['Перемещён', 'Откуда', 'Удалённая папка', 'Куда', 'Поездки / Сочи'],
      ['Перемещён', 'Откуда', 'Фото', 'Куда', 'Удалённая папка'],
      ['Добавлен в папку', 'Куда', 'Файлы'],
      ['Перемещён в другую папку'],
    ]);
    expect(screen.getByText('Папка').nextElementSibling?.textContent).toBe('Поездки / Сочи');
    await screen.findByLabelText('Имя для поиска');
  });
});
