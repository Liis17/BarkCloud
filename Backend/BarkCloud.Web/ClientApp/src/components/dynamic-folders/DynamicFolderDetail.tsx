import React from 'react';
import { Icon } from '../Icon';
import { MediaThumb } from '../media/MediaThumb';
import { VideoBadge } from '../media/VideoBadge';
import { Lightbox } from '../media/Lightbox';
import { Loading, EmptyState } from '../ui/EmptyState';
import { SelectionBar } from '../ui/SelectionBar';
import { ConfirmModal } from '../ui/ConfirmModal';
import { DynamicFolderFormModal } from './DynamicFolderFormModal';
import { useMediaActions } from '../../hooks/useMediaActions';
import { useSelection } from '../../hooks/useSelection';
import { useConfirm } from '../../hooks/useDialog';
import { useTextFileViewer } from '../../hooks/useTextFileViewer';
import { textContentUrl } from '../../lib/textFiles';
import { apiGet, apiPost, deleteEntriesBatch, deleteMediaBatch, downloadFile } from '../../lib/api';
import { GRID_SIZES, kindRu, fmtFull, plural } from '../../lib/format';
import { useDocumentHead } from '../../hooks/useDocumentHead';
import type { Album, DynamicFolder, MediaItem, Page } from '../../lib/types';
import type { ToastPush } from '../../hooks/useToast';

interface Props {
  folder: DynamicFolder;
  onBack: () => void;
  onChanged: () => void;
  toast: ToastPush;
  albums?: Album[];
  reloadAlbums?: () => void;
}

