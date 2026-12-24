'use strict';

const KOREAN = navigator.language.toLowerCase().startsWith('ko');
const TEXT = KOREAN ? {
  title: '메가 다운로더', password: '비밀번호', login: '로그인', logout: '로그아웃', wrong: '비밀번호가 맞지 않습니다.',
  locked: '실패가 이어져 잠시 잠겼습니다. 30초 뒤에 다시 시도하세요.', offline: '기기에 연결할 수 없습니다.',
  start: '시작', pause: '일시정지', clear: '완료 항목 정리', links: 'MEGA 링크', name: '묶음 이름 (비워 두면 자동)',
  subfolder: '묶음 폴더 만들기', startNow: '바로 시작', add: '추가', empty: '다운로드 목록이 비어 있습니다.',
  resume: '이어받기', retry: '다시 시도', remove: '삭제', confirm: '목록에서 지울까요? 받다 만 파일은 삭제됩니다.',
  quota: 'MEGA 전송 한도 초과 · 다시 시작:', network: '네트워크를 기다리는 중', left: '남음', none: '추가할 링크를 찾지 못했습니다.',
  added: (n) => `${n}개를 추가했습니다.`, duplicates: (n) => `이미 목록에 있는 ${n}개는 제외했습니다.`,
  failed: (n) => `${n}개는 비밀번호나 계정이 필요해 앱에서 직접 추가해야 합니다.`,
  states: {
    QUEUED: '대기', DOWNLOADING: '받는 중', PAUSED: '일시정지', CHECKING: '무결성 확인 중',
    EXTRACTING: '압축 푸는 중', COMPLETED: '완료', ERROR: '오류',
  },
  errors: {
    NETWORK: '네트워크 오류', QUOTA_EXCEEDED: '전송 한도 초과', RATE_LIMITED: '요청이 너무 많음', SERVER: 'MEGA 서버 오류',
    TEMPORARILY_UNAVAILABLE: '잠시 사용할 수 없음', LINK_NOT_FOUND: '링크가 없거나 삭제됨', LINK_BLOCKED: '차단된 링크',
    FOLDER_EMPTY: '빈 폴더', ACCESS_DENIED: '접근이 거부됨', KEY_MISSING: '링크에 키가 없음', KEY_INVALID: '키가 맞지 않음',
    STORAGE_FULL: '저장 공간 부족', STORAGE_ERROR: '저장할 수 없음', INTEGRITY: '파일이 손상됨', UNSUPPORTED: '지원하지 않는 링크',
    UNKNOWN: '알 수 없는 오류',
  },
} : {
  title: 'MegaDownloader', password: 'Password', login: 'Log in', logout: 'Log out', wrong: 'Wrong password.',
  locked: 'Too many failures. Try again in 30 seconds.', offline: 'Cannot reach the device.',
  start: 'Start', pause: 'Pause', clear: 'Clear completed', links: 'MEGA links', name: 'Package name (optional)',
  subfolder: 'Create a package folder', startNow: 'Start now', add: 'Add', empty: 'The download list is empty.',
  resume: 'Resume', retry: 'Retry', remove: 'Remove', confirm: 'Remove from the list? Partial files are deleted.',
  quota: 'MEGA transfer quota exceeded · resumes at', network: 'Waiting for the network', left: 'left', none: 'No links found.',
  added: (n) => `Added ${n}.`, duplicates: (n) => `Skipped ${n} already in the list.`,
  failed: (n) => `${n} need a password or an account; add them in the app.`,
  states: {
    QUEUED: 'Queued', DOWNLOADING: 'Downloading', PAUSED: 'Paused', CHECKING: 'Verifying',
    EXTRACTING: 'Extracting', COMPLETED: 'Completed', ERROR: 'Error',
  },
  errors: {
    NETWORK: 'Network error', QUOTA_EXCEEDED: 'Quota exceeded', RATE_LIMITED: 'Too many requests', SERVER: 'MEGA server error',
    TEMPORARILY_UNAVAILABLE: 'Temporarily unavailable', LINK_NOT_FOUND: 'Link not found or removed', LINK_BLOCKED: 'Blocked link',
    FOLDER_EMPTY: 'Empty folder', ACCESS_DENIED: 'Access denied', KEY_MISSING: 'The link has no key', KEY_INVALID: 'Wrong key',
    STORAGE_FULL: 'Not enough storage', STORAGE_ERROR: 'Cannot write', INTEGRITY: 'The file is damaged', UNSUPPORTED: 'Unsupported link',
    UNKNOWN: 'Unknown error',
  },
};

const $ = (id) => document.getElementById(id);
const POLL_MILLIS = 2000;
let running = false;
let reveal = null;
let timer = 0;

document.documentElement.lang = KOREAN ? 'ko' : 'en';
document.title = TEXT.title;
for (const node of document.querySelectorAll('[data-text]')) node.textContent = TEXT[node.dataset.text];
$('name').placeholder = TEXT.name;
$('name').setAttribute('aria-label', TEXT.name);

function send(path, body = {}) {
  return fetch('/api/' + path, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-MegaDownloader': '1' },
    body: JSON.stringify(body),
  });
}

async function command(path, body) {
  const response = await send(path, body).catch(() => null);
  if (response && response.status === 401) showLogin();
  refresh();
  return response;
}

function bytes(value) {
  if (value < 1024) return value + ' B';
  const units = ['KB', 'MB', 'GB', 'TB'];
  let unit = -1;
  do { value /= 1024; unit++; } while (value >= 1024 && unit < units.length - 1);
  return value.toFixed(value < 10 ? 2 : value < 100 ? 1 : 0) + ' ' + units[unit];
}

