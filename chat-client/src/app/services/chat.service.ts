import { Injectable, signal } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { environment } from '../../environments/environment';
import { 
  ChatMessage, 
  MessageReaction,
  ChatRoom, 
  TypingMessage, 
  UserStatus, 
  MessageType,
  MessageStatus 
} from '../models/chat.models'; 
import { Observable, Subject, throwError } from 'rxjs';
import { AuthService } from './auth.service'; 

import SockJS from 'sockjs-client';
import { Stomp } from '@stomp/stompjs';

@Injectable({
  providedIn: 'root'
})
export class ChatService {
  private apiUrl = environment.apiUrl;
  private stompClient: any;
  readonly connected = signal(false);
  readonly onConnected = new Subject<void>();
  
  private messageSubject = new Subject<ChatMessage>();
  private messageUpdateSubject = new Subject<ChatMessage>(); // reactions / edits
  private typingSubject = new Subject<TypingMessage>(); 
  private statusSubject = new Subject<UserStatus>();
  private callMessageSubject = new Subject<any>();
  private messageStatusSubject = new Subject<any>();
  // UI helper: allow components to request sidebar preview updates without reloading rooms API
  private chatRoomPreviewSubject = new Subject<{ chatId: string; lastMessage: ChatMessage | null }>();
  // [NEW] Group management events
  private groupEventSubject = new Subject<any>();

  private activeChatId: string | null = null;
  private activeChatSubscription: any = null;

  constructor(
    private http: HttpClient,
    private authService: AuthService
  ) { }

  // --- API HELPER ---
  uploadImage(file: File): Observable<any> {
    const formData = new FormData();
    formData.append('file', file);
    return this.http.post(`${this.apiUrl}/api/v1/media/upload`, formData);
  }

  /**
   * Upload file for chat attachments (alias of uploadImage).
   * NOTE: Kept to match UI expectation: chatService.uploadFile(file)
   */
  uploadFile(file: File): Observable<any> {
    return this.uploadImage(file);
  }

  attachment(content: string): Observable<Blob> {
    let path: string;
    try {
      path = new URL(content, this.apiUrl).pathname;
    } catch {
      return throwError(() => new Error('Invalid attachment URL'));
    }
    // Objects stored before the migration also have this path. Always send the JWT to our gateway.
    if (!/^\/chatapp-files\/[^/%]+$/.test(path)) {
      return throwError(() => new Error('Unknown attachment'));
    }
    return this.http.get(`${this.apiUrl}${path}`, { responseType: 'blob' });
  }

  createGroup(groupName: string, adminId: string, memberIds: string[]): Observable<ChatRoom> {
      const payload = { groupName, adminId, memberIds };
      return this.http.post<ChatRoom>(`${this.apiUrl}/rooms/group`, payload);
  }

