-- NewTV backend, version 2. Run this once in Supabase: SQL Editor -> paste -> Run. Safe to run again.
--
-- Who can do what:
--   * The TV (public "anon" key) can only READ the list of items and the public files.
--   * Everything that changes data goes through the "api" edge function (supabase/functions/api),
--     which checks the admin's 6-digit code or a shared user's invite link first.
--   * The tables below that hold codes, sessions and invites cannot be read or written by the
--     public key at all.

create extension if not exists pgcrypto with schema extensions;

-- ---- items: what the TV shows ----------------------------------------------------------------
-- canvas = the up-to-9 photos on the home screen (admin only)
-- pic / video / url = the Picks screen (admin and shared users)
drop table if exists public.photos;

create table if not exists public.items (
  id uuid primary key default gen_random_uuid(),
  kind text not null check (kind in ('canvas', 'pic', 'video', 'url')),
  path text,
  url text,
  thumb text,
  title text,
  added_by text not null default 'Admin',
  created_at timestamptz not null default now(),
  constraint items_path_or_url check (
    (kind = 'url' and url is not null) or (kind <> 'url' and path is not null))
);
-- owner = the invite id of the shared person who added it (null = the admin). Used for per-person limits.
alter table public.items add column if not exists owner uuid;

-- Profiles shown as the round icons at the top of Picks. The TV can read them; only the function writes.
create table if not exists public.people (
  id uuid primary key,
  name text not null,
  avatar text,
  created_at timestamptz not null default now()
);
alter table public.people enable row level security;
drop policy if exists "people are readable" on public.people;
create policy "people are readable" on public.people for select using (true);
grant select on public.people to anon, authenticated;
grant all on public.people to service_role;
insert into public.people (id, name) values ('00000000-0000-0000-0000-000000000001', 'Admin') on conflict do nothing;
-- (Runs after the invites table exists, further down; see the end of this file.)
-- Existing pictures and videos belong to the admin.
update public.items set owner = '00000000-0000-0000-0000-000000000001' where owner is null and kind in ('pic','video');
create index if not exists items_kind_created on public.items (kind, created_at);
create index if not exists items_owner_kind on public.items (owner, kind, created_at);

-- ---- private tables (no policies: only the edge function's service role can touch them) -------
create table if not exists public.admin_secret (
  id int primary key default 1 check (id = 1),
  code_hash text
);
create table if not exists public.login_state (
  id int primary key default 1 check (id = 1),
  fails int not null default 0,
  locked_until timestamptz
);
create table if not exists public.sessions (
  token_hash text primary key,
  expires_at timestamptz not null
);
create table if not exists public.invites (
  id uuid primary key default gen_random_uuid(),
  name text not null,
  token_hash text not null unique,
  revoked boolean not null default false,
  created_at timestamptz not null default now()
);

alter table public.items enable row level security;
alter table public.admin_secret enable row level security;
alter table public.login_state enable row level security;
alter table public.sessions enable row level security;
alter table public.invites enable row level security;

drop policy if exists "items are readable" on public.items;
create policy "items are readable" on public.items for select using (true);

revoke all on public.items, public.admin_secret, public.login_state, public.sessions, public.invites from anon, authenticated;
grant usage on schema public to anon, authenticated, service_role;
grant select on public.items to anon, authenticated;
grant all on public.items, public.admin_secret, public.login_state, public.sessions, public.invites to service_role;

-- ---- the 6-digit code -------------------------------------------------------------------------
-- Checked here, in one place, so the lockout cannot be skipped: 5 wrong tries lock it for 15 minutes.
create or replace function public.check_admin_code(p_code text)
returns text language plpgsql security definer set search_path = public, extensions as $$
declare st public.login_state%rowtype; h text;
begin
  insert into public.login_state (id) values (1) on conflict do nothing;
  select * into st from public.login_state where id = 1 for update;
  if st.locked_until is not null and st.locked_until > now() then return 'locked'; end if;
  select code_hash into h from public.admin_secret where id = 1;
  if h is null then return 'unset'; end if;
  if h = crypt(p_code, h) then
    update public.login_state set fails = 0, locked_until = null where id = 1;
    return 'ok';
  end if;
  update public.login_state set
    fails = case when fails + 1 >= 5 then 0 else fails + 1 end,
    locked_until = case when fails + 1 >= 5 then now() + interval '15 minutes' else null end
  where id = 1;
  if st.fails + 1 >= 5 then return 'locked'; end if;
  return 'bad';
end $$;

-- You run this yourself in the SQL Editor to choose the code: select public.set_admin_code('123456');
-- It stores only a salted hash. Running it again changes the code and signs everyone out.
create or replace function public.set_admin_code(p_code text)
returns text language plpgsql security definer set search_path = public, extensions as $$
begin
  if p_code !~ '^[0-9]{6}$' then raise exception 'The code must be exactly 6 digits'; end if;
  insert into public.admin_secret (id, code_hash) values (1, crypt(p_code, gen_salt('bf', 10)))
    on conflict (id) do update set code_hash = excluded.code_hash;
  insert into public.login_state (id) values (1) on conflict (id) do update set fails = 0, locked_until = null;
  delete from public.sessions;
  return 'Admin code saved';
end $$;

revoke all on function public.check_admin_code(text) from public, anon, authenticated;
revoke all on function public.set_admin_code(text) from public, anon, authenticated;
grant execute on function public.check_admin_code(text) to service_role;

-- ---- files -----------------------------------------------------------------------------------
-- One public bucket. Files have unguessable names and nobody can list them; uploads happen only
-- through one-time signed links that the edge function hands out after checking who is asking.
insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
values ('media', 'media', true, 52428800,
  array['image/jpeg', 'image/png', 'image/webp', 'video/mp4', 'video/webm'])
on conflict (id) do update set public = true, file_size_limit = 52428800,
  allowed_mime_types = array['image/jpeg', 'image/png', 'image/webp', 'video/mp4', 'video/webm'];

-- Remove the rules from the first version (the old, empty "photos" bucket is no longer used).
drop policy if exists "photo files are readable" on storage.objects;
drop policy if exists "admin uploads photo files" on storage.objects;
drop policy if exists "admin deletes photo files" on storage.objects;
update storage.buckets set public = false where id = 'photos';

-- Give every existing invite a profile (people rows are created automatically for new invites).
insert into public.people (id, name) select id, name from public.invites on conflict do nothing;

-- ---- remote control of the TV (admin only) ----------------------------------------------------
-- One row says which TV is paired (only a hash of its random key) and when the admin last had the
-- remote open. Commands wait here for a few minutes until the TV picks them up. No policies and no
-- grants for anon: only the edge function can read or write these.
create table if not exists public.tv_link (
  id int primary key default 1 check (id = 1),
  key_hash text, pair_until timestamptz, live_until timestamptz, last_seen timestamptz
);
insert into public.tv_link (id) values (1) on conflict do nothing;
create table if not exists public.remote_cmds (
  id bigserial primary key, cmd jsonb not null, created_at timestamptz not null default now()
);
alter table public.tv_link enable row level security;
alter table public.remote_cmds enable row level security;
grant all on public.tv_link, public.remote_cmds to service_role;
grant usage, select on sequence public.remote_cmds_id_seq to service_role;
