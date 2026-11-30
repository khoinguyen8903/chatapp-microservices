CREATE TABLE public.blocked_users (
    id character varying(255) NOT NULL,
    blocked_at timestamp(6) without time zone NOT NULL,
    blocked_id character varying(255) NOT NULL,
    blocker_id character varying(255) NOT NULL,
    reason character varying(500)
);

CREATE TABLE public.friend_requests (
    id character varying(255) NOT NULL,
    created_at timestamp(6) without time zone NOT NULL,
    message character varying(500),
    receiver_id character varying(255) NOT NULL,
    sender_id character varying(255) NOT NULL,
    status character varying(255) NOT NULL,
    updated_at timestamp(6) without time zone,
    CONSTRAINT friend_requests_status_check CHECK (((status)::text = ANY ((ARRAY['PENDING'::character varying, 'ACCEPTED'::character varying, 'REJECTED'::character varying])::text[])))
);

CREATE TABLE public.friendships (
    id character varying(255) NOT NULL,
    created_at timestamp(6) without time zone NOT NULL,
    friend_id character varying(255) NOT NULL,
    status character varying(255) NOT NULL,
    updated_at timestamp(6) without time zone,
    user_id character varying(255) NOT NULL,
    CONSTRAINT friendships_status_check CHECK (((status)::text = ANY ((ARRAY['ACCEPTED'::character varying, 'BLOCKED'::character varying])::text[])))
);

ALTER TABLE ONLY public.blocked_users
    ADD CONSTRAINT blocked_users_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.friend_requests
    ADD CONSTRAINT friend_requests_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.friendships
    ADD CONSTRAINT friendships_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.friend_requests
    ADD CONSTRAINT uke5flhq7m0l5t1m248lbbbq07a UNIQUE (sender_id, receiver_id);

ALTER TABLE ONLY public.friendships
    ADD CONSTRAINT ukjwaac0iw9d1fu58mx7afwf9f4 UNIQUE (user_id, friend_id);

ALTER TABLE ONLY public.blocked_users
    ADD CONSTRAINT uksjs9rx68tjx90xii3mctenqul UNIQUE (blocker_id, blocked_id);
