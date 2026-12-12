import test from 'node:test';
import assert from 'node:assert/strict';
import {makeServer} from './server.mjs';
import {ProactiveStore} from './proactive-store.mjs';
import {pollWhatsAppOnce} from './watchers/whatsapp-watcher.mjs';

const PAIRING_CODE = '1234567890abcdef1234567890abcdef';
const DEVICE_ID = '11111111-2222-4333-8444-555555555555';

async function startTestServer(opts = {}) {
  let now = opts.initialNow || 1_760_000_000_000;
  const store = new ProactiveStore(':memory:');
  const server = makeServer({
    env: {
      LAB_PAIRING_CODE: PAIRING_CODE,
      PROACTIVE_INGEST_KEY: 'ingest-secret-key-0123456789',
      ...(opts.env || {})
    },
    clock: () => now,
    store,
    actionExecutor: opts.actionExecutor
  });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  const {port} = server.address();
  const baseUrl = `http://127.0.0.1:${port}`;

  const enrollRes = await fetch(`${baseUrl}/auth/enroll`, {
    method: 'POST',
    headers: {
      'Authorization': `Bearer ${PAIRING_CODE}`,
      'Content-Type': 'application/json'
    },
    body: JSON.stringify({deviceId: DEVICE_ID})
  });
  const {deviceToken} = await enrollRes.json();

  return {
    baseUrl,
    deviceToken,
    store,
    advanceMs: delta => { now += delta; },
    close: async () => {
      await new Promise(resolve => server.close(resolve));
      store.close();
    }
  };
}

test('rotas proativas rejeitam acesso sem credencial válida', async () => {
  const ctx = await startTestServer();
  try {
    const r1 = await fetch(`${ctx.baseUrl}/proactive/events`);
    assert.equal(r1.status, 401);
    const r2 = await fetch(`${ctx.baseUrl}/proactive/summary`);
    assert.equal(r2.status, 401);
  } finally {
    await ctx.close();
  }
});

test('ingere evento com triagem heurística, deduplica e lista ordenado por urgência', async () => {
  const ctx = await startTestServer();
  try {
    const h = {
      'Authorization': `Bearer ${ctx.deviceToken}`,
      'Content-Type': 'application/json'
    };

    const rBrief = await fetch(`${ctx.baseUrl}/proactive/events`, {
      method: 'POST',
      headers: h,
      body: JSON.stringify({
        dedupeKey: 'wa:normal:1',
        source: 'whatsapp',
        contactName: 'Cliente Normal',
        rawText: 'Oi Leandro, tudo bem por aí?'
      })
    });
    assert.equal(rBrief.status, 201);

    const rUrgent = await fetch(`${ctx.baseUrl}/proactive/events`, {
      method: 'POST',
      headers: h,
      body: JSON.stringify({
        dedupeKey: 'wa:urgent:1',
        source: 'whatsapp',
        contactName: 'Ciro Fiscal',
        rawText: 'URGENTE: corrigir quadro elétrico até hoje 17h!'
      })
    });
    assert.equal(rUrgent.status, 201);

    // Duplicado deve retornar 200 sem criar outro registro
    const rDup = await fetch(`${ctx.baseUrl}/proactive/events`, {
      method: 'POST',
      headers: h,
      body: JSON.stringify({
        dedupeKey: 'wa:urgent:1',
        source: 'whatsapp',
        contactName: 'Ciro Fiscal',
        rawText: 'URGENTE: corrigir quadro elétrico até hoje 17h!'
      })
    });
    assert.equal(rDup.status, 200);
    const dupJson = await rDup.json();
    assert.equal(dupJson.created, false);

    const listRes = await fetch(`${ctx.baseUrl}/proactive/events?status=PENDING`, {headers: h});
    assert.equal(listRes.status, 200);
    const {events} = await listRes.json();
    assert.equal(events.length, 2);
    assert.equal(events[0].urgency, 'URGENT');
    assert.equal(events[1].urgency, 'BRIEFING');

    const sumRes = await fetch(`${ctx.baseUrl}/proactive/summary`, {headers: h});
    const sum = await sumRes.json();
    assert.equal(sum.totalPending, 2);
    assert.equal(sum.counts.URGENT, 1);
    assert.equal(sum.counts.BRIEFING, 1);
  } finally {
    await ctx.close();
  }
});

