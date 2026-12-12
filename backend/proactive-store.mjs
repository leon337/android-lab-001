import {DatabaseSync} from 'node:sqlite';
import {randomUUID} from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';

const VALID_URGENCIES = new Set(['SILENT', 'BRIEFING', 'URGENT']);
const VALID_STATUSES = new Set(['PENDING', 'APPROVED', 'DELEGATED', 'EXECUTED', 'FAILED', 'SNOOZED', 'DISMISSED']);
const VALID_DECISIONS = new Set(['APPROVE', 'DELEGATE', 'SNOOZE', 'DISMISS']);
const VALID_AGENTS = new Set(['ORQUESTRADOR', 'COMUNICACAO', 'ENGENHARIA', 'NAVEGADOR', 'PESQUISA']);

export class ProactiveStore {
  constructor(dbPath = ':memory:') {
    if (dbPath !== ':memory:') {
      fs.mkdirSync(path.dirname(dbPath), {recursive: true});
    }
    this.db = new DatabaseSync(dbPath);
    this.db.exec('PRAGMA journal_mode = WAL;');
    this.db.exec(`
      CREATE TABLE IF NOT EXISTS proactive_events (
        id TEXT PRIMARY KEY,
        dedupe_key TEXT UNIQUE,
        source TEXT NOT NULL,
        urgency TEXT NOT NULL,
        title TEXT NOT NULL,
        summary TEXT NOT NULL,
        contact_name TEXT,
        suggested_reply TEXT,
        action_type TEXT NOT NULL DEFAULT 'NONE',
        action_payload_json TEXT,
        target_agent TEXT NOT NULL DEFAULT 'ORQUESTRADOR',
        delegation_brief TEXT,
        status TEXT NOT NULL DEFAULT 'PENDING',
        snooze_until_ms INTEGER,
        created_at_ms INTEGER NOT NULL,
        updated_at_ms INTEGER NOT NULL
      );

      CREATE INDEX IF NOT EXISTS idx_proactive_status_updated
        ON proactive_events (status, updated_at_ms DESC);

      CREATE TABLE IF NOT EXISTS event_receipts (
        id TEXT PRIMARY KEY,
        event_id TEXT NOT NULL,
        device_id TEXT NOT NULL,
        decision TEXT NOT NULL,
        edited_reply TEXT,
        execution_status TEXT NOT NULL,
        execution_detail TEXT,
        created_at_ms INTEGER NOT NULL
      );
    `);
    this._ensureColumns();
  }

  _ensureColumns() {
    const cols = new Set(
      this.db.prepare('PRAGMA table_info(proactive_events)').all().map(c => c.name)
    );
    if (!cols.has('target_agent')) {
      this.db.exec("ALTER TABLE proactive_events ADD COLUMN target_agent TEXT NOT NULL DEFAULT 'ORQUESTRADOR';");
    }
    if (!cols.has('delegation_brief')) {
      this.db.exec('ALTER TABLE proactive_events ADD COLUMN delegation_brief TEXT;');
    }
  }

  _hydrate(row) {
    if (!row) return null;
    let actionPayload = null;
    if (row.action_payload_json) {
      try { actionPayload = JSON.parse(row.action_payload_json); } catch { actionPayload = null; }
    }
    return {
      id: row.id,
      dedupeKey: row.dedupe_key,
      source: row.source,
      urgency: row.urgency,
      title: row.title,
      summary: row.summary,
      contactName: row.contact_name || null,
      suggestedReply: row.suggested_reply || null,
      actionType: row.action_type,
      actionPayload,
      targetAgent: row.target_agent || 'ORQUESTRADOR',
      delegationBrief: row.delegation_brief || null,
      status: row.status,
      snoozeUntilMs: row.snooze_until_ms ?? null,
      createdAtMs: row.created_at_ms,
      updatedAtMs: row.updated_at_ms
    };
  }

