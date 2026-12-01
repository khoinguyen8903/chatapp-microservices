import { Component, OnInit, OnDestroy, DestroyRef, inject } from '@angular/core';
import { CommonModule } from '@angular/common';
import { Router, ActivatedRoute } from '@angular/router';
import { BreakpointObserver } from '@angular/cdk/layout';
import { toSignal, takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { map } from 'rxjs';
import { ChatFacade } from './chat.facade';
import { ChatSidebarComponent } from './components/chat-sidebar/chat-sidebar.component';
import { ChatWindowComponent } from './components/chat-window/chat-window.component';
import { CallModalComponent } from './components/call-modal/call-modal.component';
import { NotificationService } from '../../services/notification.service';
import { AuthService } from '../../services/auth.service';

@Component({
  selector: 'app-chat',
  standalone: true,
  imports: [
    CommonModule,
    ChatSidebarComponent,
    ChatWindowComponent,
    CallModalComponent
  ],
  templateUrl: './chat.html',
  styleUrls: ['./chat.scss']
})
export class Chat implements OnInit, OnDestroy {

  // Mobile responsiveness state
  private readonly destroyRef = inject(DestroyRef);
  readonly isMobile = toSignal(
    inject(BreakpointObserver).observe('(max-width: 1023.98px)').pipe(map(result => result.matches)),
    { initialValue: false }
  );

  // Stable callback reference for <app-chat-window> Input (avoid creating a new function in template)
  readonly onBackToSidebar = () => this.goBackToSidebar();

  constructor(
    readonly facade: ChatFacade,
    private notificationService: NotificationService,
    private authService: AuthService,
    private router: Router,
    private route: ActivatedRoute
  ) {}

  ngOnInit() {
    // 2. Khởi tạo Chat Facade (Load tin nhắn cũ, kết nối WebSocket...)
    this.facade.init();

    // 3. [QUAN TRỌNG] Lấy User ID thật từ LocalStorage
    const currentUserId = this.authService.getUserId();

    if (currentUserId) {
      console.log('🔹 Đang kích hoạt thông báo cho User ID:', currentUserId);
      // Gọi service để xin quyền và gửi token lên Server
      this.notificationService.requestPermission(currentUserId);
    } else {
      console.error('❌ Lỗi: Không tìm thấy User ID! Đang chuyển về trang đăng nhập...');
      this.router.navigate(['/login']);
    }

    // 4. Handle "startChatWith" query parameter (coming from user profile page)
    this.route.queryParams.pipe(takeUntilDestroyed(this.destroyRef)).subscribe(params => {
      const startChatWithUserId = params['startChatWith'];
      if (startChatWithUserId) {
        console.log('💬 Starting chat with user:', startChatWithUserId);
        this.facade.openPrivateSession(startChatWithUserId);
        
        // Clear the query parameter from URL
        this.router.navigate([], {
          relativeTo: this.route,
          queryParams: {},
          replaceUrl: true
        });
      }
    });
  }

  // Mobile navigation methods
  goBackToSidebar() {
    if (this.isMobile()) {
      this.facade.selectSession(null);
    }
  }

  ngOnDestroy() {
    this.facade.cleanup();
  }
}