test('decisão APPROVE executa ação via executor e gera recibo auditável', async () => {
  const executed = [];
  const ctx = await startTestServer({
    actionExecutor: async (event, replyText) => {
      executed.push({chat: event.contactName, replyText});
      return {status: 'EXECUTED', detail: 'Enviado em teste'};
    }
  });
  try {
    const h = {
      'Authorization': `Bearer ${ctx.deviceToken}`,
      'Content-Type': 'application/json'
    };
    const createRes = await fetch(`${ctx.baseUrl}/proactive/events`, {
      method: 'POST',
      headers: h,
      body: JSON.stringify({
        source: 'whatsapp',
        urgency: 'URGENT',
        title: 'Lead pedindo proposta',
        summary: 'Cliente pediu orçamento de automação WhatsApp.',
        contactName: 'João Empresa X',
        suggestedReply: 'Olá João! Vamos agendar 20 min amanhã?',
        actionType: 'WHATSAPP_REPLY'
      })
    });
    const {event} = await createRes.json();

    const decRes = await fetch(`${ctx.baseUrl}/proactive/events/${event.id}/decision`, {
      method: 'POST',
      headers: h,
      body: JSON.stringify({
        decision: 'APPROVE',
        editedReply: 'Olá João! Pode ser amanhã às 10h?'
      })
    });
    assert.equal(decRes.status, 200);
    const out = await decRes.json();
    assert.equal(out.event.status, 'EXECUTED');
    assert.equal(out.receipt.decision, 'APPROVE');
    assert.equal(out.receipt.executionStatus, 'EXECUTED');
    assert.equal(executed.length, 1);
    assert.equal(executed[0].replyText, 'Olá João! Pode ser amanhã às 10h?');
  } finally {
    await ctx.close();
  }
});

test('SNOOZE oculta evento temporariamente e reativa após expirar', async () => {
  const ctx = await startTestServer();
  try {
    const h = {
      'Authorization': `Bearer ${ctx.deviceToken}`,
      'Content-Type': 'application/json'
    };
    const {event} = await (await fetch(`${ctx.baseUrl}/proactive/events`, {
      method: 'POST',
      headers: h,
      body: JSON.stringify({
        source: 'system',
        urgency: 'BRIEFING',
        title: 'Revisar deploy',
        summary: 'Confirmar saúde do serviço.'
      })
    })).json();

    const snoozeRes = await fetch(`${ctx.baseUrl}/proactive/events/${event.id}/decision`, {
      method: 'POST',
      headers: h,
      body: JSON.stringify({decision: 'SNOOZE', snoozeMinutes: 30})
    });
    assert.equal(snoozeRes.status, 200);

    const beforeWake = await (await fetch(`${ctx.baseUrl}/proactive/events?status=PENDING`, {headers: h})).json();
    assert.equal(beforeWake.events.length, 0);

    ctx.advanceMs(31 * 60 * 1000);
    const afterWake = await (await fetch(`${ctx.baseUrl}/proactive/events?status=PENDING`, {headers: h})).json();
    assert.equal(afterWake.events.length, 1);
    assert.equal(afterWake.events[0].id, event.id);
  } finally {
    await ctx.close();
  }
});

test('whatsapp watcher respeita firewall de contatos ignorados e deduplica', async () => {
  const store = new ProactiveStore(':memory:');
  try {
    const fakeReadChats = async () => [
      {contactName: 'Minha Bebê', preview: 'Oi pai', unreadLabel: '1 não lida', isGroup: false},
      {contactName: 'Lead Empresa Y', preview: 'Quero um orçamento de agentes IA', unreadLabel: '1 não lida', isGroup: false}
    ];
    const r1 = await pollWhatsAppOnce({
      store,
      env: {WA_IGNORE_CHATS: 'Minha Bebê'},
      readChats: fakeReadChats
    });
    assert.equal(r1.scanned, 2);
    assert.equal(r1.created, 1);
    assert.equal(r1.events[0].contactName, 'Lead Empresa Y');
    assert.equal(r1.events[0].urgency, 'URGENT');

    const r2 = await pollWhatsAppOnce({
      store,
      env: {WA_IGNORE_CHATS: 'Minha Bebê'},
      readChats: fakeReadChats
    });
    assert.equal(r2.created, 0);
  } finally {
    store.close();
  }
});

test('triagem roteia demanda técnica para ENGENHARIA e decisão DELEGATE registra recibo', async () => {
  const ctx = await startTestServer();
  try {
    const h = {
      'Authorization': `Bearer ${ctx.deviceToken}`,
      'Content-Type': 'application/json'
    };
    const createRes = await fetch(`${ctx.baseUrl}/proactive/events`, {
      method: 'POST',
      headers: h,
      body: JSON.stringify({
        source: 'github',
        contactName: 'CI android-lab-001',
        rawText: 'Build Android falhou com erro de compilação no PR #42'
      })
    });
    assert.equal(createRes.status, 201);
    const {event} = await createRes.json();
    assert.equal(event.targetAgent, 'ENGENHARIA');
    assert.ok(event.delegationBrief);

    const delegateRes = await fetch(`${ctx.baseUrl}/proactive/events/${event.id}/decision`, {
      method: 'POST',
      headers: h,
      body: JSON.stringify({
        decision: 'DELEGATE',
        targetAgent: 'ENGENHARIA',
        delegationBrief: 'Corrigir erro de compilação no PR #42 e reexecutar CI.'
      })
    });
    assert.equal(delegateRes.status, 200);
    const delegated = await delegateRes.json();
    assert.equal(delegated.event.status, 'DELEGATED');
    assert.equal(delegated.event.targetAgent, 'ENGENHARIA');
    assert.equal(delegated.receipt.executionStatus, 'DELEGATED_QUEUED');
  } finally {
    await ctx.close();
  }
});
