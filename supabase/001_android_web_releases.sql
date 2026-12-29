-- OTA Update System — android_web_releases table
-- Run once in Supabase SQL Editor (project: ISLAMIC / kstknnfyesrthyjlrlle)

create table if not exists public.android_web_releases (
  web_version_code  integer primary key,
  zip_url           text,
  zip_sha256        text,
  manifest_url      text,
  min_native_build  integer not null default 0,
  release_notes     text not null default '',
  created_at        timestamptz not null default now()
);

alter table public.android_web_releases enable row level security;

drop policy if exists "Public read android_web_releases" on public.android_web_releases;
create policy "Public read android_web_releases" on public.android_web_releases
  for select to anon, authenticated using (true);

-- Realtime: the app subscribes to postgres_changes on this table
do $$
begin
  if not exists (
    select 1 from pg_publication_tables
    where pubname = 'supabase_realtime'
      and schemaname = 'public'
      and tablename = 'android_web_releases'
  ) then
    alter publication supabase_realtime add table public.android_web_releases;
  end if;
end $$;