/** Просмотр содержимого умной папки: сетка превью или список (по folder.viewMode), собранные по критериям. */
export function DynamicFolderDetail({ folder, onBack, onChanged, toast, albums, reloadAlbums }: Props) {
  const [items, setItems] = React.useState<MediaItem[] | null>(null);
  const [lightbox, setLightbox] = React.useState<number | null>(null);
  const { openTextFile, textViewer } = useTextFileViewer();
  const [editing, setEditing] = React.useState(false);
  const [bulkConfirm, setBulkConfirm] = React.useState(false);
  const [confirmNode, confirm] = useConfirm();
  const fsel = useSelection();
  const isDuplicateFolder = folder.id === 'sys-duplicate-media' || folder.id === 'sys-duplicate-files';

  useDocumentHead(
    () => ({ title: folder.name, iconUrl: folder.coverUrl || null }),
    [folder.name, folder.coverUrl],
    10,
  );

  const load = React.useCallback(() => {
    setItems(null);
    fsel.clear();
    loadFolderItems(folder.id, isDuplicateFolder)
      .then((loaded) => setItems(loaded))
      .catch((e) => {
        toast((e as Error).message, 'err');
        setItems([]);
      });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [folder.id, isDuplicateFolder, fsel.clear]);
  React.useEffect(load, [load]);

  const actions = useMediaActions({
    albums,
    toast,
    reloadAlbums,
    onRenamed: () => {
      load();
      onChanged();
    },
    onRemoved: () => {
      load();
      onChanged();
    },
  });

  // Lightbox умеет только фото/видео; документы/аудио открываем скачиванием.
  const media = React.useMemo(() => (items || []).filter((m) => m.kind === 'photo' || m.kind === 'video'), [items]);
  const duplicateGroups = React.useMemo(() => groupDuplicates(items || []), [items]);
  const orderedIds = React.useMemo(
    () => (isDuplicateFolder ? duplicateGroups.flatMap((g) => g.items) : items || []).map((m) => m.id),
    [duplicateGroups, isDuplicateFolder, items],
  );

  async function download(id: string) {
    try {
      await downloadFile(id);
    } catch (e) {
      toast((e as Error).message, 'err');
    }
  }
  function openItem(m: MediaItem) {
    if (openTextFile({ name: m.name, size: m.size, contentUrl: textContentUrl({ kind: 'owned', fileId: m.id }), onDownload: () => download(m.id) })) return;
    if (m.kind === 'photo' || m.kind === 'video') setLightbox(media.findIndex((x) => x.id === m.id));
    else download(m.id);
  }
  function toggleItem(m: MediaItem, shift: boolean) {
    fsel.select(m.id, orderedIds, shift);
  }
  function clickItem(m: MediaItem, shift: boolean) {
    if (fsel.active) toggleItem(m, shift);
    else openItem(m);
  }
  async function bulkDelete() {
    const selected = (items || []).filter((m) => fsel.has(m.id));
    let ok = 0;
    const entryIds: string[] = [];
    const fallbackMedia: MediaItem[] = [];

    for (const m of selected) {
      if (m.entryIds && m.entryIds.length > 0) {
        entryIds.push(...m.entryIds);
      } else {
        fallbackMedia.push(m);
      }
    }

    if (entryIds.length) {
      try {
        const result = await deleteEntriesBatch(entryIds);
        ok += result.succeeded;
        if (result.failed)
          toast(`Не удалось переместить записей: ${result.failed}`, 'err');
      } catch (e) {
        toast((e as Error).message, 'err');
      }
    }

    const fallbackIds: string[] = [];
    for (const m of fallbackMedia) {
      try {
        if (m.kind !== 'photo' && m.kind !== 'video')
          throw new Error('нет записи файла в папке');
        fallbackIds.push(m.id);
      } catch (e) {
        toast(`«${m.entryNames?.[0] || m.name}»: ${(e as Error).message}`, 'err');
      }
    }
    if (fallbackIds.length) {
      try {
        const result = await deleteMediaBatch(fallbackIds);
        ok += result.succeeded;
        if (result.failed)
          toast(`Не удалось переместить медиа: ${result.failed}`, 'err');
      } catch (e) {
        toast((e as Error).message, 'err');
      }
    }

    setBulkConfirm(false);
    fsel.clear();
    if (ok) {
      toast(`Перемещено в корзину: ${ok}`);
      load();
      onChanged();
    }
  }
  async function removeFolder() {
    if (!(await confirm({ title: 'Удалить умную папку?', message: 'Файлы останутся в облаке.', confirmLabel: 'Удалить', danger: true }))) return;
    try {
      await apiPost('/api/dynamic-folders/delete', { folder: folder.id });
      onChanged();
      onBack();
    } catch (e) {
      toast((e as Error).message, 'err');
    }
  }

  function renderListRow(m: MediaItem, showLocation = false) {
    const checked = fsel.has(m.id);
    return (
      <div
        key={m.id}
        tabIndex={-1}
        className={'df-list-row' + (checked ? ' checked' : '')}
        onClick={(e) => { e.currentTarget.focus(); clickItem(m, e.shiftKey); }}
        onContextMenu={(e) => actions.openMenu(e, m)}
      >
        <button
          className="df-selbox"
          onClick={(e) => {
            e.stopPropagation();
            toggleItem(m, e.shiftKey);
          }}
          title="Выбрать"
        >
          {checked ? <Icon.check size={14} /> : null}
        </button>
        <div className={'file-icon ' + (m.iconKind || 'doc')}>{m.ext || 'FILE'}</div>
        <div className="df-list-main">
          <div className="fn">{m.name}</div>
          {showLocation && m.entryPaths?.length ? <EntryLocation paths={m.entryPaths} className="meta" /> : <div className="meta">{kindRu(m.kind)}</div>}
        </div>
        <div className="df-list-size">{m.sizeLabel || '—'}</div>
        <div className="df-list-date">{fmtFull(m.createdAt)}</div>
      </div>
    );
  }

  function renderMediaTile(m: MediaItem, extraClass = '') {
    const checked = fsel.has(m.id);
    return (
      <div
        key={m.id}
        tabIndex={-1}
        className={'photo' + (extraClass ? ' ' + extraClass : '') + (checked ? ' checked' : '')}
        onClick={(e) => { e.currentTarget.focus(); clickItem(m, e.shiftKey); }}
        onContextMenu={(e) => actions.openMenu(e, m)}
      >
        <MediaThumb media={m} sizes={GRID_SIZES} colorPlaceholder={folder.viewMode !== 1} />
        <button
          className="selbox"
          onClick={(e) => {
            e.stopPropagation();
            toggleItem(m, e.shiftKey);
          }}
          title="Выбрать"
        >
          {checked ? <Icon.check size={14} /> : null}
        </button>
        {m.kind === 'video' && <VideoBadge media={m} />}
      </div>
    );
  }

  return (
    <div>
      <SelectionBar
        count={fsel.count}
        onClear={fsel.clear}
        actions={[{ label: 'Удалить', icon: 'trash', danger: true, onClick: () => setBulkConfirm(true) }]}
      />
      <div className="date-head" style={{ marginBottom: 18 }}>
        <div style={{ display: 'flex', alignItems: 'center', gap: 12 }}>
          <button className="icon-btn" onClick={onBack} title="Назад">
            <Icon.arrow size={20} style={{ transform: 'rotate(180deg)' }} />
          </button>
          <h3>{folder.name}</h3>
        </div>
        {!folder.isSystem && (
          <div className="right" style={{ gap: 8 }}>
            <button className="btn outlined" onClick={() => setEditing(true)}>
              <Icon.pencil size={16} /> Изменить
            </button>
            <button className="btn text" onClick={removeFolder}>
              <Icon.trash size={16} /> Удалить
            </button>
          </div>
        )}
      </div>

      {items === null ? (
        <Loading />
      ) : items.length === 0 || (isDuplicateFolder && duplicateGroups.length === 0) ? (
        <EmptyState icon="folder" title="Пока пусто" hint="Сюда автоматически попадут файлы, подходящие под условия." />
      ) : isDuplicateFolder ? (
        <div className={'df-dup-groups ' + (folder.viewMode === 1 ? 'list' : 'media')}>
          {duplicateGroups.map((g, index) => (
            <section
              className={'df-dup-group ' + (folder.viewMode === 1 ? 'list' : 'media')}
              key={g.key}
              style={{ '--dup-cols': Math.min(g.items.length, 4) } as React.CSSProperties}
            >
              <div className="df-dup-head">
                <div>
                  <div className="df-dup-title">Группа {index + 1}</div>
                  <div className="df-dup-meta">
                    {g.items.length} {plural(g.items.length, 'файл', 'файла', 'файлов')} · {g.key.slice(0, 12)}
                  </div>
                </div>
              </div>
              {folder.viewMode === 1 ? (
                <div className="df-list df-dup-list">
                  {g.items.map((m) => renderListRow(m, true))}
                </div>
              ) : (
                <div className="df-dup-media-items">
                  {g.items.map((m) => (
                    <div className="df-dup-item" key={m.id}>
                      {renderMediaTile(m, 'df-dup-photo')}
                      {m.entryPaths?.length ? <EntryLocation paths={m.entryPaths} /> : null}
                    </div>
                  ))}
                </div>
              )}
            </section>
          ))}
        </div>
      ) : folder.viewMode === 1 ? (
        <div className="df-list">
          {items.map((m) => renderListRow(m))}
        </div>
      ) : (
        <div className="photo-grid">
          {items.map((m) => renderMediaTile(m))}
        </div>
      )}

      {editing && (
        <DynamicFolderFormModal
          folder={folder}
          onClose={() => setEditing(false)}
          onSaved={() => {
            setEditing(false);
            onChanged();
            load();
            toast('Сохранено');
          }}
          toast={toast}
        />
      )}
      {bulkConfirm && (
        <ConfirmModal
          title="Удалить в корзину?"
          danger
          confirmLabel="Удалить"
          message={`Выбранные элементы (${fsel.count}) будут перемещены в корзину.`}
          onClose={() => setBulkConfirm(false)}
          onConfirm={bulkDelete}
        />
      )}
      {lightbox !== null && <Lightbox items={media} index={lightbox} actions={actions.api} onClose={() => setLightbox(null)} />}
      {textViewer}
      {actions.overlay}
      {confirmNode}
    </div>
  );
}

/** Папка, где лежит копия файла; при нескольких записях — первая и счётчик остальных. */
function EntryLocation({ paths, className = '' }: { paths: string[]; className?: string }) {
  const label = (path: string) => (path === '/' ? 'Файлы' : path.slice(1).split('/').join(' / '));
  const more = paths.length - 1;
  return (
    <div className={'df-entry-path ' + className} title={paths.map(label).join('\n')}>
      <Icon.folder size={12} />
      <span>{label(paths[0])}</span>
      {more > 0 && <span className="more">+{more}</span>}
    </div>
  );
}

async function loadFolderItems(folderId: string, loadAllPages: boolean): Promise<MediaItem[]> {
  const items: MediaItem[] = [];
  let cursorAt: string | null = null;
  let cursorId: string | null = null;

  do {
    const params = new URLSearchParams({ folder: folderId, limit: loadAllPages ? '200' : '100' });
    if (cursorAt) params.set('cursorAt', cursorAt);
    if (cursorId) params.set('cursorId', cursorId);

    const page = await apiGet<Page<MediaItem>>('/api/dynamic-folders/items?' + params.toString());
    items.push(...(page.items || []));
    cursorAt = loadAllPages ? page.nextCursorAt : null;
    cursorId = loadAllPages ? page.nextCursorId : null;
  } while (loadAllPages && cursorAt && cursorId);

  return items;
}

function groupDuplicates(items: MediaItem[]) {
  const groups: { key: string; items: MediaItem[] }[] = [];
  const byKey = new Map<string, { key: string; items: MediaItem[] }>();

  for (const item of items) {
    const key = item.duplicateGroupKey || item.id;
    let group = byKey.get(key);
    if (!group) {
      group = { key, items: [] };
      byKey.set(key, group);
      groups.push(group);
    }
    group.items.push(item);
  }

  return groups.filter((g) => g.items.length > 1);
}
