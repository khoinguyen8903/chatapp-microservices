const assert = require('node:assert/strict');
const { execFileSync } = require('node:child_process');
const path = require('node:path');
const { createRequire } = require('node:module');
const repoRequire = createRequire(path.resolve(__dirname, '../chat-client/package.json'));
const SockJS = repoRequire('sockjs-client');
const { Client } = repoRequire('@stomp/stompjs');
const { createAccount } = require('./release-accounts.cjs');

const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));

async function fetchOk(url, options = {}) {
  const response = await fetch(url, { signal: AbortSignal.timeout(25000), ...options });
  assert.equal(response.status, 200, `${options.method || 'GET'} ${url} -> ${response.status}`);
  return response;
}

async function fetchJson(url, options = {}) {
  const response = await fetchOk(url, options);
  return response.json();
}

async function sendChatViaStomp(base, sender, recipientId, content) {
  const client = new Client({
    webSocketFactory: () => new SockJS(base + '/ws'),
    connectHeaders: { Authorization: 'Bearer ' + sender.token },
    reconnectDelay: 0,
    connectionTimeout: 10000,
  });

  await new Promise((resolve, reject) => {
    client.onConnect = resolve;
    client.onStompError = frame => reject(new Error('STOMP error: ' + (frame?.body || 'unknown')));
    client.onWebSocketClose = ev => reject(new Error('WebSocket closed: ' + ev.code));
    client.activate();
  });

  const received = new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error('Timeout waiting for STOMP echo')), 10000);
    client.subscribe('/topic/' + sender.userId, frame => {
      const msg = JSON.parse(frame.body);
      if (msg.content === content) {
        clearTimeout(timer);
        resolve(msg);
      }
    });
  });

  await sleep(250);
  client.publish({
    destination: '/app/chat',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ recipientId, type: 'TEXT', content }),
  });

  await received;
  await client.deactivate();
}

async function run() {
  const base = process.env.CHATIFY_URL || 'http://127.0.0.1:3000';
  const mailbox = process.env.MAILPIT_URL || 'http://127.0.0.1:18025';
  const metricsUrl = process.env.NOTIFICATION_METRICS_URL || 'http://127.0.0.1:18084';
  const container = process.env.NOTIFICATION_CONTAINER;
  assert.ok(container, 'Set NOTIFICATION_CONTAINER to the running notification-service container ID or name');

  const [alice, bob] = await Promise.all([
    createAccount(base, mailbox, 'ka'),
    createAccount(base, mailbox, 'kb'),
  ]);

  const baseline = await fetchJson(`${metricsUrl}/internal/notifications/metrics`);
  console.log('Baseline notification metrics:', JSON.stringify(baseline));

  // Chaos: bring notification-service completely offline
  console.log('Stopping notification-service container:', container);
  execFileSync('docker', ['stop', container], { stdio: 'inherit' });

  try {
    // 1. Send friend request while notification-service is DOWN
    await fetchJson(`${base}/api/friends/requests/send`, {
      method: 'POST',
      headers: { Authorization: 'Bearer ' + alice.token, 'Content-Type': 'application/json' },
      body: JSON.stringify({ receiverId: bob.userId, message: 'Kafka resilience test' }),
    });

    const received = await fetchJson(`${base}/api/friends/requests/received`, {
      headers: { Authorization: 'Bearer ' + bob.token },
    });
    const invite = received.find(row => row.senderId === alice.userId);
    assert.ok(invite, 'Pending friend request should exist');

    // 2. Accept friend request while notification-service is DOWN
    await fetchOk(`${base}/api/friends/requests/${invite.id}/accept`, {
      method: 'PUT',
      headers: { Authorization: 'Bearer ' + bob.token, 'Content-Type': 'application/json' },
      body: JSON.stringify({}),
    });

    // 3. Send chat message via STOMP while notification-service is DOWN
    await sendChatViaStomp(base, alice, bob.userId, 'Kafka offline zero-loss message ' + Date.now());

    // Give friend-service OutboxEventRelay a couple of polling cycles while consumer is down
    await sleep(3000);
  } finally {
    // Recovery: bring notification-service back online even if assertions fail
    console.log('Starting notification-service container:', container);
    execFileSync('docker', ['start', container], { stdio: 'inherit' });
  }

  // Wait for notification-service recovery and verify all 3 buffered Kafka events are processed
  const deadline = Date.now() + 60000;
  let latest = null;
  const expectedProcessed = (baseline.processed || 0) + 3;
  const expectedReqSent = (baseline.byType?.FRIEND_REQUEST_SENT || 0) + 1;
  const expectedReqAcc = (baseline.byType?.FRIEND_REQUEST_ACCEPTED || 0) + 1;
  const expectedChat = (baseline.byType?.CHAT_MESSAGE_CREATED || 0) + 1;

  while (Date.now() < deadline) {
    try {
      const snap = await fetchJson(`${metricsUrl}/internal/notifications/metrics`);
      latest = snap;
      if (
        snap.processed >= expectedProcessed &&
        (snap.byType?.FRIEND_REQUEST_SENT || 0) >= expectedReqSent &&
        (snap.byType?.FRIEND_REQUEST_ACCEPTED || 0) >= expectedReqAcc &&
        (snap.byType?.CHAT_MESSAGE_CREATED || 0) >= expectedChat
      ) {
        break;
      }
    } catch {
      // Container still booting
    }
    await sleep(1000);
  }

  assert.ok(latest, 'notification-service metrics endpoint did not recover in time');
  assert.ok(latest.processed >= expectedProcessed,
    `Expected processed >= ${expectedProcessed}, got ${latest.processed}`);
  assert.ok((latest.byType?.FRIEND_REQUEST_SENT || 0) >= expectedReqSent, 'Missing FRIEND_REQUEST_SENT event');
  assert.ok((latest.byType?.FRIEND_REQUEST_ACCEPTED || 0) >= expectedReqAcc, 'Missing FRIEND_REQUEST_ACCEPTED event');
  assert.ok((latest.byType?.CHAT_MESSAGE_CREATED || 0) >= expectedChat, 'Missing CHAT_MESSAGE_CREATED event');
  assert.equal(latest.dlt, baseline.dlt, 'Expected zero DLT events during normal fault-tolerance recovery');

  console.log('PASS Kafka fault-tolerance smoke test:', JSON.stringify(latest));
}

run().catch(error => {
  console.error(error);
  process.exitCode = 1;
});
