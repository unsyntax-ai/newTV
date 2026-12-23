-- NewTV photo frame: run this once in Supabase (SQL Editor -> New query -> paste -> Run).
-- It is safe to run again.

-- 1. The list of photos shown on the TV.
create table if not exists public.photos (
  id         uuid primary key default gen_random_uuid(),
  path       text not null unique,          -- the file's name inside the "photos" bucket
  caption    text,
  created_at timestamptz not null default now()
);

alter table public.photos enable row level security;

-- Newer Supabase projects do not give API access to new tables by default. Read for the TV (anon),
-- full access for the signed-in admin; the policies below still decide who can actually do what.
grant usage on schema public to anon, authenticated;
grant select on public.photos to anon;
grant select, insert, update, delete on public.photos to authenticated;

-- The TV reads with the public (anon) key, so anyone can read the list.
drop policy if exists "photos are readable" on public.photos;
create policy "photos are readable" on public.photos
  for select using (true);

-- Only a signed-in admin can add, change or remove photos.
drop policy if exists "admin manages photos" on public.photos;
create policy "admin manages photos" on public.photos
  for all to authenticated using (true) with check (true);

-- 2. The storage bucket for the picture files. Public, so the TV can download without logging in.
insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
values ('photos', 'photos', true, 5242880, array['image/jpeg', 'image/png', 'image/webp'])
on conflict (id) do update
  set public = true,
      file_size_limit = 5242880,
      allowed_mime_types = array['image/jpeg', 'image/png', 'image/webp'];

drop policy if exists "photo files are readable" on storage.objects;
create policy "photo files are readable" on storage.objects
  for select using (bucket_id = 'photos');

drop policy if exists "admin uploads photo files" on storage.objects;
create policy "admin uploads photo files" on storage.objects
  for insert to authenticated with check (bucket_id = 'photos');

drop policy if exists "admin deletes photo files" on storage.objects;
create policy "admin deletes photo files" on storage.objects
  for delete to authenticated using (bucket_id = 'photos');
