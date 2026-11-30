const assert = require('node:assert/strict');
const { createAccount } = require('./release-accounts.cjs');
async function run() {
  const base = process.env.CHATIFY_URL;
  const accounts = await Promise.all(['a','b','c','d'].map(n => createAccount(base, process.env.MAILPIT_URL, n)));
  const [owner, ...peers] = accounts;
  const call = async (u, path, method='GET', body) => {
    const r = await fetch(base + path, {method, headers:{Authorization:'Bearer '+u.token,'Content-Type':'application/json'},body:body&&JSON.stringify(body)});
    assert.equal(r.status,200,method+' '+path); return r;
  };
  for (const peer of peers) {
    await call(owner, '/api/friends/requests/send', 'POST', {receiverId:peer.userId});
    const [invite] = await (await call(peer,'/api/friends/requests/received')).json();
    await call(peer,'/api/friends/requests/'+invite.id+'/accept','PUT',{});
  }
  await new Promise(resolve => setTimeout(resolve, 2200));
  const start = new Date().toISOString();
  const response = await call(owner, '/api/friends');
  const serverSecond = response.headers.get('date');
  const list = await response.json();
  const end = new Date().toISOString();
  assert.deepEqual(list.map(f=>f.friendId).sort(),peers.map(p=>p.userId).sort());
  await new Promise(resolve => setTimeout(resolve, 2200));
  const recommendations = await (await call(owner, '/api/friends/recommendations')).json();
  assert.ok(Array.isArray(recommendations));
  console.log(JSON.stringify({start,end,serverSecond,friends:list.length,recommendations:recommendations.length}));
}
run().catch(e=>{console.error(e.message);process.exitCode=1;});
