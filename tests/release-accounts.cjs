const assert = require('node:assert/strict');
const { randomBytes } = require('node:crypto');
const { setTimeout: sleep } = require('node:timers/promises');

async function request(url, options) {
  try {
    return await fetch(url, { ...options, signal: AbortSignal.timeout(45000) });
  } catch (error) {
    const { pathname } = new URL(url);
    throw new Error(`${options?.method || 'GET'} ${pathname}: ${error.message}`, { cause: error });
  }
}

async function createAccount(base, mailbox, label) {
  const username = 'demo' + label + randomBytes(6).toString('hex');
  const password = randomBytes(24).toString('base64url');
  const email = username + '@example.test';
  const send = (route, body) => request(base + route, {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body),
  });
  async function mail(path) {
    const response = await request(mailbox + '/api/v1/' + path);
    assert.ok(response.ok, 'Mailpit HTTP ' + response.status);
    return response.json();
  }
  const registration = await send('/api/auth/register', { username, password, email, displayName: username });
  assert.equal(registration.status, 200, 'register');
  for (let attempt = 0; attempt < 60; attempt++) {
    const inbox = await mail('search?query=' + encodeURIComponent('to:' + email));
    const item = inbox.messages?.find(m => m.To.some(r => r.Address === email));
    if (!item) { await sleep(350); continue; }
    const message = await mail('message/' + encodeURIComponent(item.ID));
    const link = message.Text.match(/https?:\/\/[^\s<>"]+\/api\/auth\/verify\?token=[\da-f-]+/i)?.[0];
    assert.ok(link, 'verification link in captured email');
    assert.equal(new URL(link).origin, base, 'email uses the public origin');
    const verified = await request(link, { redirect: 'manual' });
    assert.equal(verified.status, 302);
    assert.equal(new URL(verified.headers.get('location')).searchParams.get('verified'), 'true');
    const login = await send('/api/auth/login', { username, password });
    assert.equal(login.status, 200, 'login after verification');
    return { ...await login.json(), username, password, email };
  }
  throw new Error('Mailpit did not receive the verification email');
}

module.exports = { createAccount };
