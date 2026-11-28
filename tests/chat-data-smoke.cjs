const path = require('node:path')
const { createRequire } = require('node:module')
const repoRequire = createRequire(path.resolve('chat-client/package.json'))
const SockJS = repoRequire('sockjs-client')
const { Client } = repoRequire('@stomp/stompjs')
const assert = require('node:assert/strict')
const base = 'http://127.0.0.1:28080'
const mailbox = 'http://127.0.0.1:18025'
const suffix = Date.now().toString(36)
const password = 'LocalReviewPassword123'
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms))

async function request(route, method = 'GET', body, token, expected = 200, host = base) {
  const headers = {}
  if (body !== undefined) headers['content-type'] = 'application/json'
  if (token) headers.authorization = 'Bearer ' + token
  const response = await fetch(host + route, {
    method, headers, body: body === undefined ? undefined : JSON.stringify(body),
    redirect: 'manual', signal: AbortSignal.timeout(25000)
  })
  assert.equal(response.status, expected, method + ' ' + route.split('?')[0])
  return response
}

async function register(label) {
  const username = 'review' + label + suffix
  const email = username + '@example.test'
  const registered = await request('/api/auth/register', 'POST', {username, password, email, fullName: 'Review ' + label})
  const registeredData = await registered.json()
  for (let attempt = 0; attempt < 90; attempt++) {
    const inbox = await (await request('/api/v1/search?query=' + encodeURIComponent('to:' + email), 'GET', undefined, undefined, 200, mailbox)).json()
    const item = inbox.messages.find(message => message.To.some(recipient => recipient.Address === email))
    if (!item) { await sleep(350); continue }
    const message = await (await request('/api/v1/message/' + item.ID, 'GET', undefined, undefined, 200, mailbox)).json()
    const link = /http:\/\/127\.0\.0\.1:28080\/api\/auth\/verify\?token=[a-f0-9-]+/i.exec(message.Text)?.[0]
    assert.ok(link, 'verification link in local SMTP')
    const result = await request(link.slice(base.length), 'GET', undefined, undefined, 302)
    assert.equal(result.headers.get('location'), 'http://127.0.0.1:23000/login?verified=true')
    const login = await (await request('/api/auth/login', 'POST', {username, password})).json()
    assert.ok(login.token)
    assert.equal(login.userId, registeredData.userId)
    return login
  }
  throw new Error('local verification email not received')
}


