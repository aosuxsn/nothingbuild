-- Run once in the Supabase SQL editor on an existing project to raise the Store APK limit from 25 MB to 50 MB.
-- (The app side is kStoreMaxMb in lib/store_cloud.dart; Supabase's own project-wide upload limit must also be 50 MB or more:
--  Dashboard > Storage > Settings > "Global file size limit".)
update storage.buckets set file_size_limit = 52428800 where id = 'store';
