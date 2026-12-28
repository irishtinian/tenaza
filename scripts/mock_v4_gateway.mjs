#!/usr/bin/env node
import http from 'node:http';
import crypto from 'node:crypto';

const PORT = Number(process.env.PORT || 19877);
const TOKEN = process.env.TOKEN || 'tenaza-test-token-2026';

// Minimal RFC 6455 WebSocket frame helpers (zero external deps)
function sendWsText(socket, obj) {
  const payload = Buffer.from(JSON.stringify(obj), 'utf8');
  let header;
  if (payload.length < 126) {
    header = Buffer.from([0x81, payload.length]);
  } else if (payload.length < 65536) {
    header = Buffer.alloc(4);
    header[0] = 0x81;
    header[1] = 126;
    header.writeUInt16BE(payload.length, 2);
  } else {
    header = Buffer.alloc(10);
    header[0] = 0x81;
    header[1] = 127;
    header.writeBigUInt64BE(BigInt(payload.length), 2);
  }
  socket.write(Buffer.concat([header, payload]));
}

function attachWsDecoder(socket, onMessage) {
  let buf = Buffer.alloc(0);
  socket.on('data', (chunk) => {
    buf = Buffer.concat([buf, chunk]);
    while (buf.length >= 2) {
      const b0 = buf[0];
      const b1 = buf[1];
      const opcode = b0 & 0x0f;
      const masked = (b1 & 0x80) !== 0;
      let len = b1 & 0x7f;
      let offset = 2;
      if (len === 126) {
        if (buf.length < 4) return;
        len = buf.readUInt16BE(2);
        offset = 4;
      } else if (len === 127) {
        if (buf.length < 10) return;
        len = Number(buf.readBigUInt64BE(2));
        offset = 10;
      }
      const maskLen = masked ? 4 : 0;
      if (buf.length < offset + maskLen + len) return;
      let data = buf.subarray(offset + maskLen, offset + maskLen + len);
      if (masked) {
        const mask = buf.subarray(offset, offset + 4);
        const out = Buffer.alloc(len);
        for (let i = 0; i < len; i++) out[i] = data[i] ^ mask[i % 4];
        data = out;
      }
      buf = buf.subarray(offset + maskLen + len);
      if (opcode === 0x8) {
        socket.end();
        return;
      }
      if (opcode === 0x9) {
        // Pong
        const pong = Buffer.concat([Buffer.from([0x8a, data.length]), data]);
        socket.write(pong);
        continue;
      }
      if (opcode === 0x1) {
        try {
          onMessage(JSON.parse(data.toString('utf8')));
        } catch (e) {
          console.error('[mock] invalid JSON:', e.message);
        }
      }
    }
  });
}

let pendingApprovals = [
  {
    id: 'appr-e2e-001',
    request: {
      agentId: 'alpha',
      command: 'git push origin master --tags'
    }
  }
];

let cronJobs = [
  {
    id: 'cron-morning',
    agentId: 'alpha',
    name: 'Morning Digest',
    enabled: true,
    schedule: { kind: 'cron', expr: '0 8 * * *' },
    state: { lastRunAtMs: Date.now() - 3600_000, lastStatus: 'ok' }
  },
  {
    id: 'cron-backup',
    agentId: 'beta',
    name: 'Nightly Backup (Disabled)',
    enabled: false,
    schedule: { kind: 'every', everyMs: 86400_000 },
    state: { lastRunAtMs: null, lastStatus: null }
  }
];

let sessionSeq = 1;
const assertions = {
  handshakeV4: false,
  approvalListed: false,
  approvalResolved: false,
  cronListIncludeDisabled: false,
  cronUpdatedWithPatch: false,
  chatStreamed: false,
  arenaSessionsCreated: 0,
  arenaParallelStreamed: 0
};

const server = http.createServer((req, res) => {
  if (req.url === '/assertions') {
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify(assertions, null, 2));
    return;
  }
  res.writeHead(200);
  res.end('ok');
});

