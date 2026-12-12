import {createHash} from 'node:crypto';
import {triageEvent} from '../proactive-triage.mjs';

const DEFAULT_CDP_URL = 'http://127.0.0.1:19222';

async function withWhatsAppCdp(cdpUrl, fn) {
  const res = await fetch(`${cdpUrl}/json/list`, {signal: AbortSignal.timeout(4000)});
  if (!res.ok) throw new Error(`CDP_LIST_HTTP_${res.status}`);
  const pages = await res.json();
  const wa = pages.find(p => p.type === 'page' && String(p.url || '').includes('web.whatsapp.com'));
  if (!wa?.webSocketDebuggerUrl) {
    throw new Error('WHATSAPP_PAGE_NOT_FOUND');
  }

  const ws = new WebSocket(wa.webSocketDebuggerUrl);
  await new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error('CDP_WS_TIMEOUT')), 5000);
    ws.addEventListener('open', () => { clearTimeout(timer); resolve(); });
    ws.addEventListener('error', err => { clearTimeout(timer); reject(err); });
  });

  let nextId = 1;
  const send = (method, params = {}) => new Promise((resolve, reject) => {
    const id = nextId++;
    const timer = setTimeout(() => reject(new Error(`CDP_TIMEOUT_${method}`)), 8000);
    const onMsg = ev => {
      const msg = JSON.parse(ev.data);
      if (msg.id === id) {
        clearTimeout(timer);
        ws.removeEventListener('message', onMsg);
        if (msg.error) reject(new Error(msg.error.message || 'CDP_ERROR'));
        else resolve(msg.result);
      }
    };
    ws.addEventListener('message', onMsg);
    ws.send(JSON.stringify({id, method, params}));
  });

  const evalJS = async expression => {
    const out = await send('Runtime.evaluate', {expression, returnByValue: true, awaitPromise: true});
    return out?.result?.value;
  };

  try {
    return await fn({send, evalJS});
  } finally {
    try { ws.close(); } catch { /* ignore */ }
  }
}

export async function readUnreadWhatsAppChats({cdpUrl = DEFAULT_CDP_URL} = {}) {
  return withWhatsAppCdp(cdpUrl, async ({evalJS}) => {
    const cleared = await evalJS(`(() => {
      const btn = document.querySelector('#side button[aria-label="End icon button"], #side button[aria-label*="Limpar"], #side button[aria-label*="Cancelar"], #side button[aria-label*="Voltar"], #side [data-icon="x-alt"]');
      if (btn) { (btn.closest('button') || btn).click(); return true; }
      return false;
    })()`);
    if (cleared) {
      await new Promise(r => setTimeout(r, 500));
    }
    const clickedUnread = await evalJS(`(() => {
      const btn = Array.from(document.querySelectorAll('#side button')).find(b => /não lidas|unread/i.test(b.innerText || ''));
      if (btn) { btn.click(); return true; }
      return false;
    })()`);
    if (clickedUnread) {
      await new Promise(r => setTimeout(r, 500));
    }
    const rows = await evalJS(`(() => {
      const items = Array.from(document.querySelectorAll('#pane-side [role="listitem"], #pane-side [role="row"]'));
      const out = [];
      for (const el of items) {
        const badge = el.querySelector('[aria-label*="não lida"], [aria-label*="unread"]');
        if (!badge && !${Boolean(true)}) continue;
        const spans = Array.from(el.querySelectorAll('span[title]')).map(s => s.getAttribute('title')).filter(Boolean);
        const lines = (el.innerText || '').split('\\n').map(s => s.trim()).filter(Boolean);
        const contactName = spans[0] || lines[0] || '';
        if (!contactName) continue;
        const preview = spans[1] || lines.slice(1).join(' | ');
        const unreadText = badge ? (badge.getAttribute('aria-label') || badge.innerText || '1') : 'não lida';
        out.push({
          contactName,
          preview: preview.slice(0, 500),
          unreadLabel: unreadText,
          isGroup: preview.includes(':') || /grupo|potiguar|decor/i.test(contactName)
        });
      }
      return out.slice(0, 25);
    })()`);
    if (clickedUnread) {
      await evalJS(`(() => {
        const btn = Array.from(document.querySelectorAll('#side button')).find(b => /^tudo$|^all$/i.test((b.innerText || '').trim()));
        if (btn) btn.click();
      })()`);
    }
    return Array.isArray(rows) ? rows : [];
  });
}

