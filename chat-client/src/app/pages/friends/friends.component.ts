import { Component, OnInit, OnDestroy, ChangeDetectorRef } from '@angular/core';
import { CommonModule } from '@angular/common';
import { Router } from '@angular/router';
import { FormsModule } from '@angular/forms';
import { BehaviorSubject, EMPTY, Subscription, catchError, exhaustMap, forkJoin, of, switchMap, timer } from 'rxjs';

import { FriendService } from '../../services/friend.service';
import { Friend, FriendRequest, BlockedUser } from '../../models/friend.models';
import { environment } from '../../../environments/environment';
import { FindFriendsComponent } from './find-friends/find-friends.component';

type FriendsTab = 'friends' | 'requests' | 'find' | 'blocked';

@Component({
  selector: 'app-friends',
  standalone: true,
  imports: [CommonModule, FormsModule, FindFriendsComponent],
  templateUrl: './friends.component.html',
  styleUrls: ['./friends.component.scss']
})
export class FriendsComponent implements OnInit, OnDestroy {
  // Tab management
  activeTab: FriendsTab = 'friends';

  // Data
  friends: Friend[] = [];
  receivedRequests: FriendRequest[] = [];
  sentRequests: FriendRequest[] = [];
  blockedUsers: BlockedUser[] = [];

  // UI State
  loading = false;
  error: string | null = null;

  // Counts
  pendingRequestsCount = 0;
  totalFriends = 0;

  // Search filter for friends list
  searchKeyword = '';

  private subscriptions = new Subscription();
  private view = new BehaviorSubject<FriendsTab>('friends');

  constructor(
    private friendService: FriendService,
    private changeDetector: ChangeDetectorRef,
    private router: Router
  ) {}

  ngOnInit(): void {
    this.subscriptions.add(this.view.pipe(
      switchMap(tab => {
        this.activeTab = tab;
        this.loading = true;
        this.error = null;
        return timer(0, 6000).pipe(exhaustMap(() => forkJoin({
          friends: tab === 'friends' ? this.friendService.getFriends() : of(this.friends),
          received: this.friendService.getReceivedRequests(),
          sent: tab === 'requests' ? this.friendService.getSentRequests() : of(this.sentRequests),
          blocked: tab === 'blocked' ? this.friendService.getBlockedUsers() : of(this.blockedUsers)
        }).pipe(catchError(() => {
          this.error = 'Không thể tải dữ liệu bạn bè';
          this.loading = false;
          this.changeDetector.markForCheck();
          return EMPTY;
        }))));
      })
    ).subscribe(({ friends, received, sent, blocked }) => {
      this.friends = friends || [];
      this.totalFriends = this.friends.length;
      this.receivedRequests = (received || []).filter(r => r.status === 'PENDING');
      this.pendingRequestsCount = this.receivedRequests.length;
      this.sentRequests = (sent || []).filter(r => r.status === 'PENDING');
      this.blockedUsers = blocked || [];
      this.error = null;
      this.loading = false;
      this.changeDetector.markForCheck();
    }));
  }

  ngOnDestroy(): void {
    this.subscriptions.unsubscribe();
  }

  get filteredFriends(): Friend[] {
    const kw = this.searchKeyword.trim().toLowerCase();
    if (!kw) return this.friends;
    return this.friends.filter(f =>
      (f.friendFullName && f.friendFullName.toLowerCase().includes(kw)) ||
      (f.friendUsername && f.friendUsername.toLowerCase().includes(kw))
    );
  }

  loadData(): void {
    this.view.next(this.activeTab);
  }

  onTabChange(tab: FriendsTab): void {
    this.view.next(tab);
  }

  goBackToChat(): void {
    this.router.navigate(['/chat']);
  }

  // === FRIEND ACTIONS ===

  unfriend(friendId: string): void {
    if (!confirm('Bạn có chắc chắn muốn hủy kết bạn?')) {
      return;
    }

    const sub = this.friendService.unfriend(friendId).subscribe({
      next: () => {
        this.friends = this.friends.filter(f => f.friendId !== friendId);
        this.totalFriends = this.friends.length;
        this.loadData();
      },
      error: (err) => {
        console.error('Error unfriending:', err);
        alert('Không thể hủy kết bạn. Vui lòng thử lại.');
      }
    });

    this.subscriptions.add(sub);
  }

  blockUser(userId: string, username: string): void {
    const reason = prompt(`Tại sao bạn muốn chặn ${username}?`, 'Spam/Quấy rối');
    if (reason === null) return; // User cancelled

    const sub = this.friendService.blockUser(userId, reason || undefined).subscribe({
      next: () => {
        this.friends = this.friends.filter(f => f.friendId !== userId);
        this.totalFriends = this.friends.length;
        this.loadData();
        alert(`Đã chặn ${username}`);
      },
      error: (err) => {
        console.error('Error blocking user:', err);
        alert('Không thể chặn người dùng. Vui lòng thử lại.');
      }
    });

    this.subscriptions.add(sub);
  }