server.on('upgrade', (req, socket) => {
  const key = req.headers['sec-websocket-key'];
  const accept = crypto
    .createHash('sha1')
    .update(key + '258EAFA5-E914-47DA-95CA-C5AB0DC85B11')
    .digest('base64');

  socket.write(
    'HTTP/1.1 101 Switching Protocols\r\n' +
      'Upgrade: websocket\r\n' +
      'Connection: Upgrade\r\n' +
      `Sec-WebSocket-Accept: ${accept}\r\n\r\n`
  );

  // Send connect.challenge with ts
  sendWsText(socket, {
    type: 'event',
    event: 'connect.challenge',
    payload: { nonce: 'e2e-nonce-123', ts: Date.now() }
  });

  attachWsDecoder(socket, (frame) => {
    if (frame.type !== 'req') return;
    const { id, method, params = {} } = frame;

    if (method === 'connect') {
      if (params.maxProtocol >= 4 && params.auth?.token === TOKEN) {
        assertions.handshakeV4 = true;
        console.log('[ASSERT] handshakeV4=true');
        sendWsText(socket, {
          type: 'res',
          id,
          ok: true,
          payload: {
            type: 'hello-ok',
            protocol: 4,
            server: { version: '2026.12.18' },
            snapshot: { uptimeMs: 125_000 },
            policy: { tickIntervalMs: 30_000 },
            auth: {
              role: 'operator',
              scopes: ['operator.admin', 'operator.read', 'operator.write', 'operator.approvals', 'operator.cron']
            }
          }
        });
      } else {
        sendWsText(socket, {
          type: 'res',
          id,
          ok: false,
          error: { code: 'UNAUTHORIZED', message: 'Invalid token or protocol' }
        });
      }
      return;
    }

    if (method === 'health') {
      sendWsText(socket, {
        type: 'res',
        id,
        ok: true,
        payload: {
          ok: true,
          uptimeMs: 125_000,
          channels: {
            telegram: { configured: true, running: true, probe: { bot: { username: 'tenaza_bot' } } }
          }
        }
      });
      return;
    }

    if (method === 'agents.list') {
      sendWsText(socket, {
        type: 'res',
        id,
        ok: true,
        payload: {
          agents: [
            { id: 'alpha', name: 'Alpha', identity: { name: 'Alpha', emoji: '🤖' }, model: { primary: 'openai/gpt-6.2-sol' } },
            { id: 'beta', name: 'Beta', identity: { name: 'Beta', emoji: '⚡' }, model: { primary: 'google/gemini-4-neon' } }
          ]
        }
      });
      return;
    }

    if (method === 'config.get') {
      sendWsText(socket, {
        type: 'res',
        id,
        ok: true,
        payload: {
          config: {
            agents: {
              entries: {
                alpha: { name: 'Alpha', identity: { name: 'Alpha', emoji: '🤖' }, model: { primary: 'openai/gpt-6.2-sol' } },
                beta: { name: 'Beta', identity: { name: 'Beta', emoji: '⚡' }, model: { primary: 'google/gemini-4-neon' } }
              }
            }
          }
        }
      });
      return;
    }

    if (method === 'sessions.list') {
      sendWsText(socket, {
        type: 'res',
        id,
        ok: true,
        payload: {
          sessions: [
            { key: 'agent:alpha:main', agentId: 'alpha', totalTokens: 12450, estimatedCostUsd: 0.18 },
            { key: 'agent:beta:main', agentId: 'beta', totalTokens: 8200, estimatedCostUsd: 0.09 }
          ]
        }
      });
      return;
    }

    if (method === 'exec.approval.list') {
      assertions.approvalListed = true;
      sendWsText(socket, {
        type: 'res',
        id,
        ok: true,
        payload: { approvals: pendingApprovals }
      });
      return;
    }

    if (method === 'exec.approval.resolve') {
      if (params.id === 'appr-e2e-001' && (params.decision === 'allow-once' || params.decision === 'deny')) {
        assertions.approvalResolved = true;
        console.log(`[ASSERT] approvalResolved=true decision=${params.decision}`);
        pendingApprovals = pendingApprovals.filter((a) => a.id !== params.id);
        sendWsText(socket, { type: 'res', id, ok: true, payload: { id: params.id, decision: params.decision } });
        sendWsText(socket, {
          type: 'event',
          event: 'exec.approval.resolved',
          payload: { id: params.id, decision: params.decision }
        });
      } else {
        sendWsText(socket, { type: 'res', id, ok: false, error: { code: 'INVALID_REQUEST', message: 'Bad approval resolve params' } });
      }
      return;
    }

    if (method === 'cron.list') {
      if (params.includeDisabled === true) {
        assertions.cronListIncludeDisabled = true;
      }
      sendWsText(socket, { type: 'res', id, ok: true, payload: { jobs: cronJobs } });
      return;
    }

    if (method === 'cron.update') {
      const target = cronJobs.find((j) => j.id === params.id);
      if (target && params.patch && typeof params.patch.enabled === 'boolean') {
        target.enabled = params.patch.enabled;
        assertions.cronUpdatedWithPatch = true;
        console.log(`[ASSERT] cronUpdatedWithPatch=true id=${params.id} enabled=${target.enabled}`);
        sendWsText(socket, { type: 'res', id, ok: true, payload: { job: target } });
      } else {
        sendWsText(socket, { type: 'res', id, ok: false, error: { code: 'INVALID_REQUEST', message: 'Missing patch.enabled' } });
      }
      return;
    }

    if (method === 'sessions.create') {
      const agentId = params.agentId || 'alpha';
      const key = `agent:${agentId}:e2e-${sessionSeq++}`;
      if (sessionSeq > 2) assertions.arenaSessionsCreated++;
      sendWsText(socket, { type: 'res', id, ok: true, payload: { key } });
      return;
    }

    if (method === 'chat.history') {
      sendWsText(socket, { type: 'res', id, ok: true, payload: { messages: [] } });
      return;
    }

    if (method === 'chat.send') {
      const { sessionKey, message } = params;
      const runId = `run-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`;
      sendWsText(socket, { type: 'res', id, ok: true, payload: { runId } });

      const isBeta = String(sessionKey).includes(':beta:');
      const part1 = isBeta ? 'Beta agrees: ' : 'Alpha says: ';
      const part2 = `received "${message}" via protocol v4 streaming!`;

      setTimeout(() => {
        // Protocol v4 frame 1: snapshot with thinking + text
        sendWsText(socket, {
          type: 'event',
          event: 'chat',
          payload: {
            runId,
            sessionKey,
            state: 'delta',
            deltaText: part1,
            message: {
              role: 'assistant',
              content: [
                { type: 'thinking', thinking: 'Checking response...' },
                { type: 'text', text: part1 }
              ]
            }
          }
        });
      }, 150);

      setTimeout(() => {
        // Protocol v4 frame 2: incremental deltaText only
        sendWsText(socket, {
          type: 'event',
          event: 'chat',
          payload: { runId, sessionKey, state: 'delta', deltaText: part2 }
        });
      }, 350);

      setTimeout(() => {
        sendWsText(socket, {
          type: 'event',
          event: 'chat',
          payload: {
            runId,
            sessionKey,
            state: 'final',
            message: { role: 'assistant', content: [{ type: 'text', text: part1 + part2 }] }
          }
        });
        if (sessionSeq <= 2) {
          assertions.chatStreamed = true;
        } else {
          assertions.arenaParallelStreamed++;
        }
        console.log(`[ASSERT] streamed sessionKey=${sessionKey}`);
      }, 550);
      return;
    }

    sendWsText(socket, { type: 'res', id, ok: true, payload: {} });
  });
});

server.listen(PORT, '127.0.0.1', () => {
  console.log(`[mock-v4-gateway] listening on ws://127.0.0.1:${PORT}`);
});
