const assert = require('node:assert/strict');
const { chromium } = require('playwright');
const { createAccount } = require('./release-accounts.cjs');

async function run() {
  const base = process.env.CHATIFY_URL;
  const mailbox = process.env.MAILPIT_URL;
  assert.ok(base && mailbox, 'Set CHATIFY_URL and MAILPIT_URL');
  const [a, b] = await Promise.all(['a', 'b'].map(label => createAccount(base, mailbox, label)));
  const browser = await chromium.launch(process.env.EDGE ? { channel: 'msedge' } : {});
  try {
    const pages = [];
    for (const account of [a, b]) {
      const ctx = await browser.newContext();
      const page = await ctx.newPage();
      await page.goto(base + '/login');
      await page.locator('[formControlName=username]').fill(account.username);
      await page.locator('[formControlName=password]').fill(account.password);
      await page.locator('button[type=submit]').click();
      await page.waitForURL('**/chat**');
      pages.push(page);
    }
    const res = await fetch(base + '/api/friends/requests/send', {
      method: 'POST', headers: { Authorization: 'Bearer ' + a.token, 'Content-Type': 'application/json' },
      body: JSON.stringify({ receiverId: b.userId, message: 'Demo' })
    });
    assert.equal(res.status, 200, 'send invitation');
    const sent = await res.json();
    const baseline = process.env.EXPECT_BASELINE === '1';
    if (baseline) {
      const received = await (await fetch(base + '/api/friends/requests/received', {headers:{Authorization:'Bearer ' + b.token}})).json();
      const id = received.find(row => row.senderId === a.userId).id;
      console.log('Baseline invitation response ID matches stored ID:', sent.id === id);
      const accepted = await fetch(base + '/api/friends/requests/' + id + '/accept', {method:'PUT',headers:{Authorization:'Bearer ' + b.token,'Content-Type':'application/json'},body:'{}'});
      assert.equal(accepted.status, 200, 'accept invitation: '+(await accepted.text()).replace(/[a-zA-Z0-9_-]{20,}/g,'[redacted]').slice(0,300));
    }
    for (const [index, page] of pages.entries()) {
      const loaded = page.waitForResponse(r => new URL(r.url()).pathname === '/api/friends' && r.request().method() === 'GET');
      await page.goto(base + '/friends');
      const response = await loaded;
      assert.equal(response.status(), 200, 'browser GET friends');
      if (baseline) {
        assert.ok((await response.json()).some(row => row.friendId === [b,a][index].userId));
        await page.waitForTimeout(2000);
        assert.ok(await page.locator('.loading-state').isVisible(), 'baseline spinner still visible after populated 200');
      }
    }
    if (baseline) { console.log('REPRODUCED both Edge sessions: populated GET 200, spinner still visible after 2 s'); return; }
    await pages[1].getByRole('button', {name: /Lời Mời/i}).click();
    await pages[1].locator('.btn-accept').first().click();
    await Promise.all(pages.map((p,i) => p.locator('.friend-username').filter({hasText:[b,a][i].username}).waitFor({timeout:25000})));
    console.log('PASS Mailpit, two browser logins, invitation accepted, both friend lists updated without reloading');
  } finally { await browser.close(); }
}
run().catch(e => { console.error(e.stack); process.exitCode=1; });
