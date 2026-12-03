import React from 'react';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { TagEditorModal } from './TagEditorModal';

const initial = { id: '', name: '', color: '#6750A4' };

describe('TagEditorModal', () => {
  it('сохраняет черновик при ошибке и позволяет повторить сохранение', async () => {
    const onSave = vi.fn()
      .mockRejectedValueOnce(new Error('Тег уже существует'))
      .mockResolvedValueOnce({ id: 'tag-1', name: 'Архив', color: '#006A6B' });
    const onClose = vi.fn();
    render(<TagEditorModal initial={initial} onClose={onClose} onSave={onSave} />);
    const dialog = screen.getByRole('dialog', { name: 'Создать тег' });
    const name = within(dialog).getByRole('textbox', { name: 'Название тега' });
    fireEvent.change(name, { target: { value: '  Архив  ' } });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Выбрать цвет #006A6B' }));

    fireEvent.click(within(dialog).getByRole('button', { name: 'Сохранить' }));
    expect((await within(dialog).findByRole('alert')).textContent).toContain('Тег уже существует');
    expect((name as HTMLInputElement).value).toBe('  Архив  ');
    expect(onClose).not.toHaveBeenCalled();

    fireEvent.click(within(dialog).getByRole('button', { name: 'Сохранить' }));
    await waitFor(() => expect(onClose).toHaveBeenCalledOnce());
    expect(onSave).toHaveBeenNthCalledWith(2, { id: '', name: 'Архив', color: '#006A6B' });
  });

  it('держит Tab внутри и закрывается по Escape или кнопке отмены', () => {
    function Harness() {
      const [open, setOpen] = React.useState(false);
      return <>
        <button type="button" onClick={() => setOpen(true)}>Открыть</button>
        {open && <TagEditorModal initial={initial} onClose={() => setOpen(false)} onSave={async () => {}} />}
      </>;
    }

    render(<Harness />);
    const trigger = screen.getByRole('button', { name: 'Открыть' });
    trigger.focus();
    fireEvent.click(trigger);
    const dialog = screen.getByRole('dialog', { name: 'Создать тег' });
    const close = within(dialog).getByRole('button', { name: 'Закрыть' });
    fireEvent.change(within(dialog).getByRole('textbox', { name: 'Название тега' }), { target: { value: 'Архив' } });
    within(dialog).getByRole('button', { name: 'Сохранить' }).focus();
    fireEvent.keyDown(window, { key: 'Tab' });
    expect(document.activeElement).toBe(close);

    fireEvent.keyDown(window, { key: 'Escape' });
    expect(screen.queryByRole('dialog', { name: 'Создать тег' })).toBeNull();

    fireEvent.click(trigger);
    fireEvent.click(screen.getByRole('button', { name: 'Отмена' }));
    expect(screen.queryByRole('dialog', { name: 'Создать тег' })).toBeNull();
  });
});