function duration(seconds) {
  const h = Math.floor(seconds / 3600), m = Math.floor(seconds / 60) % 60, s = Math.floor(seconds) % 60;
  return (h ? h + ':' + String(m).padStart(2, '0') : m) + ':' + String(s).padStart(2, '0');
}

function element(tag, className, text) {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text !== undefined) node.textContent = text;
  return node;
}

function itemButton(label, action, id, question) {
  const button = element('button', 'small', label);
  button.type = 'button';
  button.dataset.key = action + id;
  button.addEventListener('click', () => {
    if (!question || confirm(question)) command('items', { ids: [id], action });
  });
  return button;
}

function describe(item) {
  const parts = [item.state === 'ERROR' ? TEXT.errors[item.error] || item.error : TEXT.states[item.state]];
  if (item.fraction !== null) parts.push(Math.floor(item.fraction * 100) + '%');
  if (item.size >= 0) {
    parts.push(item.state === 'COMPLETED' ? bytes(item.size) : `${bytes(item.downloaded)} / ${bytes(item.size)}`);
  }
  if (item.speed > 0) {
    parts.push(bytes(item.speed) + '/s', duration((item.size - item.downloaded) / item.speed) + ' ' + TEXT.left);
  }
  return parts.join(' · ');
}

function renderItem(item) {
  const row = element('div', 'item ' + item.state);
  const main = element('div', 'main');
  main.append(element('div', 'title', item.name));
  const buttons = element('div', 'buttons');
  if (['QUEUED', 'DOWNLOADING', 'CHECKING'].includes(item.state)) buttons.append(itemButton(TEXT.pause, 'pause', item.id));
  if (item.state === 'PAUSED') buttons.append(itemButton(TEXT.resume, 'resume', item.id));
  if (item.state === 'ERROR') buttons.append(itemButton(TEXT.retry, 'resume', item.id));
  buttons.append(itemButton(TEXT.remove, 'remove', item.id, TEXT.confirm));
  if (item.state !== 'COMPLETED' && item.size > 0) {
    const bar = element('progress');
    bar.max = 1;
    bar.value = item.fraction !== null ? item.fraction : item.downloaded / item.size;
    bar.setAttribute('aria-label', item.name);
    main.append(bar);
  }
  main.append(element('div', 'info', describe(item)));
  row.append(main, buttons);
  return row;
}

function render(status) {
  running = status.running;
  $('toggle').textContent = running ? TEXT.pause : TEXT.start;
  $('toggle').hidden = !running && !status.startable;
  $('clear').hidden = !status.packages.some((pack) => pack.items.some((item) => item.state === 'COMPLETED'));
  const notes = [];
  if (status.speed > 0) notes.push(bytes(status.speed) + '/s');
  if (status.waitingForNetwork) notes.push(TEXT.network);
  if (status.quotaUntil) notes.push(TEXT.quota + ' ' + new Date(status.quotaUntil).toLocaleTimeString());
  $('summary').textContent = notes.join(' · ');

  // 다시 그려도 키보드 초점을 잃지 않게 한다.
  const focused = document.activeElement && document.activeElement.dataset.key;
  const packages = status.packages.map((pack) => {
    const section = element('section', 'package');
    section.id = 'package-' + pack.id;
    section.append(element('h2', '', pack.name), ...pack.items.map(renderItem));
    return section;
  });
  $('packages').replaceChildren(...(packages.length ? packages : [element('p', 'empty', TEXT.empty)]));
  if (focused) {
    const button = document.querySelector(`[data-key="${focused}"]`);
    if (button) button.focus();
  }

  // 목록이 길어도 방금 추가한 것이 보이게 한다.
  const added = reveal && $('package-' + reveal);
  if (added) {
    added.scrollIntoView({ block: 'center', behavior: 'smooth' });
    reveal = null;
  }
}

function showLogin() {
  clearTimeout(timer);
  $('login').hidden = false;
  $('app').hidden = $('actions').hidden = true;
  $('summary').textContent = '';
  $('password').focus();
}

async function refresh() {
  clearTimeout(timer);
  try {
    const response = await fetch('/api/status');
    if (response.status === 401) return showLogin();
    render(await response.json());
    $('login').hidden = true;
    $('app').hidden = $('actions').hidden = false;
  } catch (error) {
    $('summary').textContent = TEXT.offline;
  }
  clearTimeout(timer);
  timer = setTimeout(refresh, document.hidden ? POLL_MILLIS * 5 : POLL_MILLIS);
}

$('login').addEventListener('submit', async (event) => {
  event.preventDefault();
  $('login-error').textContent = '';
  const response = await send('login', { password: $('password').value }).catch(() => null);
  if (response && response.ok) {
    $('password').value = '';
    refresh();
  } else {
    $('login-error').textContent = !response ? TEXT.offline : response.status === 429 ? TEXT.locked : TEXT.wrong;
  }
});

$('add').addEventListener('submit', async (event) => {
  event.preventDefault();
  const response = await command('add', {
    links: $('links').value, name: $('name').value, subfolder: $('subfolder').checked, start: $('start').checked,
  });
  if (!response || !response.ok) return;
  const result = await response.json();
  $('add-result').textContent = ['added', 'duplicates', 'failed']
    .filter((key) => result[key]).map((key) => TEXT[key](result[key])).join(' ') || TEXT.none;
  if (!result.added) return;
  $('links').value = $('name').value = '';
  reveal = result.package;
  refresh();
});

$('toggle').addEventListener('click', () => command(running ? 'pause' : 'start'));
$('clear').addEventListener('click', () => command('clear'));
$('logout').addEventListener('click', () => command('logout'));
document.addEventListener('visibilitychange', () => { if (!document.hidden && $('login').hidden) refresh(); });
refresh();
