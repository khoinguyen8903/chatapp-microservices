import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { Router } from '@angular/router';
import { EMPTY, NEVER, of, Subject } from 'rxjs';
import { vi } from 'vitest';
import { ChatFacade } from './chat.facade';
import { ChatMessage, ChatRoom, MessageStatus, MessageType } from '../../models/chat.models';
import { AuthService } from '../../services/auth.service';
import { ChatService } from '../../services/chat.service';
import { UserService } from '../../services/user.service';
import { WebRTCService } from '../../services/webrtc.service';
import { NotificationService } from '../../services/notification.service';

describe('chat session updates', () => {
  const room = { chatId: 'direct', senderId: 'me', recipientId: 'peer', isGroup: false } as ChatRoom;
  let rooms: Subject<ChatRoom[]>;
  let receipts: Subject<{ contactId: string; status: MessageStatus }>;
  let groups: Subject<{ eventType: string; roomId: string }>;
  let presence: Subject<{ userId: string; status: string }>;
  let facade: ChatFacade;

  beforeEach(() => {
    rooms = new Subject();
    groups = new Subject();
    presence = new Subject();
    receipts = new Subject();
    TestBed.configureTestingModule({ providers: [
      { provide: Router, useValue: {} },
      { provide: AuthService, useValue: { getCurrentUser: () => ({ id: 'me' }), currentUser$: EMPTY,
          getUserById: () => of({ username: 'peer' }) } },
      { provide: UserService, useValue: { getCurrentUserProfile: () => EMPTY } },
      { provide: NotificationService, useValue: { setActiveRoom: vi.fn() } },
      { provide: WebRTCService, useValue: { partnerId: signal(null), localStream$: EMPTY,
          remoteStream$: EMPTY, isVideoCall$: EMPTY } },
      { provide: ChatService, useValue: { connect: vi.fn(), setActiveChat: vi.fn(), onConnected: EMPTY,
          onMessage: () => EMPTY, onTyping: () => EMPTY, onStatusUpdate: () => presence,
          onMessageStatusChange: () => receipts, onGroupEvent: () => groups,
          onMessageUpdate: () => EMPTY, onChatRoomPreviewUpdate: () => EMPTY, getChatRooms: () => rooms,
          getUserStatus: () => EMPTY, markAsRead: vi.fn(), markAsReadHTTP: () => EMPTY,
          getChatMessages: () => NEVER } }
    ] });
    facade = TestBed.inject(ChatFacade);
    facade.init();
  });

  afterEach(() => facade.cleanup());

  it('keeps one draft during a room refresh and promotes it when the room exists', () => {
    facade.openPrivateSession('peer', 'Peer');
    rooms.next([]);
    facade.openPrivateSession('peer', 'Peer');
    expect(facade.sessions().length).toBe(1);
    expect(facade.selectedSession()?.isTemporary).toBe(true);
    rooms.next([room]);
    expect(facade.sessions().length).toBe(1);
    expect(facade.selectedSession()?.id).toBe('peer');
    expect(facade.selectedSession()?.isTemporary).toBeFalsy();
  });

  it('applies consecutive seen receipts to successive outgoing messages', () => {
    facade.openPrivateSession('peer', 'Peer');
    for (const id of ['first', 'second']) {
      const msg: ChatMessage = { id, senderId: 'me', recipientId: 'peer', content: id,
        type: MessageType.TEXT, timestamp: new Date(), status: MessageStatus.SENT };
      facade.messages.update(messages => [...messages, msg]);
      receipts.next({ contactId: 'peer', status: MessageStatus.SEEN });
      expect(facade.messages().at(-1)?.status).toBe(MessageStatus.SEEN);
    }
  });

  it('keeps websocket presence in the sidebar across room reloads', () => {
    presence.next({ userId: 'peer', status: 'ONLINE' });
    rooms.next([room]);
    expect(facade.sessions()[0].status).toBe('ONLINE');
    presence.next({ userId: 'peer', status: 'OFFLINE' });
    expect(facade.sessions()[0].status).toBe('OFFLINE');
  });

  it('removes a deleted group and clears the active selection', () => {
    rooms.next([{ chatId: 'group', isGroup: true } as ChatRoom]);
    facade.selectSession(facade.sessions()[0]);
    groups.next({ eventType: 'ROOM_DELETED', roomId: 'group' });
    expect(facade.selectedSession()).toBeNull();
    expect(facade.sessions()).toEqual([]);
  });
});
