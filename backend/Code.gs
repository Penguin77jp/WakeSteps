/**
 * WakeSteps の同期先。スプレッドシートに紐づく Apps Script として貼り付ける。
 *
 * GET  ?action=read     → {guide, settings, proposals, log} を JSON で返す（AI とアプリが読む）
 * GET  ?action=propose&proposer=..&key=..&value=..&reason=..
 *                       → proposals に pending で追加し {ok, id} を返す（ブラウザで開くだけで提案できる）
 * POST (JSON)           → アプリからの書き込み。settings と guide は置き換え、log は date で upsert、
 *                         proposals は id で更新（手動変更 user-... は行ごと追加）。
 *
 * ルールの判定はアプリが行う。ここでは判定しない。
 */

const SHEETS = {
  settings: ['key', 'value', 'min', 'max', 'step_limit', 'rationale'],
  proposals: ['id', 'created_at', 'proposer', 'key', 'value', 'reason', 'status', 'decided_at', 'result_reason', 'old_value'],
  log: ['date', 'stop_plan', 'stop_pressed', 'extensions', 'phone_last_use', 'asleep_at', 'asleep_source', 'sleep_min',
    'scheduled_wake', 'goal_reached_at', 'wake_method', 'second_sleep_alarms', 'slept_again', 'sleepiness',
    'outdoor_minutes', 'success', 'recovery_walk', 'streak', 'active_min', 'gym_min', 'week_mode'],
  guide: ['guide'],
};
const MAX_TEXT = 500;
const TIME_ZONE = 'Asia/Tokyo';
const ISO_TIME = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}/;

function doGet(e) {
  const action = (e.parameter.action || 'read').trim();
  if (action === 'read') return withLock(readAll);
  if (action === 'propose') return withLock(() => propose(e.parameter));
  return json({ error: 'unknown action' });
}

function doPost(e) {
  const body = JSON.parse(e.postData.contents);
  return withLock(() => {
    if (Array.isArray(body.settings)) replaceRows('settings', body.settings);
    if (typeof body.guide === 'string') replaceRows('guide', [{ guide: body.guide }]);
    if (Array.isArray(body.log)) upsertRows('log', 'date', body.log);
    if (Array.isArray(body.proposals)) upsertRows('proposals', 'id', body.proposals);
    return { ok: true };
  });
}

function readAll() {
  const guideRows = rows('guide');
  return {
    guide: guideRows.length ? guideRows[0].guide : '',
    settings: rows('settings'),
    proposals: rows('proposals'),
    log: rows('log'),
  };
}

function propose(p) {
  const fields = ['proposer', 'key', 'value', 'reason'];
  for (const f of fields) {
    if (!p[f] || !String(p[f]).trim()) return { error: f + ' is required' };
  }
  const existing = rows('proposals').map(r => Number(r.id)).filter(n => Number.isFinite(n));
  const id = String((existing.length ? Math.max.apply(null, existing) : 0) + 1);
  appendRow('proposals', {
    id: id,
    created_at: new Date().toISOString(),
    proposer: clip(p.proposer),
    key: clip(p.key),
    value: clip(p.value),
    reason: clip(p.reason),
    status: 'pending',
  });
  return { ok: true, id: id, note: 'アプリが次の同期で審査します。結果は action=read の proposals で確認できます。' };
}

// ---- シート操作（値はすべて文字列として保存し、自動変換させない） ----

function sheet(name) {
  const book = SpreadsheetApp.getActiveSpreadsheet();
  let s = book.getSheetByName(name);
  if (!s) {
    s = book.insertSheet(name);
    s.setFrozenRows(1);
  }
  // 列を追加したときに見出しを最新にそろえる（データは列の位置で読むので、追加は末尾にだけ行う）。
  const header = SHEETS[name];
  const columnCount = s.getMaxColumns();
  if (columnCount < header.length) s.insertColumnsAfter(columnCount, header.length - columnCount);
  const current = s.getRange(1, 1, 1, header.length).getDisplayValues()[0];
  if (current.join('	') !== header.join('	')) {
    s.getRange(1, 1, 1, header.length).setValues([header]).setFontWeight('bold');
  }
  return s;
}

function rows(name) {
  const s = sheet(name);
  const last = s.getLastRow();
  if (last < 2) return [];
  const header = SHEETS[name];
  return s.getRange(2, 1, last - 1, header.length).getDisplayValues()
    .map(v => Object.fromEntries(header.map((h, i) => [h, v[i]])));
}

function toValues(name, obj) {
  return SHEETS[name].map(h => (obj[h] === null || obj[h] === undefined) ? '' : String(obj[h]));
}

function writeRow(s, row, values) {
  s.getRange(row, 1, 1, values.length).setNumberFormat('@').setValues([values]);
}

function appendRow(name, obj) {
  const s = sheet(name);
  writeRow(s, s.getLastRow() + 1, toValues(name, obj));
}