  // === FRIEND REQUEST ACTIONS ===

  acceptRequest(requestId: string): void {
    const sub = this.friendService.acceptRequest(requestId).subscribe({
      next: () => {
        this.receivedRequests = this.receivedRequests.filter(r => r.id !== requestId);
        this.pendingRequestsCount = this.receivedRequests.length;
        this.changeDetector.markForCheck();
        this.onTabChange('friends');
      },
      error: (err) => {
        console.error('Error accepting request:', err);
        alert('Không thể chấp nhận lời mời. Vui lòng thử lại.');
      }
    });

    this.subscriptions.add(sub);
  }

  rejectRequest(requestId: string): void {
    if (!confirm('Bạn có chắc chắn muốn từ chối lời mời này?')) {
      return;
    }

    const sub = this.friendService.rejectRequest(requestId).subscribe({
      next: () => {
        this.receivedRequests = this.receivedRequests.filter(r => r.id !== requestId);
        this.pendingRequestsCount = this.receivedRequests.length;
        this.changeDetector.markForCheck();
      },
      error: (err) => {
        console.error('Error rejecting request:', err);
        alert('Không thể từ chối lời mời. Vui lòng thử lại.');
      }
    });

    this.subscriptions.add(sub);
  }

  cancelRequest(requestId: string): void {
    if (!confirm('Bạn có chắc chắn muốn hủy lời mời này?')) {
      return;
    }

    const sub = this.friendService.cancelRequest(requestId).subscribe({
      next: () => {
        this.sentRequests = this.sentRequests.filter(r => r.id !== requestId);
        this.changeDetector.markForCheck();
      },
      error: (err) => {
        console.error('Error cancelling request:', err);
        alert('Không thể hủy lời mời. Vui lòng thử lại.');
      }
    });

    this.subscriptions.add(sub);
  }

  // === BLOCK ACTIONS ===

  unblockUser(userId: string): void {
    if (!userId) return;
    if (!confirm('Bạn có chắc chắn muốn bỏ chặn người dùng này?')) {
      return;
    }

    const sub = this.friendService.unblockUser(userId).subscribe({
      next: () => {
        this.blockedUsers = this.blockedUsers.filter(u => u.blockedUserId !== userId);
        this.changeDetector.markForCheck();
      },
      error: (err) => {
        console.error('Error unblocking user:', err);
        alert('Không thể bỏ chặn. Vui lòng thử lại.');
      }
    });

    this.subscriptions.add(sub);
  }

  // === NAVIGATION ===

  viewProfile(userId: string): void {
    if (!userId) return;
    this.router.navigate(['/profile', userId]);
  }

  openChat(friendId: string): void {
    if (!friendId) return;
    this.router.navigate(['/chat'], { queryParams: { startChatWith: friendId } });
  }

  // === HELPERS ===

  getAvatarUrl(url: string | null | undefined): string {
    if (!url || !url.trim()) return 'assets/default-avatar.svg';
    const val = url.trim();
    if (val.startsWith('http://') || val.startsWith('https://') || val.startsWith('assets/') || val.startsWith('/assets/')) {
      return val;
    }
    const base = (environment.apiUrl || '').replace(/\/+$/, '');
    return val.startsWith('/') ? `${base}${val}` : `${base}/${val}`;
  }

  onAvatarError(event: Event): void {
    const img = event.target as HTMLImageElement;
    if (img && !img.src.endsWith('default-avatar.svg')) {
      img.src = 'assets/default-avatar.svg';
    }
  }

  formatDate(dateString: string | null | undefined): string {
    if (!dateString) return 'Không rõ';
    const date = new Date(dateString);
    if (isNaN(date.getTime())) return 'Không rõ';

    const now = new Date();
    const diffMs = now.getTime() - date.getTime();
    const diffMins = Math.floor(diffMs / 60000);
    const diffHours = Math.floor(diffMs / 3600000);
    const diffDays = Math.floor(diffMs / 86400000);

    if (diffMins < 1) return 'Vừa xong';
    if (diffMins < 60) return `${diffMins} phút trước`;
    if (diffHours < 24) return `${diffHours} giờ trước`;
    if (diffDays < 7) return `${diffDays} ngày trước`;
    return date.toLocaleDateString('vi-VN');
  }

  getStatusText(status: string): string {
    const statusMap: Record<string, string> = {
      'ACCEPTED': 'Bạn bè',
      'ONLINE': 'Trực tuyến',
      'ACTIVE': 'Hoạt động',
      'OFFLINE': 'Offline',
      'AWAY': 'Vắng mặt'
    };
    return statusMap[status] || 'Bạn bè';
  }
}
