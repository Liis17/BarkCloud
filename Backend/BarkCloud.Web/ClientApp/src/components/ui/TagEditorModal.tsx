import React from 'react';
import { createPortal } from 'react-dom';
import { tagStyle, type UserTag } from '../../lib/tags';
import { Modal } from './Modal';
import { TagColorPicker, isValidTagColor } from './TagColorPicker';
import { TextField } from './TextField';

interface TagEditorModalProps {
  initial: UserTag;
  onClose: () => void;
  onSave: (tag: UserTag) => Promise<UserTag | void>;
}

/** Общий редактор личного тега для настроек и свойств файла. */
export function TagEditorModal({ initial, onClose, onSave }: TagEditorModalProps) {
  const [draft, setDraft] = React.useState<UserTag>(initial);
  const [busy, setBusy] = React.useState(false);
  const [colorValid, setColorValid] = React.useState(true);
  const [error, setError] = React.useState('');
  const formId = `tag-editor-form-${React.useId()}`;

  async function save(event: React.FormEvent) {
    event.preventDefault();
    if (busy || !colorValid || !isValidTagColor(draft.color) || !draft.name.trim()) return;
    setBusy(true);
    setError('');
    try {
      await onSave({ ...draft, name: draft.name.trim() });
      onClose();
    } catch (e) {
      setError((e as Error).message || 'Не удалось сохранить тег');
    } finally {
      setBusy(false);
    }
  }

  return createPortal(
    <Modal title={draft.id ? 'Изменить тег' : 'Создать тег'} className="tag-editor-modal"
      onClose={busy ? undefined : onClose} actions={<>
        <button className="btn text" type="button" disabled={busy} onClick={onClose}>Отмена</button>
        <button className="btn primary" type="submit" form={formId}
          disabled={busy || !colorValid || !isValidTagColor(draft.color) || !draft.name.trim()}>
          {busy ? 'Сохраняем…' : 'Сохранить'}
        </button>
      </>}>
      <form id={formId} className="tag-editor" onSubmit={save}>
        <TextField label="Название тега" autoFocus required maxLength={50} value={draft.name} disabled={busy}
          onChange={(event) => setDraft((current) => ({ ...current, name: event.target.value }))} />
        <TagColorPicker value={draft.color} disabled={busy}
          onChange={(color) => setDraft((current) => ({ ...current, color }))} onValidityChange={setColorValid} />
        <div className="tag-preview"><span className="tag-chip" style={tagStyle(draft.color)}>
          <span className="tag-dot" /><span>{draft.name.trim() || 'Название тега'}</span>
        </span></div>
        {error && <div className="prop-err" role="alert">{error}</div>}
      </form>
    </Modal>,
    document.body,
  );
}
