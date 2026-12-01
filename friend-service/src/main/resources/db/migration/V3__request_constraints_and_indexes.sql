ALTER TABLE ONLY public.friend_requests
    DROP CONSTRAINT IF EXISTS uke5flhq7m0l5t1m248lbbbq07a;

CREATE UNIQUE INDEX IF NOT EXISTS uk_friend_requests_pending_pair
    ON public.friend_requests (LEAST(sender_id, receiver_id), GREATEST(sender_id, receiver_id))
    WHERE (status = 'PENDING');

CREATE INDEX IF NOT EXISTS idx_friend_requests_sender_status
    ON public.friend_requests (sender_id, status);

CREATE INDEX IF NOT EXISTS idx_blocked_users_blocker
    ON public.blocked_users (blocker_id);

CREATE INDEX IF NOT EXISTS idx_blocked_users_blocked
    ON public.blocked_users (blocked_id);
