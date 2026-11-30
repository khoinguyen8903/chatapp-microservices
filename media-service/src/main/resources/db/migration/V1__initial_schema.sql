CREATE TABLE public.media_files (
    id character varying(255) NOT NULL,
    content_type character varying(255),
    created_at timestamp(6) without time zone,
    file_name character varying(255),
    original_file_name character varying(255),
    purpose character varying(255),
    size bigint,
    uploader_id character varying(255),
    url text
);

ALTER TABLE ONLY public.media_files
    ADD CONSTRAINT media_files_pkey PRIMARY KEY (id);