  _wakeExpiredSnoozes(nowMs) {
    this.db.prepare(`
      UPDATE proactive_events
      SET status = 'PENDING', snooze_until_ms = NULL, updated_at_ms = ?
      WHERE status = 'SNOOZED' AND snooze_until_ms IS NOT NULL AND snooze_until_ms <= ?
    `).run(nowMs, nowMs);
  }

  createEvent(input, nowMs = Date.now()) {
    const source = String(input.source || 'system').trim().slice(0, 40);
    const urgency = VALID_URGENCIES.has(input.urgency) ? input.urgency : 'BRIEFING';
    const title = String(input.title || '').trim().slice(0, 140);
    const summary = String(input.summary || '').trim().slice(0, 1000);
    if (!title || !summary) {
      throw new Error('TITLE_AND_SUMMARY_REQUIRED');
    }
    const dedupeKey = input.dedupeKey ? String(input.dedupeKey).trim().slice(0, 200) : null;
    if (dedupeKey) {
      const existing = this.db.prepare('SELECT * FROM proactive_events WHERE dedupe_key = ?').get(dedupeKey);
      if (existing) {
        return {created: false, event: this._hydrate(existing)};
      }
    }

    const id = randomUUID();
    const contactName = input.contactName ? String(input.contactName).trim().slice(0, 120) : null;
    const suggestedReply = input.suggestedReply ? String(input.suggestedReply).trim().slice(0, 1500) : null;
    const actionType = String(input.actionType || 'NONE').trim().slice(0, 40);
    const actionPayloadJson = input.actionPayload ? JSON.stringify(input.actionPayload) : null;
    const rawAgent = String(input.targetAgent || 'ORQUESTRADOR').trim().toUpperCase();
    const targetAgent = VALID_AGENTS.has(rawAgent) ? rawAgent : 'ORQUESTRADOR';
    const delegationBrief = input.delegationBrief ? String(input.delegationBrief).trim().slice(0, 600) : null;

    this.db.prepare(`
      INSERT INTO proactive_events (
        id, dedupe_key, source, urgency, title, summary,
        contact_name, suggested_reply, action_type, action_payload_json,
        target_agent, delegation_brief,
        status, snooze_until_ms, created_at_ms, updated_at_ms
      ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', NULL, ?, ?)
    `).run(
      id, dedupeKey, source, urgency, title, summary,
      contactName, suggestedReply, actionType, actionPayloadJson,
      targetAgent, delegationBrief,
      nowMs, nowMs
    );

    const row = this.db.prepare('SELECT * FROM proactive_events WHERE id = ?').get(id);
    return {created: true, event: this._hydrate(row)};
  }

  getEvent(id, nowMs = Date.now()) {
    this._wakeExpiredSnoozes(nowMs);
    const row = this.db.prepare('SELECT * FROM proactive_events WHERE id = ?').get(id);
    return this._hydrate(row);
  }

  listEvents({status = 'PENDING', urgency = null, sinceMs = 0, limit = 50} = {}, nowMs = Date.now()) {
    this._wakeExpiredSnoozes(nowMs);
    const clauses = [];
    const params = [];

    if (status && status !== 'ALL') {
      if (!VALID_STATUSES.has(status)) throw new Error('INVALID_STATUS');
      clauses.push('status = ?');
      params.push(status);
    }
    if (urgency && urgency !== 'ALL') {
      if (!VALID_URGENCIES.has(urgency)) throw new Error('INVALID_URGENCY');
      clauses.push('urgency = ?');
      params.push(urgency);
    }
    if (Number.isFinite(sinceMs) && sinceMs > 0) {
      clauses.push('updated_at_ms > ?');
      params.push(Math.floor(sinceMs));
    }

    const cappedLimit = Math.max(1, Math.min(100, Number(limit) || 50));
    const where = clauses.length ? `WHERE ${clauses.join(' AND ')}` : '';
    const sql = `
      SELECT * FROM proactive_events
      ${where}
      ORDER BY
        CASE urgency WHEN 'URGENT' THEN 0 WHEN 'BRIEFING' THEN 1 ELSE 2 END ASC,
        updated_at_ms DESC
      LIMIT ?
    `;
    const rows = this.db.prepare(sql).all(...params, cappedLimit);
    return rows.map(r => this._hydrate(r));
  }

