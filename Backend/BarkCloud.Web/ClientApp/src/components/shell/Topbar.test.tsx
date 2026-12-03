import { act, fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { Topbar } from './Topbar';
import { UploadManagerProvider } from '../../hooks/useUploadManager';

const hit = (id: string, previewUrl = '') => ({
  kind: 'photo', id, fileId: id, entryId: '', title: `Фото ${id}`, subtitle: '', previewUrl, mediaKind: 'photo',
  favorite: false, matchField: 'name', matchValue: id, createdAt: null, size: 0,
});
const jsonResponse = (body: unknown) => ({ ok: true, text: async () => JSON.stringify(body) });
vi.mock('../text/TextSource', () => ({ default: ({ text }: { text: string }) => <pre aria-label="Содержимое файла">{text}</pre> }));
vi.mock('../../lib/uploadQueueStore', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../../lib/uploadQueueStore')>()),
  loadUploadTasks: vi.fn().mockResolvedValue([]),
  saveUploadTask: vi.fn().mockResolvedValue(undefined),
  deleteUploadTask: vi.fn().mockResolvedValue(undefined),
}));

function Location() {
  const location = useLocation();
  return <output data-testid="location">{location.pathname}{location.search}</output>;
}

function renderTopbar(entry = "/photos") {
  return render(<UploadManagerProvider><MemoryRouter initialEntries={[entry]}><Topbar title="Фото" /><Location /></MemoryRouter></UploadManagerProvider>);
}

afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe('Topbar global search', () => {
  it('сохраняет теги и рейтинг при вводе текста в поиске', () => {
    renderTopbar('/search?tag=first&tag=second&rating=3&section=files');
    const input = screen.getByRole('combobox');
    fireEvent.change(input, { target: { value: 'отчёт' } });
    fireEvent.keyDown(input, { key: 'Enter' });
    const url = new URL(screen.getByTestId('location').textContent!, 'https://example.test');
    expect(url.searchParams.getAll('tag')).toEqual(['first', 'second']);
    expect(url.searchParams.get('rating')).toBe('3');
    expect(url.searchParams.get('q')).toBe('отчёт');
    expect(url.searchParams.has('section')).toBe(false);
  });

  it('не дублирует логотип из боковой панели', () => {
    const { container } = renderTopbar();
    expect(container.querySelector('.tb-logo')).toBeNull();
  });

  it('открывает текстовый результат прямо в модалке', async () => {
    vi.useFakeTimers();
    const textHit = { ...hit('text-1'), kind: 'file', title: 'notes.txt' };
    const fetchMock = vi.fn((url: string) => Promise.resolve(url.includes('/text?')
      ? { ok: true, arrayBuffer: async () => new TextEncoder().encode('text').buffer }
      : jsonResponse({ query: 'notes', sections: [{ key: 'files', items: [textHit], unavailable: false }] })));
    vi.stubGlobal('fetch', fetchMock);
    renderTopbar();
    const input = screen.getByRole('combobox');
    fireEvent.focus(input);
    fireEvent.change(input, { target: { value: 'notes' } });
    await act(async () => { await vi.advanceTimersByTimeAsync(250); });
    vi.useRealTimers();
    fireEvent.click(screen.getByRole('option', { name: 'notes.txt' }));
    expect(await screen.findByLabelText('Содержимое файла')).toHaveProperty('textContent', 'text');
    expect(screen.getByRole('dialog', { name: 'notes.txt' })).toBeTruthy();
    expect(screen.getByTestId('location').textContent).toBe('/photos');
    expect(fetchMock.mock.calls.map(([url]) => url)).toContain('/api/files/text?id=text-1');
  });
  it('ждёт 250 мс и отменяет устаревшую подсказку', async () => {
    vi.useFakeTimers();
    const pending = new Promise<never>(() => {});
    const fetchMock = vi.fn((_input: RequestInfo | URL, _init?: RequestInit) => pending);
    vi.stubGlobal('fetch', fetchMock);
    renderTopbar();

    const input = screen.getByRole('combobox');
    fireEvent.focus(input);
    fireEvent.change(input, { target: { value: 'на' } });
    await act(async () => { await vi.advanceTimersByTimeAsync(250); });
    const firstSignal = (fetchMock.mock.calls[0][1] as RequestInit).signal!;

    fireEvent.change(input, { target: { value: 'наст' } });
    expect(firstSignal.aborted).toBe(true);
    await act(async () => { await vi.advanceTimersByTimeAsync(250); });
    expect(fetchMock).toHaveBeenCalledTimes(2);
  });

  it('оставляет максимум три элемента в группе и открывает выбранный результат клавиатурой', async () => {
    vi.useFakeTimers();
    vi.stubGlobal('fetch', vi.fn(() => Promise.resolve(jsonResponse({
      query: 'на',
      sections: [{ key: 'photos', items: [hit('1'), hit('2'), hit('3'), hit('4')], nextCursor: '', hasMore: true, unavailable: false }],
    }))));
    renderTopbar();

    const input = screen.getByRole('combobox');
    fireEvent.focus(input);
    fireEvent.change(input, { target: { value: 'на' } });
    await act(async () => { await vi.advanceTimersByTimeAsync(250); await Promise.resolve(); });

    expect(screen.getAllByRole('option')).toHaveLength(4); // 3 результата + «Все результаты»
    fireEvent.keyDown(input, { key: 'ArrowDown' });
    fireEvent.keyDown(input, { key: 'Enter' });
    expect(screen.getByTestId('location').textContent).toBe('/photos?open=1');
  });

  it('показывает превью найденного медиа в подсказке', async () => {
    const previewUrl = 'https://cdn.example/photo-preview.jpg';
    vi.useFakeTimers();
    vi.stubGlobal('fetch', vi.fn(() => Promise.resolve(jsonResponse({
      query: 'на',
      sections: [{ key: 'photos', items: [hit('1', previewUrl)], nextCursor: '', hasMore: false, unavailable: false }],
    }))));
    renderTopbar();

    const input = screen.getByRole('combobox');
    fireEvent.focus(input);
    fireEvent.change(input, { target: { value: 'на' } });
    await act(async () => { await vi.advanceTimersByTimeAsync(250); await Promise.resolve(); });

    const image = screen.getByRole('option', { name: 'Фото 1' }).querySelector('img');
    expect(image).not.toBeNull();
    expect(image?.getAttribute('src')).toBe(previewUrl);
  });
});