const clients = [];
function socket(token) {
  const client = new Client({
    webSocketFactory: () => new SockJS(base + '/ws'),
    connectHeaders: token ? { Authorization: 'Bearer ' + token } : {},
    reconnectDelay: 0, connectionTimeout: 7000
  });
  clients.push(client);
  return client;
}
function connect(client) {
  const result = new Promise((resolve, reject) => {
    client.onConnect = resolve;
    client.onStompError = () => reject(new Error('STOMP ERROR'));
    client.onWebSocketClose = () => reject(new Error('socket closed'));
  });
  client.activate();
  return result;
}
function inbox(client, destination) {
  const events = [];
  client.subscribe(destination, frame => events.push(JSON.parse(frame.body)));
  return events;
}
function send(client, action, body) {
  client.publish({destination: '/app/' + action, headers: {'content-type': 'application/json'}, body: JSON.stringify(body)});
}
async function until(check, label, timeoutMs = 12000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    const result = await check();
    if (result) return result;
    await sleep(100);
  }
  throw new Error('Timeout: ' + label);
}
const get = async (path, user) => (await request(path, 'GET', undefined, user.token)).json();
const denied = (path, user) => request(path, 'GET', undefined, user.token, 403);
async function upload(user, name, bytes, mime, route = 'upload') {
  const data = new FormData();
  data.append('file', new Blob([bytes], {type: mime}), name);
  const response = await fetch(base + '/api/v1/media/' + route, {
    method: 'POST', headers: {authorization: 'Bearer ' + user.token}, body: data
  });
  assert.equal(response.status, 200);
  return response.json();
}
async function deniedSubscription(user, dest) {
  const client = socket(user.token);
  await connect(client);
  let error = false;
  client.onStompError = () => { error = true; };
  client.subscribe(dest, () => { throw new Error('Unexpected delivery'); });
  await until(() => error, 'SUBSCRIBE denied');
}
async function main() {
  await until(async () => (await fetch(base + '/ws/info').catch(() => null))?.ok &&
    (await fetch(base + '/avatars/readiness').catch(() => null))?.status === 404, 'local services ready', 120000);
  const [a, b, c] = await Promise.all(['a','b','c'].map(register));
  const history = '/messages/' + a.userId + '/' + b.userId;
  assert.deepEqual(await get(history, a), []);
  await request(history, 'GET', undefined, undefined, 401);
  await request(history, 'GET', undefined, 'invalid-local-token', 401);
  console.log('PASS registration, verification, login, 401 and new direct history 200 []');

  for (const token of [undefined, 'invalid-local-token']) await assert.rejects(connect(socket(token)), /STOMP ERROR/);
  const [one, two, three] = [a,b,c].map(u => socket(u.token));
  await Promise.all([one,two,three].map(connect));
  const [eventsA,eventsB,eventsC] = [[one,a],[two,b],[three,c]].map(([client,user]) => inbox(client,'/topic/' + user.userId));
  const group = await (await request('/rooms/group','POST',{groupName:'Access '+suffix,memberIds:[b.userId]},a.token)).json();
  const room = group.chatId;
  const groupHistory = '/messages/' + b.userId + '/' + room;
  const roomUpdates = inbox(two,'/topic/chat/' + room);
  const ownerUpdates = inbox(one,'/topic/chat/' + room);
  const directRoom = [a.userId,b.userId].sort().join('_');
  await sleep(250);
  const post = (client, recipient, data) => send(client,'chat',{recipientId:recipient,type:'TEXT',...data});
  post(one,b.userId,{content:'direct '+suffix});
  const direct = await until(() => eventsB.find(e => e.content === 'direct '+suffix),'direct delivery');
  post(one,room,{content:'group '+suffix});
  const groupMsg = await until(() => eventsB.find(e => e.content === 'group '+suffix),'group delivery');
  assert.equal(direct.senderId,a.userId);
  assert.equal(groupMsg.chatId,room);
  await deniedSubscription(c,'/topic/' + a.userId);
  await deniedSubscription(c,'/topic/chat/' + room);
  post(three,room,{content:'outsider '+suffix});
  await until(() => eventsC.some(e => e.eventType === 'FORBIDDEN'),'group SEND denial');
  assert.ok(!(await get(groupHistory,a)).some(e => e.content === 'outsider '+suffix));
  console.log('PASS STOMP CONNECT, personal and room SUBSCRIBE, A sends/B receives, C SEND denied');

  const calls = inbox(two, '/topic/call/' + b.userId);
  const presence = inbox(two, '/topic/presence/' + b.userId);
  await sleep(150);
  send(one,'typing',{recipientId:room,isTyping:true});
  await until(() => eventsB.some(e => e.isTyping && e.senderId === a.userId && e.recipientId === room),'group typing');
  one.publish({destination:'/app/user.addUser',body:a.userId});
  await until(() => presence.some(e => e.userId === a.userId && e.status === 'ONLINE'),'private peer presence');
  send(one,'call',{recipientId:room,type:'OFFER',data:{},isGroup:true,videoEnabled:false});
  await until(() => calls.some(e => e.isGroup && e.senderId === a.userId && e.recipientId === room),'group signaling');
  console.log('PASS typing, presence and group signaling use the authenticated sender');

  const files = [];
  for (const [target,stored,anchor,historyPath,kind] of [
    [b.userId,directRoom,direct,history,'direct'], [room,room,groupMsg,groupHistory,'group']
  ]) {
    const bytes = Buffer.from('attachment bytes ' + kind + suffix);
    const file = await upload(a,kind+'.txt',bytes,'text/plain');
    const path = new URL(file.url).pathname;
    await denied(path,b);
    post(one,target,{type:'FILE',content:file.url,fileName:file.fileName});
    const attached = await until(() => eventsB.find(e => e.content === file.url),'file delivery');
    files.push(path);
    for (const user of [a,b]) {
      const ref = kind === 'direct' ? (user === a ? b.userId : a.userId) : room;
      const prefix = '/messages/' + ref;
      assert.ok((await get(historyPath,user)).some(m => m.id === anchor.id));
      const matches = await get(prefix+'/search?keyword='+suffix,user);
      assert.ok(matches.some(m => m.id === anchor.id));
      assert.ok(matches.every(m => m.chatId === stored));
      const media = await get(prefix+'/media?types=FILE',user);
      assert.ok(media.some(m => m.id === attached.id));
      assert.ok(media.every(m => m.chatId === stored));
      assert.ok((await get(prefix+'/around/'+anchor.id,user)).some(m => m.id === anchor.id));
      assert.equal((await get('/messages/'+anchor.id+'/read-receipts',user)).messageId,anchor.id);
      const downloaded = await request(path,'GET',undefined,user.token);
      assert.deepEqual(Buffer.from(await downloaded.arrayBuffer()),bytes);
    }
    const prefix = '/messages/' + stored;
    for (const url of [historyPath,prefix+'/search?keyword='+suffix,prefix+'/media',prefix+'/around/'+anchor.id,
          '/messages/'+anchor.id+'/read-receipts',path]) await denied(url,c);
    await request(path,'GET',undefined,undefined,401);
    await request(path,'GET',undefined,undefined,403,'http://127.0.0.1:19000');
    console.log('PASS '+kind+' history/search/media/around/receipts, object bytes, outsider 403, direct MinIO 403');
  }
  await denied('/messages/'+room+'/around/'+direct.id,a);
  await denied('/rooms/'+a.userId,c);
  const members = '/rooms/group/'+room+'/members';
  assert.equal((await get(members,b)).length,2);
  await denied(members,c);
  await request('/messages/mark-read/'+b.userId+'/'+room,'POST',{},b.token);
  assert.ok((await get('/messages/'+groupMsg.id+'/read-receipts',a)).readBy.includes(b.userId));
  send(one,'chat.react',{messageId:groupMsg.id,chatId:room,type:'like'});
  await until(() => roomUpdates.some(e => e.reactions?.some(r => r.type === 'like')),'room subscription positive control');
  await request('/rooms/'+room+'/leave','PUT',{},b.token);
  for (const url of [groupHistory,members,files[1],'/messages/'+groupMsg.id+'/read-receipts',
    '/messages/'+room+'/search?keyword=group','/messages/'+room+'/media','/messages/'+room+'/around/'+groupMsg.id]) await denied(url,b);
  post(one,room,{content:'after leave '+suffix});
  const after = await until(() => eventsA.find(e => e.content === 'after leave '+suffix),'group after leave');
  send(one,'chat.react',{messageId:after.id,chatId:room,type:'like'});
  await until(() => ownerUpdates.some(e => e.id === after.id),'owner sees subsequent room event');
  send(one,'call',{recipientId:room,type:'HANGUP',data:{},isGroup:true});
  post(one,b.userId,{content:'socket still open '+suffix});
  await until(() => eventsB.some(e => e.content === 'socket still open '+suffix),'open socket positive control');
  assert.ok(!calls.some(e => e.type === 'HANGUP'));
  assert.ok(!roomUpdates.some(e => e.id === after.id));
  assert.ok(!eventsB.some(e => e.id === after.id));
  assert.ok(!eventsC.some(e => e.chatId === room));
  console.log('PASS room/anchor mismatch, private room list/members, receipts, live revocation on both subscriptions');

  await request('/rooms/'+room+'/add','PUT',{userIds:[b.userId]},a.token);
  // The old subscription is still attached to this session. Verify both role transitions.
  send(one,'chat.react',{messageId:after.id,chatId:room,type:'again'});
  await until(() => roomUpdates.some(e => e.id === after.id && e.reactions.some(r => r.type === 'again')),'readmitted member');
  await request('/rooms/'+room+'/kick','PUT',{targetUserId:b.userId},a.token);
  const removed = await until(() => eventsB.find(e => e.type === 'MEMBER_REMOVED' && e.roomId === room),'removal notice');
  assert.ok(!removed.room);
  post(one,room,{content:'after kick '+suffix});
  const kicked = await until(() => eventsA.find(e => e.content === 'after kick '+suffix),'owner after kick');
  send(one,'chat.react',{messageId:kicked.id,chatId:room,type:'like'});
  await until(() => ownerUpdates.some(e => e.id === kicked.id),'updated room after kick');
  await denied(files[1],b);
  assert.ok(!roomUpdates.some(e => e.id === kicked.id));
  assert.ok(!eventsB.some(e => e.id === kicked.id));

  const directAttachment = eventsB.find(e => e.type === 'FILE' && e.chatId === directRoom);
  send(two,'chat.revoke',{messageId:directAttachment.id,chatId:directRoom});
  await until(() => eventsB.some(e => e.eventType === 'FORBIDDEN'),'only the sender can revoke');
  send(one,'chat.revoke',{messageId:directAttachment.id,chatId:directRoom});
  await until(() => eventsB.some(e => e.id === directAttachment.id && e.messageStatus === 'REVOKED'),'sender revokes');
  await denied(files[0],b);
  assert.equal((await get(history,b)).find(e => e.id === directAttachment.id).content,null);
  console.log('PASS rejoin, kick with live subscription, sender-only revoke and download revocation');

  const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jVEcAAAAASUVORK5CYII=','base64');
  const avatar = await upload(a,'avatar.png',png,'image/png','avatar');
  const avatarPath = new URL(avatar.url).pathname;
  assert.deepEqual(Buffer.from(await (await request(avatarPath)).arrayBuffer()),png);
  await request('/avatars/'+files[1].split('/').pop(),'GET',undefined,undefined,404);
  console.log('PASS anonymous avatar bytes and separation from chat objects');
  // No messages are sent to these accounts after registering the local-only fixture.
  const registration = {userId:a.userId,token:'local-fixture-'+suffix};
  await request('/api/notifications/token','POST',registration,undefined,401);
  await request('/api/notifications/token','POST',registration,c.token,403);
  await request('/api/notifications/token','POST',registration,a.token);
  await request('/api/notifications/send','POST',{},a.token,404);
  console.log('PASS push token binding and internal-only send route');

}
main().catch(error => {console.error(error); process.exitCode=1;}).finally(async () => {
  await Promise.all(clients.map(client => client.deactivate({force:true})));
});
