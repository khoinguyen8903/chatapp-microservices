import { Component, OnInit, OnDestroy, ChangeDetectorRef } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import { catchError, of, finalize, debounceTime, distinctUntilChanged, Subject, Subscription, switchMap } from 'rxjs';

import { FriendService } from '../../../services/friend.service';
import { User, Recommendation, FriendStatus } from '../../../models/friend.models';
import { environment } from '../../../../environments/environment';

@Component({
  selector: 'app-find-friends',
  standalone: true,
  imports: [CommonModule, FormsModule],
  templateUrl: './find-friends.component.html',
  styleUrls: ['./find-friends.component.scss']
})
export class FindFriendsComponent implements OnInit, OnDestroy {
  // Search
  searchKeyword = '';
  private searchSubject = new Subject<string>();
  private searchSubscription?: Subscription;

  // Data
  searchResults: User[] = [];
  recommendations: Recommendation[] = [];

  // UI State
  loading = false;
  searchLoading = false;
  actionLoadingId: string | null = null;
  error: string | null = null;
  searchError: string | null = null;

  constructor(
    private friendService: FriendService,
    private changeDetector: ChangeDetectorRef,
    private router: Router
  ) { }

  ngOnInit(): void {
    this.loadRecommendations();

    // Setup debounced search
    this.searchSubscription = this.searchSubject.pipe(
      debounceTime(400),
      distinctUntilChanged(),
      switchMap((keyword) => {
        const trimmed = keyword.trim();
        if (trimmed.length < 2) {
          this.searchError = null;
          this.searchLoading = false;
          return of([] as User[]);
        }
        this.searchError = null;
        this.searchLoading = true;
        this.changeDetector.markForCheck();
        return this.friendService.searchUsers(trimmed).pipe(
          catchError((err) => {
            console.error('Error searching users:', err);
            this.searchError = 'Không thể tìm kiếm. Vui lòng thử lại.';
            return of([] as User[]);
          })
        );
      })
    ).subscribe({
      next: (users) => {
        this.searchResults = users;
        this.searchLoading = false;
        this.changeDetector.markForCheck();
      },
      error: (err) => {
        console.error('Error searching users:', err);
        this.searchError = 'Không thể tìm kiếm. Vui lòng thử lại.';
        this.searchLoading = false;
        this.changeDetector.markForCheck();
      }
    });
  }

  ngOnDestroy(): void {
    if (this.searchSubscription) {
      this.searchSubscription.unsubscribe();
    }
    this.searchSubject.complete();
  }

  // === DATA LOADING ===

  loadRecommendations(): void {
    this.loading = true;
    this.error = null;

    this.friendService.getRecommendations().pipe(finalize(() => this.changeDetector.markForCheck())).subscribe({
      next: (recommendations) => {
        this.recommendations = recommendations || [];
        this.loading = false;
      },
      error: (err) => {
        console.error('Error loading recommendations:', err);
        this.error = 'Không thể tải gợi ý. Vui lòng thử lại.';
        this.loading = false;
      }
    });
  }

  retrySearch(): void {
    const trimmed = this.searchKeyword.trim();
    if (trimmed.length < 2) return;
    this.searchError = null;
    this.searchLoading = true;
    this.friendService.searchUsers(trimmed).pipe(finalize(() => {
      this.searchLoading = false;
      this.changeDetector.markForCheck();
    })).subscribe({
      next: (users) => {
        this.searchResults = users;
      },
      error: () => {
        this.searchError = 'Không thể tìm kiếm. Vui lòng thử lại.';
      }
    });
  }

  // === SEARCH ===

  onSearchInput(keyword: string): void {
    this.searchKeyword = keyword;
    this.searchSubject.next(keyword);
  }

  clearSearch(): void {
    this.searchKeyword = '';
    this.searchResults = [];
    this.searchError = null;
    this.searchSubject.next('');
  }

  get hasValidSearchQuery(): boolean {
    return this.searchKeyword.trim().length >= 2;
  }

  // === FRIEND REQUEST ACTIONS ===

  handleUserAction(user: User | undefined): void {
    if (!user || !user.id || this.isButtonDisabled(user)) return;

    if (user.status?.status === 'PENDING_RECEIVED' && user.status.requestId) {
      this.acceptIncomingRequest(user, user.status.requestId);
      return;
    }

    this.sendFriendRequest(user.id, user.username);
  }