  // --- WEBSOCKET CONNECTION ---
  connect(currentUser: any): void {
    if (this.stompClient?.active) {
      return;
    }
    
    const token = this.authService.getToken();
    if (!token) return;
    this.stompClient = Stomp.over(() => new SockJS(`${this.apiUrl}/ws`));
    this.stompClient.reconnectDelay = 5000;
    this.stompClient.debug = () => {};
    this.stompClient.beforeConnect = () => {
      const currentToken = this.authService.getToken();
      if (currentToken) this.stompClient.connectHeaders = { Authorization: `Bearer ${currentToken}` };
      else void this.stompClient.deactivate();
    };
    const connectHeaders = { Authorization: `Bearer ${token}` };

    const _this = this;
    this.stompClient.connect(connectHeaders, function (frame: any) {
      console.log('✅ Connected to STOMP: ' + frame);

      _this.activeChatSubscription = null;
      _this.stompClient.subscribe(`/topic/presence/${currentUser.id}`, (msg: any) => {
        if (msg.body) _this.statusSubject.next(JSON.parse(msg.body));
      });

      // Subscribe logic
      _this.stompClient.subscribe(`/topic/${currentUser.id}`, function (msg: any) {
        if (msg.body) {
          const payload = JSON.parse(msg.body);
          
          if (payload.eventType === 'FORBIDDEN') {
            console.warn('Chat operation denied');
            return;
          }
          if (payload.type === 'STATUS_UPDATE') {
              _this.messageStatusSubject.next(payload);
              return; 
          }

          // [NEW] Group management events
          if (payload.type === 'MEMBER_LEFT' || payload.type === 'MEMBERS_ADDED' || payload.type === 'MEMBER_REMOVED' || payload.type === 'ROOM_ADDED' || payload.eventType === 'ROOM_UPDATED' || payload.eventType === 'ROOM_DELETED') {
              _this.groupEventSubject.next(payload);
              return;
          }

          // [NEW] Message updates (revoke/react/etc.) pushed to personal topic
          // Payload shape: { eventType: 'MESSAGE_UPDATE', ...ChatMessageFields }
          if (payload.eventType === 'MESSAGE_UPDATE') {
            const updated: ChatMessage = {
              id: payload.id,
              chatId: payload.chatId,
              senderId: payload.senderId,
              recipientId: payload.recipientId,
              content: payload.content,
              fileName: payload.fileName,
              timestamp: payload.timestamp ? new Date(payload.timestamp) : new Date(),
              type: payload.type || MessageType.TEXT,
              status: payload.status || MessageStatus.SENT,
              reactions: (payload.reactions || []) as MessageReaction[],
              replyToId: payload.replyToId,
              messageStatus: payload.messageStatus,
              senderName: payload.senderName,
              // [FIX] Include read receipts for realtime updates in group chats
              readBy: payload.readBy || [],
              readCount: payload.readCount || 0
            };
            _this.messageUpdateSubject.next(updated);
            return;
          }

          if (payload.hasOwnProperty('isTyping') || payload.hasOwnProperty('typing')) {
             const isTypingValue = payload.hasOwnProperty('isTyping') ? payload.isTyping : payload.typing;
             const typingMsg: TypingMessage = {
                 senderId: payload.senderId,
                 recipientId: payload.recipientId,
                 isTyping: isTypingValue
             };
             _this.typingSubject.next(typingMsg);
             return;
          } 
          
          const chatMessage: ChatMessage = {
              id: payload.id,
              chatId: payload.chatId,  // [CRITICAL] Explicit chatId from backend
              senderId: payload.senderId,
              recipientId: payload.recipientId,
              content: payload.content,
              fileName: payload.fileName, // Include original filename for file attachments
              timestamp: new Date(),
              type: payload.type || MessageType.TEXT,
              status: payload.status || MessageStatus.SENT,
              reactions: (payload.reactions || []) as MessageReaction[],
              replyToId: payload.replyToId, // [NEW] Reply info
              messageStatus: payload.messageStatus, // [NEW] Revoke status
              senderName: payload.senderName || 'Member', // [FIX] Include sender name for group chats with fallback
              readBy: payload.readBy || [], // [FIX] Include read receipts for group chats
              readCount: payload.readCount || 0 // [FIX] Include read count for group chats
          };

          // [CRITICAL FIX] Only mark as DELIVERED if message is not already SEEN
          // Check the incoming message status to prevent backward transitions
          if (payload.senderId !== currentUser.id) {
              const incomingStatus = payload.status || MessageStatus.SENT;
              
              // Only call markAsDelivered if the message is still SENT
              // This prevents SEEN messages from being reverted to DELIVERED on reload
              if (incomingStatus === MessageStatus.SENT) {
                  console.log('📬 [ChatService] Marking message as DELIVERED (was SENT)');
                  if (payload.chatId === payload.recipientId) _this.markAsDelivered(currentUser.id, payload.chatId);
                  else _this.markAsDelivered(payload.senderId, currentUser.id);
              } else {
                  console.log('✅ [ChatService] Message already at status:', incomingStatus, '- NOT marking as DELIVERED');
              }
          }
          _this.messageSubject.next(chatMessage);
        }
      });

      _this.stompClient.subscribe(`/topic/call/${currentUser.id}`, function (msg: any) {
          if (msg.body) {
              _this.callMessageSubject.next(JSON.parse(msg.body));
          }
      });

      _this.stompClient.send("/app/user.addUser", {}, currentUser.id);

      _this.connected.set(true);
      _this.onConnected.next();
    }, function(error: any) {
      console.error('STOMP Connection Error:', error);
    }, () => {
      _this.connected.set(false);
    });
  }

  // --- ACTIONS ---
  markAsRead(senderId: string, recipientId: string) {
    if (this.stompClient && this.stompClient.connected) {
        const payload = { senderId, recipientId, status: 'SEEN' };
        this.stompClient.send('/app/status', {}, JSON.stringify(payload));
    }
  }

  markAsDelivered(senderId: string, recipientId: string) {
    if (this.stompClient && this.stompClient.connected) {
        const payload = { senderId, recipientId, status: 'DELIVERED' };
        this.stompClient.send('/app/status', {}, JSON.stringify(payload));
    }
  }