  recordDecision({
    eventId,
    deviceId,
    decision,
    editedReply = null,
    targetAgent = null,
    delegationBrief = null,
    snoozeMinutes = 60,
    executionStatus = 'NOT_APPLICABLE',
    executionDetail = null
  }, nowMs = Date.now()) {
    if (!VALID_DECISIONS.has(decision)) {
      throw new Error('INVALID_DECISION');
    }
    const existing = this.getEvent(eventId, nowMs);
    if (!existing) {
      return null;
    }

    let nextStatus = existing.status;
    let snoozeUntilMs = null;
    let finalReply = editedReply !== null && editedReply !== undefined
      ? String(editedReply).trim().slice(0, 1500)
      : (existing.suggestedReply ?? null);
    const requestedAgent = targetAgent ? String(targetAgent).trim().toUpperCase() : null;
    const finalAgent = (requestedAgent && VALID_AGENTS.has(requestedAgent)
      ? requestedAgent
      : existing.targetAgent) || 'ORQUESTRADOR';
    const finalBrief = delegationBrief !== null && delegationBrief !== undefined
      ? String(delegationBrief).trim().slice(0, 600)
      : (existing.delegationBrief ?? null);

    if (decision === 'DISMISS') {
      nextStatus = 'DISMISSED';
    } else if (decision === 'SNOOZE') {
      const mins = Math.max(5, Math.min(24 * 60, Number(snoozeMinutes) || 60));
      nextStatus = 'SNOOZED';
      snoozeUntilMs = nowMs + mins * 60 * 1000;
    } else if (decision === 'DELEGATE') {
      nextStatus = 'DELEGATED';
    } else if (decision === 'APPROVE') {
      if (executionStatus === 'EXECUTED') {
        nextStatus = 'EXECUTED';
      } else if (executionStatus === 'FAILED') {
        nextStatus = 'FAILED';
      } else {
        nextStatus = 'APPROVED';
      }
    }

    this.db.prepare(`
      UPDATE proactive_events
      SET status = ?, suggested_reply = ?, target_agent = ?, delegation_brief = ?, snooze_until_ms = ?, updated_at_ms = ?
      WHERE id = ?
    `).run(nextStatus, finalReply, finalAgent, finalBrief, snoozeUntilMs, nowMs, eventId);

    const receiptId = randomUUID();
    this.db.prepare(`
      INSERT INTO event_receipts (
        id, event_id, device_id, decision, edited_reply,
        execution_status, execution_detail, created_at_ms
      ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
    `).run(
      receiptId, eventId, String(deviceId || 'unknown'), decision,
      finalReply, executionStatus,
      executionDetail ? String(executionDetail).slice(0, 500) : null,
      nowMs
    );

    return {
      event: this.getEvent(eventId, nowMs),
      receipt: {
        id: receiptId,
        eventId,
        deviceId: String(deviceId || 'unknown'),
        decision,
        executionStatus,
        executionDetail: executionDetail || null,
        createdAtMs: nowMs
      }
    };
  }

  getBriefingSummary(nowMs = Date.now()) {
    this._wakeExpiredSnoozes(nowMs);
    const pending = this.listEvents({status: 'PENDING', limit: 100}, nowMs);
    const counts = {URGENT: 0, BRIEFING: 0, SILENT: 0};
    for (const ev of pending) {
      if (counts[ev.urgency] !== undefined) counts[ev.urgency]++;
    }
    return {
      generatedAtMs: nowMs,
      totalPending: pending.length,
      counts,
      urgentItems: pending.filter(e => e.urgency === 'URGENT').slice(0, 10),
      briefingItems: pending.filter(e => e.urgency === 'BRIEFING').slice(0, 10)
    };
  }

  close() {
    this.db.close();
  }
}