function replaceRows(name, list) {
  const s = sheet(name);
  const header = SHEETS[name];
  if (s.getLastRow() > 1) s.getRange(2, 1, s.getLastRow() - 1, header.length).clearContent();
  if (!list.length) return;
  s.getRange(2, 1, list.length, header.length).setNumberFormat('@')
    .setValues(list.map(o => toValues(name, o)));
}

/** keyName で行を探し、渡された列だけを更新する。なければ追加する。 */
function upsertRows(name, keyName, list) {
  const s = sheet(name);
  const header = SHEETS[name];
  const current = rows(name);
  const index = new Map(current.map((r, i) => [String(r[keyName]), i]));
  list.forEach(item => {
    const key = String(item[keyName]);
    if (index.has(key)) {
      const i = index.get(key);
      const merged = Object.assign({}, current[i]);
      header.forEach(h => { if (h in item) merged[h] = item[h]; });
      current[i] = merged;
      writeRow(s, i + 2, toValues(name, merged));
    } else {
      current.push(item);
      index.set(key, current.length - 1);
      writeRow(s, current.length + 1, toValues(name, item));
    }
  });
}

// ---- log タブの列の移行（21列へ） ----
// データは列の位置で読むので、見出しを変えるだけでは既存の行がずれる。
// 見出しが違うときだけ、先にタブを丸ごと複製して退避し、列名で対応づけて行を組み直す。
// 組み直した行は1回の書き込みで置き、あとから古い列を消す。途中で止まっても、
// 次の呼び出しが同じ手順をやり直せる（時刻は ISO 形式のものだけ変換するので、2回目は何も変わらない）。

function cellText(v) {
  return v === null || v === undefined ? '' : String(v);
}

function toLocalClock(v) {
  const text = cellText(v);
  return ISO_TIME.test(text) ? Utilities.formatDate(new Date(text), TIME_ZONE, 'HH:mm') : text;
}

/** 旧い表（見出しと行）から、新しい列の並びの値を作る。同じ名前の列が複数あれば左を使う。 */
function convertLog(oldHeader, oldRows, header) {
  const index = {};
  oldHeader.forEach((name, i) => { if (name && !(name in index)) index[name] = i; });
  const pick = (row, name) => (name in index ? cellText(row[index[name]]) : '');
  const timeColumns = ['stop_plan', 'stop_pressed', 'phone_last_use', 'asleep_at', 'goal_reached_at'];
  return oldRows.map(row => header.map(name => {
    if (name === 'wake_method') {
      const method = pick(row, name);
      return method || (pick(row, 'goal_reached_at') ? 'steps' : '');
    }
    const v = pick(row, name);
    return timeColumns.indexOf(name) >= 0 ? toLocalClock(v) : v;
  }));
}

function migrateLog() {
  const book = SpreadsheetApp.getActiveSpreadsheet();
  const s = book.getSheetByName('log');
  if (!s) return;
  const header = SHEETS.log;
  const lastColumn = Math.max(s.getLastColumn(), 1);
  const lastRow = Math.max(s.getLastRow(), 1);
  const grid = s.getRange(1, 1, lastRow, lastColumn).getDisplayValues();
  let width = lastColumn;
  while (width > 0 && !grid[0][width - 1]) width--;
  const current = grid[0].slice(0, width);
  if (current.length === header.length && current.every((name, i) => name === header[i])) return;

  backupLog(book, s, grid);
  const out = [header].concat(convertLog(current, grid.slice(1), header));
  if (s.getMaxColumns() < header.length) s.insertColumnsAfter(s.getMaxColumns(), header.length - s.getMaxColumns());
  s.getRange(1, 1, out.length, header.length).setNumberFormat('@').setValues(out);
  s.getRange(1, 1, 1, header.length).setFontWeight('bold');
  if (lastColumn > header.length) s.getRange(1, header.length + 1, lastRow, lastColumn - header.length).clearContent();
}

/** 退避用のタブ。同じ中身の退避がすでにあればそれを使い、なければ新しく作る（既存のタブは上書きしない）。 */
function backupLog(book, s, grid) {
  const text = JSON.stringify(grid);
  const prefix = 'log_backup';
  const same = book.getSheets().some(other => {
    if (other.getName().indexOf(prefix) !== 0) return false;
    const rows = other.getLastRow();
    const cols = other.getLastColumn();
    if (rows !== grid.length || cols !== grid[0].length) return false;
    return JSON.stringify(other.getRange(1, 1, rows, cols).getDisplayValues()) === text;
  });
  if (same) return;
  const copy = s.copyTo(book);
  let name = prefix;
  for (let n = 2; book.getSheetByName(name); n++) name = prefix + '_' + n;
  copy.setName(name);
}

function clip(v) {
  return String(v).trim().slice(0, MAX_TEXT);
}

function withLock(fn) {
  const lock = LockService.getScriptLock();
  lock.waitLock(20000);
  try {
    migrateLog();
    return json(fn());
  } finally {
    lock.releaseLock();
  }
}

function json(obj) {
  return ContentService.createTextOutput(JSON.stringify(obj)).setMimeType(ContentService.MimeType.JSON);
}
