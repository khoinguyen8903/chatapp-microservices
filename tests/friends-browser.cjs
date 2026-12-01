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
      page.on('dialog', async dialog => {
        if (dialog.type() === 'prompt') {
          await dialog.accept('Xin chào từ E2E!');
        } else {
          await dialog.accept();
        }
      });
      await page.goto(base + '/login');
      await page.locator('[formControlName=username]').fill(account.username);
      await page.locator('[formControlName=password]').fill(account.password);
      await page.locator('button[type=submit]').click();
      await page.waitForURL('**/chat**');
      pages.push(page);
    }

    const baseline = process.env.EXPECT_BASELINE === '1';
    if (baseline) {
      const res = await fetch(base + '/api/friends/requests/send', {
        method: 'POST',
        headers: { Authorization: 'Bearer ' + a.token, 'Content-Type': 'application/json' },
        body: JSON.stringify({ receiverId: b.userId, message: 'Demo' })
      });
      assert.equal(res.status, 200, 'send invitation');
      const sent = await res.json();
      const received = await (await fetch(base + '/api/friends/requests/received', {
        headers: { Authorization: 'Bearer ' + b.token }
      })).json();
      const id = received.find(row => row.senderId === a.userId).id;
      console.log('Baseline invitation response ID matches stored ID:', sent.id === id);
      const accepted = await fetch(base + '/api/friends/requests/' + id + '/accept', {
        method: 'PUT',
        headers: { Authorization: 'Bearer ' + b.token, 'Content-Type': 'application/json' },
        body: '{}'
      });
      assert.equal(accepted.status, 200, 'accept invitation');
      for (const [index, page] of pages.entries()) {
        const loaded = page.waitForResponse(r => new URL(r.url()).pathname === '/api/friends' && r.request().method() === 'GET');
        await page.goto(base + '/friends');
        const response = await loaded;
        assert.equal(response.status(), 200, 'browser GET friends');
        assert.ok((await response.json()).some(row => row.friendId === [b, a][index].userId));
        await page.waitForTimeout(2000);
        assert.ok(await page.locator('.loading-state').isVisible(), 'baseline spinner still visible after populated 200');
      }
      console.log('REPRODUCED both Edge sessions: populated GET 200, spinner still visible after 2 s');
      return;
    }

    // Open /friends on both browsers
    for (const page of pages) {
      const loaded = page.waitForResponse(r => new URL(r.url()).pathname === '/api/friends' && r.request().method() === 'GET');
      await page.goto(base + '/friends');
      const response = await loaded;
      assert.equal(response.status(), 200, 'browser GET friends');
    }

    // 1. User A searches for User B via the UI "Tìm Bạn" tab and sends friend request from UI!
    await pages[0].locator('.friends-tabs button').filter({ hasText: /Tìm Bạn/i }).click();
    await pages[0].locator('.find-friends-container .search-input').fill(b.username);
    const bCard = pages[0].locator('.find-friends-container .user-card').filter({ hasText: '@' + b.username });
    await bCard.waitFor({ timeout: 15000 });
    await bCard.locator('.btn-request').click();
    await bCard.locator('.btn-request').filter({ hasText: /Đã gửi lời mời/i }).waitFor({ timeout: 10000 });

    // 2. Verify Sent Request card on A shows B's actual username
    await pages[0].locator('.friends-tabs button').filter({ hasText: /Lời Mời/i }).click();
    await pages[0].locator('.request-card.sent .request-username').filter({ hasText: '@' + b.username }).waitFor({ timeout: 10000 });

    // 3. Verify Received Request card on B shows A's actual username, then click Accept!
    await pages[1].locator('.friends-tabs button').filter({ hasText: /Lời Mời/i }).click();
    const incomingCard = pages[1].locator('.request-card').filter({ hasText: '@' + a.username });
    await incomingCard.waitFor({ timeout: 15000 });
    await incomingCard.locator('.btn-accept').click();

    // 4. Switch A back to Friends list and verify both browsers display each other without reloading
    await pages[0].locator('.friends-tabs button').filter({ hasText: /Danh Sách Bạn Bè/i }).click();
    await Promise.all(pages.map((p, i) =>
      p.locator('.friend-username').filter({ hasText: '@' + [b, a][i].username }).waitFor({ timeout: 25000 })
    ));

    // 5. Verify Block -> Blocked Users UI shows real username & valid date -> Unblock works -> Re-friend works!
    await pages[0].locator('.friend-card').filter({ hasText: '@' + b.username }).locator('.btn-block').click();
    await pages[0].locator('.friends-tabs button').filter({ hasText: /Đã Chặn/i }).click();
    const blockedCard = pages[0].locator('.blocked-card').filter({ hasText: '@' + b.username });
    await blockedCard.waitFor({ timeout: 10000 });
    const sinceText = await blockedCard.locator('.blocked-since').innerText();
    assert.ok(!sinceText.includes('Invalid Date'), 'blocked date must be valid: ' + sinceText);

    const unblockRes = pages[0].waitForResponse(r =>
      new URL(r.url()).pathname === `/api/friends/${b.userId}/block` && r.request().method() === 'DELETE'
    );
    await blockedCard.locator('.btn-unblock').click();
    assert.equal((await unblockRes).status(), 204, 'unblock returns 204');

    // Re-send friend request after block/unblock must succeed (no 409 lockout!)
    const resend = await fetch(base + '/api/friends/requests/send', {
      method: 'POST',
      headers: { Authorization: 'Bearer ' + a.token, 'Content-Type': 'application/json' },
      body: JSON.stringify({ receiverId: b.userId, message: 'Re-add after unblock' })
    });
    assert.equal(resend.status, 200, 're-send after block/unblock succeeds');

    console.log('PASS Mailpit, UI search & send, enriched request cards, accept, block/unblock UI, and re-friend!');
  } finally {
    await browser.close();
  }
}

run().catch(e => { console.error(e.stack); process.exitCode = 1; });
