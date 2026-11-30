CREATE TABLE public.users (
    id character varying(255) NOT NULL,
    avatar_url character varying(255),
    bio character varying(500),
    email character varying(255),
    full_name character varying(255),
    is_active boolean NOT NULL,
    password character varying(255) NOT NULL,
    phone character varying(255),
    username character varying(255) NOT NULL,
    verification_token character varying(255)
);

ALTER TABLE ONLY public.users
    ADD CONSTRAINT uk6dotkott2kjsp8vw4d0m25fb7 UNIQUE (email);

ALTER TABLE ONLY public.users
    ADD CONSTRAINT ukr43af9ap4edm43mmtq01oddj6 UNIQUE (username);

ALTER TABLE ONLY public.users
    ADD CONSTRAINT users_pkey PRIMARY KEY (id);
