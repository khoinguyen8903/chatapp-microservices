import { TestBed } from '@angular/core/testing';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideHttpClient } from '@angular/common/http';

import { FriendService } from './friend.service';
import { AuthService } from './auth.service';

describe('FriendService', () => {
  let service: FriendService;
  let httpMock: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [
        FriendService,
        provideHttpClient(),
        provideHttpClientTesting(),
        {
          provide: AuthService,
          useValue: { getToken: () => 'mock-jwt-token' }
        }
      ]
    });

    service = TestBed.inject(FriendService);
    httpMock = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    httpMock.verify();
  });

  it('calls /api/friends/search with trimmed encoded keyword', () => {
    service.searchUsers('  alice  ').subscribe((users) => {
      expect(users.length).toBe(1);
      expect(users[0].username).toBe('alice');
    });

    const req = httpMock.expectOne((r) => r.url.endsWith('/api/friends/search?keyword=alice'));
    expect(req.request.method).toBe('GET');
    expect(req.request.headers.get('Authorization')).toBe('Bearer mock-jwt-token');
    req.flush([{ id: '1', username: 'alice', fullName: 'Alice', avatarUrl: null }]);
  });

  it('unblocks using the target blockedUserId path', () => {
    service.unblockUser('user-123').subscribe();

    const req = httpMock.expectOne((r) => r.url.endsWith('/api/friends/user-123/block'));
    expect(req.request.method).toBe('DELETE');
    req.flush(null);
  });
});