export async function sendWhatsAppReply({chatName, text, cdpUrl = DEFAULT_CDP_URL}) {
  if (!chatName || !text) throw new Error('CHAT_AND_TEXT_REQUIRED');
  return withWhatsAppCdp(cdpUrl, async ({send, evalJS}) => {
    const sleep = ms => new Promise(r => setTimeout(r, ms));
    await evalJS(`(() => {
      const clearBtn = document.querySelector('[aria-label*="Limpar"], [aria-label*="Cancelar"]');
      if (clearBtn) clearBtn.click();
    })()`);
    await sleep(250);
    const focused = await evalJS(`(() => {
      const inp = document.querySelector('input[data-tab="3"], [contenteditable="true"][data-tab="3"]');
      if (!inp) return false;
      inp.focus();
      return true;
    })()`);
    if (!focused) throw new Error('WA_SEARCH_BOX_NOT_FOUND');

    await send('Input.insertText', {text: chatName});
    await sleep(900);
    await send('Input.dispatchKeyEvent', {type: 'keyDown', key: 'Enter', code: 'Enter', windowsVirtualKeyCode: 13});
    await send('Input.dispatchKeyEvent', {type: 'keyUp', key: 'Enter', code: 'Enter', windowsVirtualKeyCode: 13});
    await sleep(900);

    const header = await evalJS(`document.querySelector('#main header')?.innerText || ''`);
    if (!String(header).toLowerCase().includes(chatName.toLowerCase().slice(0, 12))) {
      throw new Error(`WA_CHAT_MISMATCH:${String(header).slice(0, 60)}`);
    }

    const composerOk = await evalJS(`(() => {
      const box = document.querySelector('#main footer [contenteditable="true"]');
      if (!box) return false;
      box.focus();
      return true;
    })()`);
    if (!composerOk) throw new Error('WA_COMPOSER_NOT_FOUND');

    await send('Input.insertText', {text});
    await sleep(250);
    await send('Input.dispatchKeyEvent', {type: 'keyDown', key: 'Enter', code: 'Enter', windowsVirtualKeyCode: 13});
    await send('Input.dispatchKeyEvent', {type: 'keyUp', key: 'Enter', code: 'Enter', windowsVirtualKeyCode: 13});
    await sleep(500);

    return {sent: true, chatName, header: String(header).split('\n')[0]};
  });
}

function parseList(raw) {
  return String(raw || '')
    .split(',')
    .map(s => s.trim().toLowerCase())
    .filter(Boolean);
}

export async function pollWhatsAppOnce({
  store,
  env = process.env,
  fetcher = fetch,
  onNewEvent = null,
  readChats = readUnreadWhatsAppChats
}) {
  const cdpUrl = (env.WA_CDP_URL || DEFAULT_CDP_URL).trim();
  const ignoreList = parseList(env.WA_IGNORE_CHATS);
  const allowList = parseList(env.WA_ALLOW_CHATS);

  const unread = await readChats({cdpUrl});
  const ingested = [];

  for (const chat of unread) {
    const nameLower = chat.contactName.toLowerCase();
    if (ignoreList.some(item => nameLower.includes(item))) continue;
    if (allowList.length > 0 && !allowList.some(item => nameLower.includes(item))) continue;

    const fingerprint = createHash('sha256')
      .update(`${chat.contactName}|${chat.preview}`)
      .digest('hex')
      .slice(0, 16);
    const dedupeKey = `wa:${nameLower.slice(0, 60)}:${fingerprint}`;

    const triaged = await triageEvent({
      source: 'whatsapp',
      contactName: chat.contactName,
      text: chat.preview,
      isGroup: Boolean(chat.isGroup)
    }, {env, fetcher});

    const result = store.createEvent({
      dedupeKey,
      source: 'whatsapp',
      urgency: triaged.urgency,
      title: triaged.title,
      summary: triaged.summary,
      contactName: chat.contactName,
      suggestedReply: triaged.suggestedReply,
      actionType: triaged.actionType,
      targetAgent: triaged.targetAgent,
      delegationBrief: triaged.delegationBrief,
      actionPayload: {
        chatName: chat.contactName,
        unreadLabel: chat.unreadLabel,
        isGroup: Boolean(chat.isGroup),
        triageModel: triaged.usedModel
      }
    });

    if (result.created) {
      ingested.push(result.event);
      if (typeof onNewEvent === 'function') {
        onNewEvent(result.event);
      }
    }
  }

  return {scanned: unread.length, created: ingested.length, events: ingested};
}
