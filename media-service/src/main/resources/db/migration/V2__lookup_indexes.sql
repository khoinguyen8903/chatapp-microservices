CREATE INDEX idx_media_files_file_name ON media_files (file_name);
CREATE INDEX idx_media_files_attachment ON media_files (url, uploader_id, purpose);
