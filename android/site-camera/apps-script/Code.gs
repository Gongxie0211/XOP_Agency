/**
 * CRUX現場カメラ → Googleドライブ 受け口
 * アプリから届いた写真を「CRUX現場カメラ / 現場名 / 段階」フォルダに保存します。
 * ウェブアプリとして「次のユーザーとして実行：自分」「アクセスできるユーザー：全員」で公開してください。
 */
const KEY = 'ここに合言葉を貼る';          // アプリと同じ合言葉（変えないでください）
const ROOT_NAME = 'CRUX現場カメラ';

function doPost(e) {
  try {
    const req = JSON.parse(e.postData.contents);
    if (req.key !== KEY) return out_({ ok: false, error: 'bad key' });
    let folder = root_();
    (req.folders || []).forEach(function (name) { folder = child_(folder, String(name)); });
    const bytes = Utilities.base64Decode(req.data);
    const blob = Utilities.newBlob(bytes, req.mimeType || 'image/jpeg', req.name);
    const same = folder.getFilesByName(req.name);
    if (same.hasNext()) return out_({ ok: true, id: same.next().getId(), dup: true });
    const file = folder.createFile(blob);
    return out_({ ok: true, id: file.getId() });
  } catch (err) {
    return out_({ ok: false, error: String(err) });
  }
}

function doGet() {
  return out_({ ok: true, app: 'CRUX現場カメラ受け口' });
}

function root_() {
  const it = DriveApp.getFoldersByName(ROOT_NAME);
  return it.hasNext() ? it.next() : DriveApp.createFolder(ROOT_NAME);
}

function child_(parent, name) {
  const lock = LockService.getScriptLock();
  lock.waitLock(20000);
  try {
    const it = parent.getFoldersByName(name);
    return it.hasNext() ? it.next() : parent.createFolder(name);
  } finally {
    lock.releaseLock();
  }
}

function out_(obj) {
  return ContentService.createTextOutput(JSON.stringify(obj)).setMimeType(ContentService.MimeType.JSON);
}
