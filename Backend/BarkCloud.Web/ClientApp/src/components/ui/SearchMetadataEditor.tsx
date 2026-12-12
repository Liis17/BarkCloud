import React from 'react';
import { apiGet, apiPost, apiPut } from '../../lib/api';
import { tagKey, tagStyle, type UserTag } from '../../lib/tags';
import { Icon } from '../Icon';
import { TagEditorModal } from './TagEditorModal';
import { SearchField, TextField } from './TextField';

interface SearchMetadata {
  alias: string;
  tags: string[];
  rating: number;
}

export function SearchMetadataEditor({ fileId, initialAlias, initialTags, initialRating, metadataLoaded, onSaved }: {
  fileId: string;
  initialAlias: string;
  initialTags: string[];
  initialRating: number;
  metadataLoaded: boolean;
  onSaved: (saved: SearchMetadata) => void;
}) {
  const [baseline, setBaseline] = React.useState<SearchMetadata>({ alias: initialAlias, tags: initialTags, rating: initialRating });
  const [alias, setAlias] = React.useState(initialAlias);
  const [tags, setTags] = React.useState(initialTags);
  const [rating, setRating] = React.useState(initialRating);
  const [loaded, setLoaded] = React.useState(metadataLoaded);
  const [loadError, setLoadError] = React.useState(metadataLoaded ? '' : 'Не удалось загрузить поисковые свойства. Повторите попытку.');
  const [retrying, setRetrying] = React.useState(false);
  const [catalog, setCatalog] = React.useState<UserTag[]>([]);
  const [catalogError, setCatalogError] = React.useState('');
  const [loading, setLoading] = React.useState(true);
  const [query, setQuery] = React.useState('');
  const [open, setOpen] = React.useState(false);
  const [creatingTag, setCreatingTag] = React.useState(false);
  const [saving, setSaving] = React.useState(false);
  const [message, setMessage] = React.useState('');
  const picker = React.useRef<HTMLDivElement>(null);
  const addButton = React.useRef<HTMLButtonElement>(null);
  const starButtons = React.useRef<Array<HTMLButtonElement | null>>([]);
  const pickerId = React.useId();

  React.useEffect(() => {
    let alive = true;
    apiGet<{ items: UserTag[] }>('/api/settings/tags').then((result) => {
      if (alive) setCatalog((current) => {
        const next = new Map((result.items || []).map((item) => [item.id, item]));
        current.forEach((item) => { if (!next.has(item.id)) next.set(item.id, item); });
        return [...next.values()].sort((a, b) => a.name.localeCompare(b.name));
      });
    }).catch((e: Error) => { if (alive) setCatalogError(e.message); })
      .finally(() => { if (alive) setLoading(false); });
    return () => { alive = false; };
  }, []);

  React.useEffect(() => {
    if (!open || creatingTag) return;
    const outside = (event: PointerEvent) => {
      if (!picker.current?.contains(event.target as Node)) setOpen(false);
    };
    document.addEventListener('pointerdown', outside);
    return () => document.removeEventListener('pointerdown', outside);
  }, [open, creatingTag]);

  const available = catalog.filter((item) => !tags.some((name) => tagKey(name) === tagKey(item.name))
    && tagKey(item.name).includes(tagKey(query)));
  const dirty = alias !== baseline.alias || tags.length !== baseline.tags.length
    || tags.some((tag, index) => tag !== baseline.tags[index]) || rating !== baseline.rating;

  async function retryMetadata() {
    setRetrying(true);
    setLoadError('');
    try {
      const result = await apiGet<SearchMetadata>(`/api/files/${encodeURIComponent(fileId)}/search-metadata`);
      const next = { alias: result.alias || '', tags: result.tags || [], rating: result.rating || 0 };
      setBaseline(next);
      setAlias(next.alias);
      setTags(next.tags);
      setRating(next.rating);
      setLoaded(true);
    } catch (e) {
      setLoadError((e as Error).message || 'Не удалось загрузить поисковые свойства.');
    } finally {
      setRetrying(false);
    }
  }

  async function save(event: React.FormEvent) {
    event.preventDefault();
    if (!loaded || saving || !dirty) return;
    setSaving(true);
    setMessage('');
    try {
      const saved = await apiPut<SearchMetadata>(`/api/files/${encodeURIComponent(fileId)}/search-metadata`, {
        alias: alias.trim(), tags, rating,
      });
      const next = { alias: saved.alias || '', tags: saved.tags || [], rating: saved.rating || 0 };
      setBaseline(next);
      setAlias(next.alias);
      setTags(next.tags);
      setRating(next.rating);
      onSaved(next);
      setMessage('Сохранено');
    } catch (e) { setMessage((e as Error).message || 'Не удалось сохранить'); }
    finally { setSaving(false); }
  }

  async function createTag(tag: UserTag) {
    const saved = await apiPost<UserTag>('/api/settings/tags/save', tag);
    setCatalog((current) => [...current.filter((item) => item.id !== saved.id), saved]
      .sort((a, b) => a.name.localeCompare(b.name)));
    setCatalogError('');
    setTags((current) => current.some((name) => tagKey(name) === tagKey(saved.name)) ? current : [...current, saved.name]);
    setMessage('');
    return saved;
  }

  function setRatingAndFocus(value: number) {
    setRating(value);
    setMessage('');
    starButtons.current[value > 0 ? value - 1 : 0]?.focus();
  }

  return <>
    <form className="prop-search-meta" onSubmit={save}>
      {!loaded && <div className="prop-err" role="alert">
        {loadError}
        <button type="button" className="btn text" disabled={retrying} onClick={() => void retryMetadata()}>
          {retrying ? 'Загружаем…' : 'Повторить'}
        </button>
      </div>}
      <TextField label="Имя для поиска" value={alias} maxLength={120} disabled={saving || !loaded}
        onChange={(event) => { setAlias(event.target.value); setMessage(''); }} placeholder="Например, важный документ" />
      <div className="prop-search-help">Помогает найти файл, сохраняя его настоящее имя.</div>
      <div className="prop-section">Теги</div>
      <div className="prop-tag-list" aria-label="Теги файла">
        {tags.map((name) => {
          const tag = catalog.find((item) => tagKey(item.name) === tagKey(name));
          return <span className="tag-chip" style={tagStyle(tag?.color)} key={tagKey(name)}><span className="tag-dot" /><span>{name}</span>
            <button type="button" aria-label={`Снять тег ${name}`} disabled={saving || !loaded}
              onClick={() => { setTags(tags.filter((item) => item !== name)); setMessage(''); }}><Icon.x size={14} /></button></span>;
        })}
        <div className="tag-picker" ref={picker} onBlur={(event) => { if (!creatingTag && !event.currentTarget.contains(event.relatedTarget as Node)) setOpen(false); }}
          onKeyDown={(event) => { if (event.key === 'Escape' && open) { event.preventDefault(); event.stopPropagation(); setOpen(false); addButton.current?.focus(); } }}>
          <button type="button" className="tag-chip tag-add" ref={addButton} disabled={saving || !loaded || tags.length >= 20}
            aria-label="Добавить тег" aria-expanded={open} aria-controls={open ? pickerId : undefined}
            onClick={() => { setQuery(''); setOpen(!open); }}><Icon.plus size={18} /></button>
          {open && <div className="tag-picker-menu" id={pickerId}>
            <SearchField leading={<Icon.search size={18} />} autoFocus label="Поиск тегов" placeholder="Поиск тегов" value={query} onChange={(event) => setQuery(event.target.value)} />
            <div className="tag-picker-options" aria-label="Доступные теги">
              {loading ? <div className="prop-empty" role="status">Загрузка…</div> : catalogError ? <div className="prop-err" role="alert">{catalogError}</div> : <>
                {available.map((tag) => <button type="button" className="tag-picker-option" key={tag.id} style={tagStyle(tag.color)}
                  onClick={() => { setTags([...tags, tag.name]); setMessage(''); setOpen(false); addButton.current?.focus(); }}><span className="tag-dot" />{tag.name}</button>)}
                {!available.length && <div className="prop-empty">{query ? 'Теги не найдены' : 'Нет доступных тегов'}</div>}
              </>}
            </div>
            <button type="button" className="tag-manage-link" onClick={() => setCreatingTag(true)}>Создать тег</button>
            <a className="tag-manage-link" href="/settings#tags">Управление тегами в настройках</a>
          </div>}
        </div>
      </div>
      {tags.length >= 20 && <div className="prop-search-help">Максимум 20 тегов на файл.</div>}
      <div className="prop-section">Личный рейтинг</div>
      <div className="prop-rating-row">
        <div className="prop-rating" role="radiogroup" aria-label="Личный рейтинг файла">
          {[1, 2, 3, 4, 5].map((value) => <button type="button" role="radio" key={value}
            className={'prop-rating-star' + (rating >= value ? ' selected' : '')}
            aria-label={`Оценить на ${value} из 5`} aria-checked={rating === value}
            tabIndex={rating === value || rating === 0 && value === 1 ? 0 : -1}
            ref={(element) => { starButtons.current[value - 1] = element; }}
            disabled={saving || !loaded} onClick={() => { setRating(value); setMessage(''); }}
            onKeyDown={(event) => {
              if (event.key === 'ArrowRight' || event.key === 'ArrowUp') { event.preventDefault(); setRatingAndFocus(Math.min(5, value + 1)); }
              if (event.key === 'ArrowLeft' || event.key === 'ArrowDown') { event.preventDefault(); setRatingAndFocus(Math.max(1, value - 1)); }
              if (event.key === 'Home') { event.preventDefault(); setRatingAndFocus(1); }
              if (event.key === 'End') { event.preventDefault(); setRatingAndFocus(5); }
            }}>{rating >= value ? '★' : '☆'}</button>)}
        </div>
        <button type="button" className="btn text" disabled={saving || !loaded || rating === 0}
          onClick={() => { setRating(0); setMessage(''); }}>Сбросить рейтинг</button>
      </div>
      <div className="prop-search-actions"><button className="btn outlined" disabled={saving || !loaded || !dirty}>
        {saving ? 'Сохраняем…' : 'Сохранить'}
      </button>
        {message && <span role="status" className={message === 'Сохранено' ? 'prop-search-ok' : 'prop-err'}>{message}</span>}
      </div>
    </form>
    {creatingTag && <TagEditorModal initial={{ id: '', name: '', color: '#6750A4' }}
      onClose={() => setCreatingTag(false)} onSave={createTag} />}
  </>;
}