describe('Topbar search hotkey', () => {
  it('shows the slash shortcut and no placeholder notification control', () => {
    const { container } = renderTopbar();

    expect(container.querySelector('.kbd')?.textContent).toBe('/');
    expect(container.querySelector('button[title="Уведомления"]')).toBeNull();
    expect(container.querySelector('.dot-badge')).toBeNull();
  });

  it('«/» переводит фокус в поиск, но не перехватывается в полях ввода', () => {
    renderTopbar();
    const input = screen.getByRole('combobox');
    const other = document.body.appendChild(document.createElement('input'));
    other.focus();
    fireEvent.keyDown(other, { key: '/', code: 'Slash' });
    expect(document.activeElement).toBe(other);

    other.blur();
    fireEvent.keyDown(document.body, { key: '.', code: 'Slash' });
    expect(document.activeElement).toBe(input);
    other.remove();
  });

  it('не перехватывает Slash под модальным слоем и не добавляет Ctrl+K', () => {
    renderTopbar();
    const input = screen.getByRole('combobox');
    const previousFocus = document.body.appendChild(document.createElement('button'));
    previousFocus.focus();
    const modal = document.body.appendChild(document.createElement('div'));
    modal.setAttribute('aria-modal', 'true');

    fireEvent.keyDown(document.body, { key: '/', code: 'Slash' });
    expect(document.activeElement).toBe(previousFocus);
    modal.remove();

    fireEvent.keyDown(document.body, { key: 'k', code: 'KeyK', ctrlKey: true });
    expect(document.activeElement).toBe(previousFocus);
    fireEvent.keyDown(document.body, { key: 'k', code: 'KeyK', metaKey: true });
    expect(document.activeElement).toBe(previousFocus);
    expect(document.activeElement).not.toBe(input);
    previousFocus.remove();
  });
});
