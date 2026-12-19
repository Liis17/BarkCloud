import 'fake-indexeddb/auto';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { clearUploadTasks, deleteUploadTasks, loadUploadTasks, saveUploadTask } from './uploadQueueStore';

describe('uploadQueueStore', () => {
  beforeEach(async () => {
    await clearUploadTasks();
  });

  it('does not open IndexedDB for an empty deletion', async () => {
    const open = vi.spyOn(indexedDB, 'open');
    try {
      await deleteUploadTasks([]);
      expect(open).not.toHaveBeenCalled();
    } finally { open.mockRestore(); }
  });

  async function seed(id: string) {
    await saveUploadTask({
      version: 1, id, idempotencyKey: id, batchId: 'batch', fileName: id, fileSize: 0,
      fileType: '', lastModified: 0, sha256: null, sessionId: null, fileId: null,
      status: 'failed', attachOptions: {}, progress: 0, error: null, createdAt: 1, updatedAt: 1,
    });
  }

  it('commits selected keys in one transaction before a fresh read', async () => {
    await Promise.all(['a','b','c'].map(seed));
    const begin = vi.spyOn(IDBDatabase.prototype, 'transaction');
    try {
      await deleteUploadTasks(['a','c','missing']);
      expect(begin).toHaveBeenCalledExactlyOnceWith('tasks', 'readwrite');
    } finally { begin.mockRestore(); }
    expect((await loadUploadTasks()).map(t => t.id)).toEqual(['b']);
  });

  it('rejects an aborted batch without committing a partial deletion', async () => {
    await Promise.all(['a','b'].map(seed));
    const original = IDBObjectStore.prototype.delete;
    const del = vi.spyOn(IDBObjectStore.prototype, 'delete').mockImplementationOnce(function(this: IDBObjectStore, key) {
      const result = original.call(this, key);
      queueMicrotask(() => this.transaction.abort());
      return result;
    });
    try {
      await expect(deleteUploadTasks(['a','b'])).rejects.toBeTruthy();
    } finally { del.mockRestore(); }
    expect((await loadUploadTasks()).map(t => t.id)).toEqual(['a','b']);
  });

  it('round-trips recovery metadata and strips volatile secrets', async () => {
    await saveUploadTask({
      version: 1,
      id: 'task-1',
      idempotencyKey: 'key-1',
      batchId: 'batch-1',
      fileName: 'movie.mp4',
      fileSize: 42,
      fileType: 'video/mp4',
      lastModified: 123,
      sha256: 'abc',
      sessionId: 'session-1',
      fileId: 'file-1',
      status: 'uploading',
      attachOptions: { routeByMediaKind: true, albumId: 'album-1', playlistId: 'playlist-1' },
      progress: 0.5,
      error: null,
      createdAt: 1,
      updatedAt: 2,
      uploadToken: 'must-not-be-persisted',
      file: new File(['secret'], 'movie.mp4'),
      abortCtrl: new AbortController(),
    } as never);

    const [stored] = await loadUploadTasks();
    expect(stored).toMatchObject({
      id: 'task-1',
      sessionId: 'session-1',
      progress: 0.5,
      attachOptions: { routeByMediaKind: true, albumId: 'album-1', playlistId: 'playlist-1' },
    });
    expect(stored).not.toHaveProperty('uploadToken');
    expect(stored).not.toHaveProperty('file');
    expect(stored).not.toHaveProperty('abortCtrl');
  });

  it('does not let an older asynchronous snapshot overwrite newer state', async () => {
    const base = {
      version: 1 as const,
      id: 'task-1',
      idempotencyKey: 'key-1',
      batchId: 'batch-1',
      fileName: 'movie.mp4',
      fileSize: 42,
      fileType: 'video/mp4',
      lastModified: 123,
      sha256: 'abc',
      sessionId: 'session-1',
      fileId: 'file-1',
      attachOptions: {},
      progress: 1,
      error: null,
      createdAt: 1,
    };
    await saveUploadTask({ ...base, status: 'processing', updatedAt: 10 });
    await saveUploadTask({ ...base, status: 'uploading', updatedAt: 9 });

    const [stored] = await loadUploadTasks();
    expect(stored.status).toBe('processing');
    expect(stored.updatedAt).toBe(10);
  });
});
