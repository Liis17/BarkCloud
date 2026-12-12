import { render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { apiGet } from '../../lib/api';
import { DynamicFolderDetail } from './DynamicFolderDetail';
import type { DynamicFolder } from '../../lib/types';

vi.mock('../../lib/api', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../../lib/api')>()),
  apiGet: vi.fn(),
}));
afterEach(() => vi.resetAllMocks());

const card = (id: string, kind: string, extra: object) => ({
  id, name: id + '.bin', ext: 'bin', kind, iconKind: 'doc', size: 1, sizeLabel: '1 Б', previews: [], width: 0, height: 0,
  createdAt: null, uploadedAt: null, entriesCount: 1, entryNames: [id], entryIds: ['e-' + id], duplicateGroupKey: 'hash', ...extra,
});

describe('DynamicFolderDetail: дубликаты', () => {
  it('показывает папку каждой копии и счётчик остальных записей', async () => {
    vi.mocked(apiGet).mockResolvedValue({
      items: [
        card('a', 'document', { entryPaths: ['/Музыка/Игры', '/'], entryIds: ['e-a', 'e-a2'], entriesCount: 2 }),
        card('b', 'document', { entryPaths: ['/'] }),
      ],
    });
    const folder = { id: 'sys-duplicate-files', name: 'Дубликаты файлов', viewMode: 1, isSystem: true } as DynamicFolder;
    render(<MemoryRouter><DynamicFolderDetail folder={folder} onBack={() => {}} onChanged={() => {}} toast={() => {}} /></MemoryRouter>);

    const nested = await screen.findByText('Музыка / Игры');
    expect(nested.closest('.df-entry-path')?.textContent).toContain('+1');
    expect(screen.getByText('Файлы')).toBeTruthy();
  });

  it('показывает длительность видео на плитке', async () => {
    vi.mocked(apiGet).mockResolvedValue({ items: [card('v', 'video', { video: { duration: 125 }, duplicateGroupKey: undefined })] });
    const folder = { id: 'smart', name: 'Видео', viewMode: 0 } as DynamicFolder;
    render(<MemoryRouter><DynamicFolderDetail folder={folder} onBack={() => {}} onChanged={() => {}} toast={() => {}} /></MemoryRouter>);

    expect(await screen.findByText(/2:05/)).toBeTruthy();
  });
});