  sendMessage(msg: ChatMessage): boolean {
    if (this.stompClient && this.stompClient.connected) {
        try {
            this.stompClient.send("/app/chat", {}, JSON.stringify(msg));
            return true;
        } catch (e) {
            console.error("Error sending message:", e);
            return false;
        }
    }
    return false;
  }

  sendCallSignal(payload: any) {
    if (this.stompClient && this.stompClient.connected) {
        this.stompClient.send("/app/call", {}, JSON.stringify(payload));
    }
  }

  sendTyping(typingMsg: TypingMessage) {
    if (this.stompClient && this.stompClient.connected) {
        this.stompClient.send("/app/typing", {}, JSON.stringify(typingMsg));
    }
  }

  /**
   * Subscribe to room-wide updates (e.g., message reactions) for an active chatId.
   * Backend broadcasts to: /topic/chat/{chatId}
   */
  setActiveChat(chatId: string | null) {
    if (!chatId) {
      this.activeChatId = null;
      if (this.activeChatSubscription) {
        try { this.activeChatSubscription.unsubscribe(); } catch {}
      }
      this.activeChatSubscription = null;
      return;
    }

    // No-op if already subscribed
    if (this.activeChatId === chatId && this.activeChatSubscription) return;

    // Unsubscribe previous
    if (this.activeChatSubscription) {
      try { this.activeChatSubscription.unsubscribe(); } catch {}
      this.activeChatSubscription = null;
    }

    this.activeChatId = chatId;
    console.log('📡 [ChatService] Subscribing to room updates:', `/topic/chat/${chatId}`);

    if (this.stompClient && this.stompClient.connected) {
      this.activeChatSubscription = this.stompClient.subscribe(`/topic/chat/${chatId}`, (msg: any) => {
        if (!msg.body) return;
        const payload = JSON.parse(msg.body);
        console.log('📥 [ChatService] Received room update:', payload);

        // Payload is expected to be a ChatMessage object from backend
        const updated: ChatMessage = {
          id: payload.id,
          chatId: payload.chatId,
          senderId: payload.senderId,
          recipientId: payload.recipientId,
          content: payload.content,
          fileName: payload.fileName,
          timestamp: payload.timestamp ? new Date(payload.timestamp) : new Date(),
          type: payload.type || MessageType.TEXT,
          status: payload.status || MessageStatus.SENT,
          senderName: payload.senderName,
          reactions: (payload.reactions || []) as MessageReaction[],
          // [IMPORTANT] These fields are required for reply/revoke features.
          // Backend sends them on ChatMessage for both react + revoke broadcasts.
          replyToId: payload.replyToId,
          messageStatus: payload.messageStatus,
          // [FIX] Include read receipts for realtime updates in group chats
          readBy: payload.readBy || [],
          readCount: payload.readCount || 0
        };

        this.messageUpdateSubject.next(updated);
      });
    }
  }

  /**
   * Send reaction toggle to backend via WebSocket.
   * Destination: /app/chat.react
   */
  sendReaction(reactionPayload: any): boolean {
    if (this.stompClient && this.stompClient.connected) {
      try {
        this.stompClient.send('/app/chat.react', {}, JSON.stringify(reactionPayload));
        return true;
      } catch (e) {
        console.error('Error sending reaction:', e);
        return false;
      }
    }
    return false;
  }

  /**
   * [NEW] Revoke/unsend a message via WebSocket.
   * Destination: /app/chat.revoke
   * Payload: { messageId, chatId }
   */
  revokeMessage(messageId: string, chatId: string): boolean {
    if (this.stompClient && this.stompClient.connected) {
      try {
        const payload = { messageId, chatId };
        this.stompClient.send('/app/chat.revoke', {}, JSON.stringify(payload));
        console.log('🚫 [ChatService] Revoke message sent:', payload);
        return true;
      } catch (e) {
        console.error('Error revoking message:', e);
        return false;
      }
    }
    return false;
  }

  /**
   * [NEW] Delete a message for the current user only (HTTP API).
   * Others can still see the message.
   */
  deleteMessageForMe(messageId: string, userId: string): Observable<any> {
    return this.http.post(`${this.apiUrl}/messages/delete/${messageId}/${userId}`, {});
  }

  getUserStatus(userId: string): Observable<UserStatus> {
      return this.http.get<UserStatus>(`${this.apiUrl}/rooms/status/${userId}`);
  }

