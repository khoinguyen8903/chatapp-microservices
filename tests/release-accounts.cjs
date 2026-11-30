const assert = require('node:assert/strict');
const { randomBytes } = require('node:crypto');
const { setTimeout: sleep } = require('node:timers/promises');

async function createAccount(base, mailbox, label) {
  const username = 'demo' + label + randomBytes(6).toString('hex');
  const password = randomBytes(24).toString('base64url');
  const email = username + '@example.test';
  const send = (route, body) => fetch(base + route, {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body)
  });
  const registration = await send('/api/auth/register', { username, password, email, displayName: username });
  assert.equal(registration.status, 200, 'register');
  for (let attempt = 0; attempt < 60; attempt++) {
    const inbox = await (await fetch(mailbox + '/api/v1/search?query=' + encodeURIComponent('to:' + email))).json();
    const item = inbox.messages.find(m => m.To.some(r => r.Address === email));
    if (!item) { await sleep(350); continue; }
    const message = await (await fetch(mailbox + '/api/v1/message/' + item.ID)).json();
    const link = message.Text.match(/https?:\/\/[^\s<>"]+\/api\/auth\/verify\?token=[\da-f-]+/i)?.[0];
    assert.ok(link, 'verification link in captured email');
    assert.equal(new URL(link).origin, base, 'email uses the public origin');
    const verified = await fetch(link, { redirect: 'manual' });
    assert.equal(verified.status, 302);
    assert.equal(new URL(verified.headers.get('location')).searchParams.get('verified'), 'true');
    const login = await send('/api/auth/login', { username, password });
    assert.equal(login.status, 200, 'login after verification');
    return { ...await login.json(), username, password, email };
  }
  throw new Error('Mailpit did not receive the verification email');
}

module.exports = { createAccount };
