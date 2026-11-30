const assert = require('node:assert/strict');
const fs = require('node:fs/promises');
const { chromium } = require('playwright');
const { createAccount } = require('./release-accounts.cjs');

const base = process.env.CHATIFY_URL;
const mailbox = process.env.MAILPIT_URL;

async function swaggerGet(page, template, path, parameter, expected) {
  const operation = page.locator('.opblock-get').filter({ has: page.locator('[data-path="' + template + '"]') });
  await operation.locator('.opblock-summary-control').click();
  await operation.getByRole('button', { name: 'Try it out' }).click();
  if (parameter) await operation.locator('tr[data-param-name] input').fill(parameter);
  const response = page.waitForResponse(r => r.url() === base + path && r.request().method() === 'GET');
  await operation.getByRole('button', { name: 'Execute', exact: true }).click();
  const result = await response;
  assert.equal(result.status(), expected);
  console.log('Swagger GET', template, expected);
  return result;
}

async function problems(a) {
  const json = { 'content-type': 'application/json' };
  for (const [path, options, status] of [
    ['/api/auth/register', { method: 'POST', headers: json, body: '{}' }, 400],
    ['/api/auth/me', {}, 401],
    ['/avatars/missing-demo-object', {}, 404],
    ['/api/auth/register', { method: 'POST', headers: json, body: JSON.stringify({
      username: a.username, password: a.password, email: a.email }) }, 409]
  ]) {
    const res = await fetch(base + path, options);
    assert.equal(res.status, status);
    assert.match(res.headers.get('content-type') || '', /application\/problem\+json/);
    assert.equal((await res.json()).status, status);
    console.log('Problem Details', path, status);
  }
}

async function run() {
  assert.ok(base && mailbox);
  const [a,b,c] = await Promise.all(['a','b','c'].map(k => createAccount(base, mailbox, k)));
  const name = 'Demo ' + a.username;
  const room = await fetch(base + '/rooms/group', { method:'POST',
    headers: { Authorization:'Bearer ' + a.token, 'Content-Type':'application/json' },
    body: JSON.stringify({ groupName:name, memberIds:[b.userId] }) });
  assert.equal(room.status, 200);
  const browser = await chromium.launch(process.env.EDGE ? { channel:'msedge' } : {});
  try {
    const pages = await Promise.all([a,b].map(async user => {
      const page = await browser.newPage();
      const connected = page.waitForEvent('console', { predicate: msg => msg.text().includes('Connected to STOMP') });
      await page.goto(base + '/login');
      await page.locator('[formControlName=username]').fill(user.username);
      await page.locator('[formControlName=password]').fill(user.password);
      await page.locator('button[type=submit]').click();
      await page.waitForURL('**/chat**');
      await page.locator('h3.conversation-name:visible').filter({hasText:name}).first().click();
      await connected;
      return page;
    }));
    const [left,right] = pages.map(p => p.locator('.desktop-layout .chat-window'));
    const text = 'Hello ' + a.username;
    const input = left.getByPlaceholder('Type a message...');
    await input.fill(text);
    await left.getByRole('button', { name:'Send message' }).click();
    await right.getByText(text,{exact:true}).waitFor();
    await pages[1].reload();
    await pages[1].locator('h3.conversation-name:visible').filter({hasText:name}).first().click();
    await right.getByText(text,{exact:true}).waitFor();
    const bytes = Buffer.from([0,255,1,2,3,13,10]);
    await left.locator('input[type=file]').setInputFiles({name:'mentor-demo.bin',mimeType:'application/octet-stream',buffer:bytes});
    const downloaded = pages[1].waitForEvent('download');
    await right.locator('.attachment-file').click();
    assert.deepEqual(await fs.readFile(await (await downloaded).path()), bytes);
    console.log('PASS two Edge contexts, realtime, reload, seven exact downloaded bytes');

    await problems(a);
    const swagger = await browser.newPage();
    await swagger.goto(base + '/swagger-ui.html');
    await swaggerGet(swagger, '/api/auth/check/{username}', '/api/auth/check/'+a.username, a.username, 200);
    async function authorize(token) {
      await swagger.locator('.auth-wrapper button').click();
      await swagger.locator('.auth-container input').fill(token);
      await swagger.locator('.auth-container button.authorize').click();
      await swagger.locator('.auth-btn-wrapper .btn-done').click();
    }
    await authorize(a.token);
    const me = await swaggerGet(swagger, '/api/auth/me', '/api/auth/me', null, 200);
    assert.equal((await me.json()).userId, a.userId);
    await swagger.goto('about:blank');
    await swagger.goto(base + '/swagger-ui.html');
    // Reload the selected definition to start a distinct outsider session.
    await swagger.locator('.topbar select').selectOption({label:'chat'});
    // Swagger resets authorization when switching definitions in this new page.
    await swagger.locator('[data-path="/rooms/{userId}"]').waitFor();
    await authorize(c.token);
    const denied = await swaggerGet(swagger, '/rooms/{userId}', '/rooms/'+a.userId, a.userId, 403);
    assert.match(denied.headers()['content-type'], /application\/problem\+json/);
    assert.equal((await denied.json()).status, 403);
    if (process.env.DEMO_ACCOUNTS_FILE) {
      await fs.writeFile(process.env.DEMO_ACCOUNTS_FILE, JSON.stringify({base,room:name,
        accounts:[a,b,c].map(({username,password,userId})=>({username,password,userId}))},null,2),
        {flag:'wx',mode:0o600});
    }
  } finally { await browser.close(); }
}

run().catch(e => { console.error(e.message); process.exitCode=1; });