  sendFriendRequest(userId: string, username: string): void {
    if (!userId) return;
    const message = prompt(`Gửi lời mời kết bạn đến ${username}:`, 'Xin chào! Hãy kết bạn nhé!');

    if (message === null) return; // User cancelled

    this.actionLoadingId = userId;

    this.friendService.sendFriendRequest(userId, message || undefined).pipe(finalize(() => {
      this.actionLoadingId = null;
      this.changeDetector.markForCheck();
    })).subscribe({
      next: (request) => {
        const nextStatus: FriendStatus = {
          userId,
          status: 'PENDING_REQUEST',
          canSendRequest: false,
          requestId: request?.id
        };
        this.updateUserStatusInLists(userId, nextStatus);
      },
      error: (err) => {
        console.error('Error sending friend request:', err);
        const rawMsg = err.error?.message || err.error?.detail || err.message;
        const errorMessage = typeof rawMsg === 'string'
          ? rawMsg
          : 'Không thể gửi lời mời. Vui lòng thử lại.';
        alert(`Lỗi: ${errorMessage}`);
      }
    });
  }

  private acceptIncomingRequest(user: User, requestId: string): void {
    this.actionLoadingId = user.id;
    this.friendService.acceptRequest(requestId).pipe(finalize(() => {
      this.actionLoadingId = null;
      this.changeDetector.markForCheck();
    })).subscribe({
      next: () => {
        this.updateUserStatusInLists(user.id, {
          userId: user.id,
          status: 'ARE_FRIENDS',
          canSendRequest: false
        });
      },
      error: (err) => {
        console.error('Error accepting friend request:', err);
        alert('Không thể chấp nhận lời mời. Vui lòng thử lại.');
      }
    });
  }

  private updateUserStatusInLists(userId: string, status: FriendStatus): void {
    const searchIdx = this.searchResults.findIndex(u => u.id === userId);
    if (searchIdx !== -1) {
      this.searchResults[searchIdx] = { ...this.searchResults[searchIdx], status };
    }

    const recIdx = this.recommendations.findIndex(r => r.user?.id === userId);
    if (recIdx !== -1) {
      this.recommendations[recIdx] = {
        ...this.recommendations[recIdx],
        user: { ...this.recommendations[recIdx].user, status }
      };
    }
  }

  // === NAVIGATION ===

  viewProfile(userId: string | undefined): void {
    if (!userId) return;
    this.router.navigate(['/profile', userId]);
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

  canSendRequest(user: User | undefined): boolean {
    if (!user || !user.id) return false;
    if (user.status?.status === 'PENDING_RECEIVED' && user.status.requestId) {
      return true; // Allow clicking to accept
    }
    return user.status?.canSendRequest !== false
      && user.status?.status !== 'ARE_FRIENDS'
      && user.status?.status !== 'PENDING_REQUEST'
      && user.status?.status !== 'BLOCKED'
      && user.status?.status !== 'SELF';
  }

  getButtonText(user: User | undefined): string {
    switch (user?.status?.status) {
      case 'ARE_FRIENDS':
        return 'Đã là bạn';
      case 'PENDING_REQUEST':
        return 'Đã gửi lời mời';
      case 'PENDING_RECEIVED':
        return '✅ Chấp nhận lời mời';
      case 'BLOCKED':
        return 'Đã chặn';
      case 'SELF':
        return 'Chính bạn';
      default:
        return '📤 Gửi lời mời';
    }
  }

  isButtonDisabled(user: User | undefined): boolean {
    if (!user) return true;
    if (this.actionLoadingId === user.id) return true;
    return !this.canSendRequest(user);
  }

  getStatusBadgeClass(user: User | undefined): string {
    switch (user?.status?.status) {
      case 'ARE_FRIENDS':
        return 'badge-friend';
      case 'PENDING_REQUEST':
      case 'PENDING_RECEIVED':
        return 'badge-pending';
      case 'BLOCKED':
        return 'badge-blocked';
      default:
        return '';
    }
  }

  getStatusText(user: User | undefined): string {
    switch (user?.status?.status) {
      case 'ARE_FRIENDS':
        return 'Bạn bè';
      case 'PENDING_REQUEST':
        return 'Đã gửi lời mời';
      case 'PENDING_RECEIVED':
        return 'Đã mời bạn kết bạn';
      case 'BLOCKED':
        return 'Đã chặn';
      default:
        return '';
    }
  }
}
