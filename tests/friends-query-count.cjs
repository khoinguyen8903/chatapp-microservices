const assert = require('node:assert/strict');
const { execFileSync } = require('node:child_process');
const { createAccount } = require('./release-accounts.cjs');

async function run() {
  const base = process.env.CHATIFY_URL;
  const mailbox = process.env.MAILPIT_URL;
  const container = process.env.FRIEND_SQL_LOG_CONTAINER;
  assert.ok(base && mailbox && container, 'Set CHATIFY_URL, MAILPIT_URL and FRIEND_SQL_LOG_CONTAINER');
  const [owner, candidate, ...peers] = await Promise.all(
    ['a', 'b', 'c', 'd', 'e'].map(label => createAccount(base, mailbox, label))
  );

  async function call(user, path, method = 'GET', body) {
    const response = await fetch(base + path, {
      method,
      headers: { Authorization: 'Bearer ' + user.token, 'Content-Type': 'application/json' },
      body: body && JSON.stringify(body),
      signal: AbortSignal.timeout(45000),
    });
    assert.equal(response.status, 200, method + ' ' + path);
    return response;
  }

  async function makeFriends(sender, receiver) {
    await call(sender, '/api/friends/requests/send', 'POST', { receiverId: receiver.userId });
    const pending = await (await call(receiver, '/api/friends/requests/received')).json();
    const invite = pending.find(row => row.senderId === sender.userId);
    assert.ok(invite, 'invitation from fixture account');
    await call(receiver, '/api/friends/requests/' + invite.id + '/accept', 'PUT', {});
  }

  function selectCount() {
    const log = execFileSync('docker', ['logs', container], {
      encoding: 'utf8',
      maxBuffer: 10 * 1024 * 1024,
      stdio: ['ignore', 'pipe', 'pipe'],
    });
    return (log.match(/^Hibernate:\s*select\b/gim) || []).length;
  }

  for (const peer of peers) await makeFriends(owner, peer);
  await makeFriends(peers[0], candidate);
  const beforeList = selectCount();
  const list = await (await call(owner, '/api/friends')).json();
  const beforeRecommendations = selectCount();
  const recommendations = await (await call(owner, '/api/friends/recommendations')).json();
  const afterRecommendations = selectCount();

  assert.deepEqual(list.map(row => row.friendId).sort(), peers.map(peer => peer.userId).sort());
  assert.ok(recommendations.some(row => row.user.id === candidate.userId));
  const friendQueries = beforeRecommendations - beforeList;
  const recommendationQueries = afterRecommendations - beforeRecommendations;
  assert.equal(friendQueries, 1, 'friend list SELECT count (set VERIFY_FRIEND_SQL=true before starting Compose)');
  assert.ok(recommendationQueries > 0 && recommendationQueries <= 5,
    'expected one to five recommendation SELECTs, got ' + recommendationQueries);
  console.log(JSON.stringify({ friends: list.length, friendQueries, recommendationQueries }));
}

run().catch(error => { console.error(error.message); process.exitCode = 1; });