  getChatMessages(senderId: string, recipientId: string): Observable<ChatMessage[]> {
    return this.http.get<ChatMessage[]>(`${this.apiUrl}/messages/${senderId}/${recipientId}`);
  }

  getChatRooms(userId: string): Observable<ChatRoom[]> {
    return this.http.get<ChatRoom[]>(`${this.apiUrl}/rooms/${userId}`);
  }

  // [NEW] HTTP endpoint for marking messages as read (more reliable than WebSocket only)
  markAsReadHTTP(senderId: string, recipientId: string): Observable<any> {
    return this.http.post(`${this.apiUrl}/messages/mark-read/${senderId}/${recipientId}`, {});
  }

  onMessage(): Observable<ChatMessage> { return this.messageSubject.asObservable(); }
  onMessageUpdate(): Observable<ChatMessage> { return this.messageUpdateSubject.asObservable(); }
  onTyping(): Observable<TypingMessage> { return this.typingSubject.asObservable(); }
  onCallMessage(): Observable<any> { return this.callMessageSubject.asObservable(); }
  onStatusUpdate(): Observable<UserStatus> { return this.statusSubject.asObservable(); }
  onMessageStatusChange(): Observable<any> { return this.messageStatusSubject.asObservable(); }

  /**
   * Request an in-place sidebar preview update (no API reload).
   * Note: Actual state is managed by ChatFacade; this is just an event hook.
   */
  updateChatRoomPreview(chatId: string, lastMessage: ChatMessage | null) {
    this.chatRoomPreviewSubject.next({ chatId, lastMessage });
  }

  onChatRoomPreviewUpdate(): Observable<{ chatId: string; lastMessage: ChatMessage | null }> {
    return this.chatRoomPreviewSubject.asObservable();
  }

  // [NEW] Group management events
  onGroupEvent(): Observable<any> {
    return this.groupEventSubject.asObservable();
  }

  // =============================================
  // GROUP ROLE MANAGEMENT APIs
  // =============================================

  /**
   * Promote or demote a user to/from admin role
   */
  updateRole(roomId: string, targetUserId: string, action: 'PROMOTE' | 'DEMOTE'): Observable<any> {
    const currentUser = JSON.parse(localStorage.getItem('user') || '{}');
    return this.http.put(`${this.apiUrl}/rooms/${roomId}/role`, {
      targetUserId,
      action
    }, {
      headers: {
        'X-User-Id': currentUser.id
      }
    });
  }

  /**
   * Kick a member from the group
   */
  kickMember(roomId: string, targetUserId: string): Observable<any> {
    const currentUser = JSON.parse(localStorage.getItem('user') || '{}');
    return this.http.put(`${this.apiUrl}/rooms/${roomId}/kick`, {
      targetUserId
    }, {
      headers: {
        'X-User-Id': currentUser.id
      }
    });
  }

  /**
   * Leave the group
   */
  leaveGroup(roomId: string): Observable<any> {
    const currentUser = JSON.parse(localStorage.getItem('user') || '{}');
    return this.http.put(`${this.apiUrl}/rooms/${roomId}/leave`, {}, {
      headers: {
        'X-User-Id': currentUser.id
      }
    });
  }

  /**
   * Delete the group (only owner can do this)
   */
  deleteGroup(roomId: string): Observable<any> {
    const currentUser = JSON.parse(localStorage.getItem('user') || '{}');
    return this.http.delete(`${this.apiUrl}/rooms/${roomId}`, {
      headers: {
        'X-User-Id': currentUser.id
      }
    });
  }

  /**
   * Add members to a group
   */
  addMembers(roomId: string, userIds: string[]): Observable<any> {
    const currentUser = JSON.parse(localStorage.getItem('user') || '{}');
    return this.http.put(`${this.apiUrl}/rooms/${roomId}/add`, {
      userIds
    }, {
      headers: {
        'X-User-Id': currentUser.id
      }
    });
  }

  /**
   * [NEW] Get read receipts for a message
   * Returns list of user IDs who have read this message (for showing avatars like Messenger)
   */
  getMessageReadReceipts(messageId: string): Observable<{ messageId: string; readBy: string[]; readCount: number }> {
    const currentUser = JSON.parse(localStorage.getItem('user') || '{}');
    return this.http.get<{ messageId: string; readBy: string[]; readCount: number }>(
      `${this.apiUrl}/messages/${messageId}/read-receipts`,
      {
        headers: {
          'X-User-Id': currentUser.id
        }
      }
    );
  }
}